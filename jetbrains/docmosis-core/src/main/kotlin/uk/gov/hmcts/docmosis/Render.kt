package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.channels.UnresolvedAddressException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import javax.net.ssl.SSLException

private const val ENOTFOUND = "ENOTFOUND"
private const val FETCH_FAILED = "fetch failed"

// Renders a Docmosis template file on the hosted dtsse-doc-render.
//
// renderFile returns the rendered bytes or throws RenderError (the service refused, or returned something
// that is not the requested format), RenderUnreachable (DNS, connection, TLS or socket failure, or a
// timeout), RenderOptionError (an option that cannot be used, before any request is made) or
// RenderCancelled (the signal was cancelled).

const val DEFAULT_URL = "https://doc-render.aat.platform.hmcts.net"

enum class RenderFormat(val id: String) {
    PDF("pdf"),
    DOCX("docx"),
    DOC("doc"),
    ODT("odt"),
    HTML("html"),
    TXT("txt"),
    ;

    companion object {
        fun parse(text: String): RenderFormat =
            entries.firstOrNull { it.id == text } ?: throw RenderOptionError("format is one of: ${FORMATS.joinToString(" ") { it.id }}")
    }
}

val FORMATS: List<RenderFormat> = RenderFormat.entries

private const val TIMEOUT_MS = 120_000L

/** [status] is the HTTP status; [lines] is what to show a person: the distinct lines of the service's messages, or the start of the body. */
class RenderError(
    message: String,
    val status: Int = 0,
    val shortMsg: String? = null,
    val longMsg: String? = null,
    val lines: List<String> = emptyList(),
) : Exception(message)

/** [tls] is true when the host answered but the TLS handshake or the socket failed, which points at the network path rather than at the service being down. */
class RenderUnreachable(
    message: String,
    val url: String? = null,
    val code: String? = null,
    val tls: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

class RenderOptionError(message: String) : IllegalArgumentException(message)

class RenderCancelled : CancellationException("Render cancelled")

class CancellationSignal {
    private val listeners = ArrayList<() -> Unit>()

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() {
        val toRun = synchronized(this) {
            if (isCancelled) return
            isCancelled = true
            listeners.toList().also { listeners.clear() }
        }
        toRun.forEach { it() }
    }

    /** Runs [listener] on cancel, at once when already cancelled. */
    fun onCancel(listener: () -> Unit): () -> Unit {
        val now = synchronized(this) {
            if (!isCancelled) listeners.add(listener)
            isCancelled
        }
        if (now) listener()
        return { synchronized(this) { listeners.remove(listener) } }
    }
}

class FormPart(val name: String, val bytes: ByteArray, val filename: String? = null, val contentType: String? = null) {
    val text: String get() = String(bytes, Charsets.UTF_8)
}

class RenderRequest(val url: String, val parts: List<FormPart>) {
    /** The multipart body and the `Content-Type` header that names its boundary. */
    fun multipart(): Pair<String, ByteArray> {
        val boundary = "----hmcts${UUID.randomUUID().toString().replace("-", "")}"
        val out = ByteArrayOutputStream()
        for (part in parts) {
            out.write("--$boundary\r\n".toByteArray())
            val file = part.filename?.let { "; filename=\"${it.replace("\"", "%22").replace("\r", "%0D").replace("\n", "%0A")}\"" }.orEmpty()
            out.write("Content-Disposition: form-data; name=\"${part.name}\"$file\r\n".toByteArray())
            part.contentType?.let { out.write("Content-Type: $it\r\n".toByteArray()) }
            out.write("\r\n".toByteArray())
            out.write(part.bytes)
            out.write("\r\n".toByteArray())
        }
        out.write("--$boundary--\r\n".toByteArray())
        return "multipart/form-data; boundary=$boundary" to out.toByteArray()
    }
}

class RenderResponse(val status: Int, val contentType: String?, val bytes: ByteArray)

/**
 * A failure to get any answer. [code] is the underlying error code (ENOTFOUND, ECONNRESET, ERR_TLS_...) when
 * there is one and [causeMessage] the underlying message; [timedOut] marks a request that ran out of time.
 */
