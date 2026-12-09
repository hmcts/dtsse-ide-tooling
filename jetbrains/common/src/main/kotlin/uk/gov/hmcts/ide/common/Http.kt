package uk.gov.hmcts.ide.common

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException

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

data class HttpCall(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Long = 15_000,
    /** When it fires the request is abandoned and [HttpTransport.send] throws a [java.util.concurrent.CancellationException]. */
    val cancel: CancelToken? = null,
)

/** `url` is the final URL after redirects. */
data class HttpResult(val status: Int, val body: String, val url: String)

/** Implementations throw [IOException] when the server cannot be reached or the URL is invalid. */
fun interface HttpTransport {
    fun send(call: HttpCall): HttpResult
}

fun basicAuth(username: String, token: String): String =
    "Basic " + Base64.getEncoder().encodeToString("$username:$token".toByteArray(Charsets.UTF_8))

object JdkHttpTransport : HttpTransport {
    private val client: HttpClient =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    override fun send(call: HttpCall): HttpResult {
        val builder =
            try {
                HttpRequest.newBuilder(toUri(call.url))
            } catch (e: IllegalArgumentException) {
                throw IOException("${call.url} isn't a valid URL", e)
            }
        builder.timeout(Duration.ofMillis(call.timeoutMs))
        call.headers.forEach { (name, value) -> builder.header(name, value) }
        val publisher =
            if (call.body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(call.body)
        builder.method(call.method, publisher)
        val future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString())
        call.cancel?.onCancel { future.cancel(true) }
        try {
            val response = future.get()
            return HttpResult(response.statusCode(), response.body(), response.uri().toString())
        } catch (e: ExecutionException) {
            val cause = e.cause
            throw if (cause is IOException) cause else IOException(cause?.message ?: cause?.javaClass?.simpleName, cause)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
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
