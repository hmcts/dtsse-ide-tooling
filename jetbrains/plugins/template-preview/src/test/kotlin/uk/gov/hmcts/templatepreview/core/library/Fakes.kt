package uk.gov.hmcts.templatepreview.core.library

import uk.gov.hmcts.docmosis.CancellationSignal
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Call(val url: String, val headers: Map<String, String>, val signal: CancellationSignal?) {
    val pathAndQuery: String get() = URI.create(url).let { it.rawPath + (it.rawQuery?.let { q -> "?$q" } ?: "") }
}

typealias Route = (Call) -> GitHubResponse

/** A GitHub that answers from [routes], keyed by the URL's path and query, and records each call. */
class FakeHttp(routes: Map<String, Route> = emptyMap()) : GitHubHttp {
    val routes = LinkedHashMap(routes)
    val calls = CopyOnWriteArrayList<Call>()

    override fun get(url: String, headers: Map<String, String>, signal: CancellationSignal?): GitHubResponse {
        val call = Call(url, headers, signal)
        calls.add(call)
        val route = routes[call.pathAndQuery] ?: return response(404, """{"message":"Not Found"}""")
        return route(call)
    }

    fun count(part: String) = calls.count { part in it.url }
}

/** A latch a test opens when it chooses, to hold a fake response back. */
class Gate {
    private val latch = CountDownLatch(1)

    fun open() = latch.countDown()

    fun await() = latch.await(10, TimeUnit.SECONDS)
}

fun response(status: Int = 200, body: String = "", headers: Map<String, String> = emptyMap(), statusText: String = ""): GitHubResponse =
    GitHubResponse(status, statusText, headers.mapKeys { it.key.lowercase() }, body.toByteArray())

fun bytesResponse(bytes: ByteArray) = GitHubResponse(200, "", emptyMap(), bytes)

fun json(body: String, headers: Map<String, String> = emptyMap()) = response(200, body, mapOf("content-type" to "application/json") + headers)

fun unauthorized() = response(401, """{"message":"Bad credentials"}""")

fun blobEntry(path: String, sha: String = "sha-$path", size: Int = 100) = """{"path":"$path","mode":"100644","type":"blob","sha":"$sha","size":$size}"""

fun treeEntry(path: String, sha: String) = """{"path":"$path","mode":"040000","type":"tree","sha":"$sha"}"""

fun tree(sha: String, truncated: Boolean, vararg entries: String) = json("""{"sha":"$sha","truncated":$truncated,"tree":[${entries.joinToString(",")}]}""")

fun template(path: String, sha: String = "sha-$path", size: Long = 1) = Template(path, sha, size)

fun parseLibraries(json: String) = parseLibraries(kotlinx.serialization.json.Json.parseToJsonElement(json))
