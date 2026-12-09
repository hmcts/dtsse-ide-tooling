package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Lets a caller abandon a request that is under way. */
class CancelToken {
    private val listeners = CopyOnWriteArrayList<Runnable>()

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() {
        if (isCancelled) return
        isCancelled = true
        listeners.forEach(Runnable::run)
    }

    /** Runs [action] when the token is cancelled, or at once when it already is. */
    fun onCancel(action: Runnable) {
        listeners.add(action)
        if (isCancelled) action.run()
    }
}

data class ApiRequest(val url: String, val method: String, val headers: Map<String, String>, val body: String? = null)

data class ApiResponse(val status: Int, val body: String)

fun interface HttpTransport {
    /**
     * Throws [IOException] when the server can't be reached, and [CancellationException] when [cancel] fires first.
     */
    fun send(request: ApiRequest, cancel: CancelToken): ApiResponse
}

object JdkTransport : HttpTransport {
    private val client: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build() }

    override fun send(request: ApiRequest, cancel: CancelToken): ApiResponse {
        val builder =
            try {
                HttpRequest.newBuilder(URI.create(request.url))
            } catch (e: IllegalArgumentException) {
                throw IOException("${request.url} isn't a valid URL", e)
            }
        builder.timeout(Duration.ofSeconds(60))
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val publisher = request.body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()
        builder.method(request.method, publisher)
        val future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString())
        cancel.onCancel { future.cancel(true) }
        try {
            val response = future.get()
            return ApiResponse(response.statusCode(), response.body())
        } catch (e: ExecutionException) {
            val cause = e.cause
            throw if (cause is IOException) cause else IOException(cause?.message ?: cause?.javaClass?.simpleName, cause)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            throw CancellationException("Interrupted")
        }
    }
}

/** A Notify template as the API returns it. */
data class NotifyTemplate(
    val id: String,
    val type: TemplateType,
    val name: String,
    val version: Int,
    val body: String,
    val subject: String? = null,
)

/** What the Notify API's template preview returns. */
data class NotifyPreview(
    val id: String,
    val type: TemplateType,
    val version: Int,
    val body: String,
    val subject: String? = null,
    val html: String? = null,
)

data class ApiKey(val serviceId: String, val secret: String)

private val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

/** A key is `<name>-<service id>-<secret>`, where both ids are UUIDs: the last 73 characters hold them. */
fun parseApiKey(key: String): ApiKey {
    val trimmed = jsTrim(key)
    if (trimmed.length >= 73) {
        val serviceId = trimmed.substring(trimmed.length - 73, trimmed.length - 37)
        val secret = trimmed.substring(trimmed.length - 36)
        if (trimmed[trimmed.length - 37] == '-' && UUID_PATTERN.matches(serviceId) && UUID_PATTERN.matches(secret)) {
            return ApiKey(serviceId, secret)
        }
    }
    throw IllegalArgumentException("The secret isn't a GOV.UK Notify API key: it should end with a service ID and a secret, both UUIDs.")
}

private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** An HS256 JWT with the service id as issuer, as Notify expects. [nowMs] is milliseconds since the epoch. */
fun signToken(key: ApiKey, nowMs: Long = System.currentTimeMillis()): String {
    val header = base64Url("""{"typ":"JWT","alg":"HS256"}""".toByteArray())
    val claims = base64Url("""{"iss":"${key.serviceId}","iat":${Math.floorDiv(nowMs, 1000L)}}""".toByteArray())
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.secret.toByteArray(), "HmacSHA256")) }
    return "$header.$claims.${base64Url(mac.doFinal("$header.$claims".toByteArray()))}"
}

class NotifyApiError(
    message: String,
    /** The HTTP status. */
    val status: Int,
    /** Notify's error list, when it sent one. */
    val errors: List<Detail> = emptyList(),
) : Exception(message) {
    data class Detail(val error: String, val message: String)
}

/** The URL without surrounding whitespace or trailing slashes, or null when nothing is left. */
private fun normaliseUrl(url: String?): String? = url?.let { jsTrim(it).trimEnd('/') }?.takeIf { it.isNotEmpty() }

private fun formEncode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)

/** `encodeURIComponent`. */
private fun encodePathSegment(text: String): String =
    formEncode(text).replace("+", "%20").replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