class TransportException(
    message: String,
    val code: String? = null,
    val causeMessage: String? = null,
    val timedOut: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Sends one request and returns the answer; throws [TransportException] when there is none and [RenderCancelled] when [signal] is cancelled. */
fun interface RenderTransport {
    fun send(request: RenderRequest, signal: CancellationSignal?, timeoutMs: Long): RenderResponse
}

object JdkRenderTransport : RenderTransport {
    private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    override fun send(request: RenderRequest, signal: CancellationSignal?, timeoutMs: Long): RenderResponse {
        val (contentType, body) = request.multipart()
        val http = HttpRequest.newBuilder(URI.create(request.url))
            .timeout(Duration.ofMillis(timeoutMs))
            .header("Content-Type", contentType)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val future: CompletableFuture<HttpResponse<ByteArray>> = client.sendAsync(http, HttpResponse.BodyHandlers.ofByteArray())
        val unsubscribe = signal?.onCancel { future.cancel(true) }
        try {
            val response = future.get()
            return RenderResponse(response.statusCode(), response.headers().firstValue("content-type").orElse(null), response.body())
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw RenderCancelled()
        } catch (e: CancellationException) {
            throw RenderCancelled()
        } catch (e: java.util.concurrent.ExecutionException) {
            if (signal?.isCancelled == true) throw RenderCancelled()
            throw classify(e.cause ?: e)
        } catch (e: CompletionException) {
            throw classify(e.cause ?: e)
        } finally {
            unsubscribe?.invoke()
        }
    }

    /** Classifies by the whole cause chain, since the JDK wraps the real failure: an unresolved host arrives as a ConnectException. */
    internal fun classify(e: Throwable): TransportException {
        val chain = generateSequence(e) { it.cause }.take(10).toList()
        fun detail(t: Throwable) = t.message ?: t.javaClass.simpleName
        chain.firstOrNull { it is HttpTimeoutException }?.let { return TransportException(detail(it), timedOut = true, cause = e) }
        chain.firstOrNull { it is UnknownHostException || it is UnresolvedAddressException }
            ?.let { return TransportException(FETCH_FAILED, ENOTFOUND, detail(it), cause = e) }
        chain.firstOrNull { it is ConnectException }?.let { return TransportException(FETCH_FAILED, "ECONNREFUSED", detail(it), cause = e) }
        chain.firstOrNull { it is SSLException }
            ?.let { return TransportException("fetch failed", "ERR_TLS_${it.javaClass.simpleName.uppercase()}", detail(it), cause = e) }
        return TransportException(FETCH_FAILED, "ECONNRESET", detail(chain.last()), cause = e)
    }
}

data class RenderOptions(
    /** The .docx bytes. Give this or [templatePath]. */
    val template: ByteArray? = null,
    /** A .docx file to read. */
    val templatePath: Path? = null,
    /** The merge data, sent as JSON. Give this or [dataPath]. */
    val data: JsonObject? = null,
    /** A JSON file, sent exactly as written. */
    val dataPath: Path? = null,
    val format: RenderFormat = RenderFormat.PDF,
    /** Render field errors into the document instead of failing. */
    val devMode: Boolean = false,
    /** Defaults to DOC_RENDER_URL when set and not empty, else the AAT instance. */
    val url: String? = null,
    /** The template's file name in the request when [template] is bytes. */
    val filename: String? = null,
    /** Cancelling it aborts the request, which then throws [RenderCancelled]. */
    val signal: CancellationSignal? = null,
    val transport: RenderTransport = JdkRenderTransport,
    val env: (String) -> String? = System::getenv,
)

class RenderResult(val bytes: ByteArray, val contentType: String, val format: RenderFormat)

private fun startsWith(bytes: ByteArray, vararg sig: Int) = sig.indices.all { i -> i < bytes.size && (bytes[i].toInt() and 0xff) == sig[i] }

/** Whether [bytes] hold a rendered document of [format]. html and txt have no magic bytes, so they are judged by content type. */
fun isOutput(format: RenderFormat, bytes: ByteArray, contentType: String = ""): Boolean {
    val type = contentType.lowercase()
    return when (format) {
        RenderFormat.PDF -> startsWith(bytes, 0x25, 0x50, 0x44, 0x46)
        RenderFormat.DOCX, RenderFormat.ODT -> startsWith(bytes, 0x50, 0x4b)
        RenderFormat.DOC -> startsWith(bytes, 0xd0, 0xcf, 0x11, 0xe0)
        RenderFormat.HTML -> type.startsWith("text/html")
        RenderFormat.TXT -> type.startsWith("text/plain")
    }
}

private class FailureLines(val lines: List<String>, val shortMsg: String? = null, val longMsg: String? = null)

private fun messageOf(value: kotlinx.serialization.json.JsonElement?): String? =
    (value as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotEmpty() && it != "false" && it != "0" }

private fun failureLines(bytes: ByteArray): FailureLines {
    val body = String(bytes, 0, minOf(bytes.size, 2000), Charsets.UTF_8)
    val json = try {
        Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject
    } catch (_: Exception) {
        null
    }
    val shortMsg = messageOf(json?.get("shortMsg"))
    val longMsg = messageOf(json?.get("longMsg"))
    if (json != null && (shortMsg != null || longMsg != null)) {
        val seen = HashSet<String>()
        val lines = ArrayList<String>()
        for (m in listOfNotNull(shortMsg, longMsg)) {
            for (line in m.split("\n")) if (seen.add(line)) lines.add(line)
        }
        return FailureLines(lines, shortMsg, longMsg)
    }
    return FailureLines(body.split("\n"))
}

private val TLS_CODE = Regex("^(ERR_TLS_|ERR_SSL_|UNABLE_TO_|CERT_|SELF_SIGNED_CERT_|DEPTH_ZERO_SELF_SIGNED_CERT)")
private val UNREACHABLE_CODES = setOf(ENOTFOUND, "EAI_AGAIN", "ECONNREFUSED", "ETIMEDOUT", "EHOSTUNREACH", "ENETUNREACH", "UND_ERR_CONNECT_TIMEOUT")
private val SOCKET_CODES = setOf("UND_ERR_SOCKET", "ECONNRESET")

private fun networkFailure(e: TransportException, url: String, host: String): RenderUnreachable? {
    val code = e.code
    if (e.timedOut) return RenderUnreachable("request to $url timed out", url = url, cause = e)
    if (code == ENOTFOUND || code == "EAI_AGAIN") return RenderUnreachable("cannot resolve $host ($code)", url = url, code = code, cause = e)
    if (code in UNREACHABLE_CODES) return RenderUnreachable("cannot reach $url ($code)", url = url, code = code, cause = e)
    if (code != null && (TLS_CODE.containsMatchIn(code) || code in SOCKET_CODES)) {
        val detail = if (!e.causeMessage.isNullOrEmpty() && e.causeMessage != code) "$code: ${e.causeMessage}" else code
        return RenderUnreachable(
            "TLS or network failure talking to $url ($detail); the VPN or the network is probably at fault",
            url = url,
            code = code,
            tls = true,
            cause = e,
        )
    }
    return null
}

private fun failureDetail(e: TransportException): String {
    val parts = listOfNotNull(e.code, e.causeMessage).filter { it.isNotEmpty() }.distinct()
    return if (parts.isNotEmpty()) "${e.message} (${parts.joinToString(": ")})" else e.message.orEmpty()
}

private class ServiceUrl(val text: String, val host: String)

private fun invalidUrl(text: String) = RenderOptionError("the service URL is not a valid URL: $text")

private fun serviceUrl(url: String?, env: (String) -> String?): ServiceUrl {
    val text = url?.takeIf { it.isNotEmpty() } ?: env("DOC_RENDER_URL")?.takeIf { it.isNotEmpty() } ?: DEFAULT_URL
    val parsed = try {
        URI(text)
    } catch (_: Exception) {
        throw invalidUrl(text)
    }
    val scheme = parsed.scheme ?: throw invalidUrl(text)
    if (scheme != "http" && scheme != "https") throw RenderOptionError("the service URL must start with http:// or https://: $text")
    val host = parsed.rawAuthority?.takeIf { it.isNotEmpty() } ?: throw invalidUrl(text)
    return ServiceUrl(text.trimEnd('/'), host)
}

/** Exactly one of template and templatePath, and one of data and dataPath, is required. */
fun renderFile(options: RenderOptions): RenderResult {
    val format = options.format
    if ((options.template == null) == (options.templatePath == null)) {
        throw RenderOptionError("give exactly one of template (bytes) and templatePath")
    }
    if ((options.data == null) == (options.dataPath == null)) throw RenderOptionError("give exactly one of data (an object) and dataPath")
    val target = serviceUrl(options.url, options.env)
    val templateName = options.templatePath?.fileName?.toString() ?: options.filename ?: "template.docx"
    val templateBytes = options.template ?: Files.readAllBytes(options.templatePath!!)
    val dataText = options.dataPath?.let { Files.readString(it) } ?: options.data.toString()

    val request = RenderRequest(
        "${target.text}/api/render",
        listOf(
            FormPart("templateFile", templateBytes, templateName, "application/octet-stream"),
            FormPart("data", dataText.toByteArray(Charsets.UTF_8), "data.json", "application/json"),
            FormPart("outputFormat", format.id.toByteArray()),
            FormPart("devMode", options.devMode.toString().toByteArray()),
        ),
    )

    if (options.signal?.isCancelled == true) throw RenderCancelled()
    val response = sendRequest(options, request, target)

    val bytes = response.bytes
    val contentType = response.contentType ?: ""
    if (response.status != 200 || bytes.isEmpty()) {
        val failure = failureLines(bytes)
        throw RenderError("render failed (HTTP ${response.status}):", response.status, failure.shortMsg, failure.longMsg, failure.lines)
    }
    if (!isOutput(format, bytes, contentType)) {
        val start = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
            .replace(Regex("[^\\x20-\\x7e\\n]"), "?")
            .trimEnd('\n')
        throw RenderError(
            "render failed: the response is not a ${format.id} (HTTP ${response.status}, content-type ${contentType.ifEmpty { "none" }}); it starts:",
            response.status,
            lines = start.split("\n"),
        )
    }
    return RenderResult(bytes, contentType, format)
}

private fun sendRequest(options: RenderOptions, request: RenderRequest, target: ServiceUrl): RenderResponse =
    try {
        options.transport.send(request, options.signal, TIMEOUT_MS)
    } catch (e: RenderCancelled) {
        throw e
    } catch (e: TransportException) {
        if (options.signal?.isCancelled == true) throw RenderCancelled()
        throw networkFailure(e, target.text, target.host) ?: RenderError("request to ${target.text} failed: ${failureDetail(e)}")
    }
