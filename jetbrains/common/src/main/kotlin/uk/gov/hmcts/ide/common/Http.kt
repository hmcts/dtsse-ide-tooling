package uk.gov.hmcts.ide.common

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64

data class HttpCall(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Long = 15_000,
)

/** `url` is the final URL after redirects. */
data class HttpResult(val status: Int, val body: String, val url: String)

/** Implementations throw [IOException] when the server cannot be reached. */
fun interface HttpTransport {
    fun send(call: HttpCall): HttpResult
}

fun basicAuth(username: String, token: String): String =
    "Basic " + Base64.getEncoder().encodeToString("$username:$token".toByteArray(Charsets.UTF_8))

object JdkHttpTransport : HttpTransport {
    private val client: HttpClient =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    override fun send(call: HttpCall): HttpResult {
        val builder = HttpRequest.newBuilder(toUri(call.url)).timeout(Duration.ofMillis(call.timeoutMs))
        call.headers.forEach { (name, value) -> builder.header(name, value) }
        val publisher =
            if (call.body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(call.body)
        builder.method(call.method, publisher)
        try {
            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            return HttpResult(response.statusCode(), response.body(), response.uri().toString())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted", e)
        }
    }

    /** Jenkins `tree=` selectors contain characters a URI rejects; the browser `fetch` encodes them silently. */
    internal fun toUri(url: String): URI {
        val encoded = StringBuilder(url.length)
        for (ch in url) {
            when (ch) {
                '[', ']', '{', '}', '|', '"', '<', '>', ' ', '^', '`' -> encoded.append('%').append("%02X".format(ch.code))
                else -> encoded.append(ch)
            }
        }
        return URI.create(encoded.toString())
    }
}