/** The read-only part of the Notify API: templates can be listed, read and previewed, but not changed. */
class NotifyClient(
    apiKey: String,
    baseUrl: String? = null,
    private val transport: HttpTransport = JdkTransport,
) {
    private val key = parseApiKey(apiKey)
    private val baseUrl = normaliseUrl(baseUrl) ?: NOTIFY_API_URL

    val serviceId: String get() = key.serviceId

    fun listTemplates(type: TemplateType, cancel: CancelToken = CancelToken()): List<NotifyTemplate> = listTemplates(type.wire, cancel)

    fun listTemplates(type: String? = null, cancel: CancelToken = CancelToken()): List<NotifyTemplate> {
        val query = if (type.isNullOrEmpty()) "" else "?type=${formEncode(type)}"
        val body = request("GET", "/v2/templates$query", null, cancel)
        return body["templates"].asArray().orEmpty().mapNotNull { it.asObject()?.let(::template) }
    }

    fun getTemplate(id: String, cancel: CancelToken = CancelToken()): NotifyTemplate =
        template(request("GET", "/v2/template/${encodePathSegment(id)}", null, cancel))

    /** [personalisation] values are strings, or arrays of strings. */
    fun previewTemplate(id: String, personalisation: JsonObject, cancel: CancelToken = CancelToken()): NotifyPreview {
        val body = JsonObject(mapOf("personalisation" to personalisation))
        val preview = request("POST", "/v2/template/${encodePathSegment(id)}/preview", body, cancel)
        return NotifyPreview(
            id = preview["id"].asString() ?: id,
            type = TemplateType.fromWire(preview["type"].asString()) ?: TemplateType.EMAIL,
            version = preview["version"].asInt() ?: 0,
            body = preview["body"].asString().orEmpty(),
            subject = preview["subject"].asString(),
            html = preview["html"].asString(),
        )
    }

    private fun template(json: JsonElement): NotifyTemplate =
        NotifyTemplate(
            id = json["id"].asString().orEmpty(),
            type = TemplateType.fromWire(json["type"].asString()) ?: TemplateType.EMAIL,
            name = json["name"].asString().orEmpty(),
            version = json["version"].asInt() ?: 0,
            body = json["body"].asString().orEmpty(),
            subject = json["subject"].asString(),
        )

    /** The parsed JSON, unchecked: each caller reads the shape Notify documents. */
    private fun request(method: String, path: String, body: JsonElement?, cancel: CancelToken): JsonElement {
        val headers = LinkedHashMap<String, String>()
        headers["Authorization"] = "Bearer ${signToken(key)}"
        headers["Accept"] = "application/json"
        if (body != null) headers["Content-Type"] = "application/json"
        val response =
            try {
                transport.send(ApiRequest("$baseUrl$path", method, headers, body?.toString()), cancel)
            } catch (e: IOException) {
                val cause = e.cause?.message ?: e.message ?: e.javaClass.simpleName
                throw IOException("Can't reach GOV.UK Notify at $baseUrl: $cause", e)
            }
        val parsed = if (response.body.isEmpty()) JsonObject(emptyMap()) else parseJson(response.body)
        if (response.status !in 200..299) throw apiError(response.status, parsed, response.body)
        return parsed ?: throw NotifyApiError("GOV.UK Notify returned a response that isn't JSON from $method $path", response.status)
    }

    private fun apiError(status: Int, parsed: JsonElement?, text: String): NotifyApiError {
        val errors =
            (parsed["errors"] as? JsonArray).orEmpty().mapNotNull { it.asObject() }.map { NotifyApiError.Detail(text(it["error"]), text(it["message"])) }
        val detail =
            if (errors.isNotEmpty()) {
                errors.joinToString("; ") { if (it.error.isNotEmpty()) "${it.error}: ${it.message}" else it.message }
            } else {
                jsTrim(text).take(200).ifEmpty { "no details" }
            }
        return NotifyApiError("GOV.UK Notify returned $status: $detail", status, errors)
    }

    private fun text(value: JsonElement?): String =
        when (value) {
            null -> ""
            is JsonPrimitive -> if (value.content == "null" && !value.isString) "" else value.content
            else -> value.toString()
        }

    private operator fun JsonElement?.get(name: String): JsonElement? = (this as? JsonObject)?.get(name)
}
