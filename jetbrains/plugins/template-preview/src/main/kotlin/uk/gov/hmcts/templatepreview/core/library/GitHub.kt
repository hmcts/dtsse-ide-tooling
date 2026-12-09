package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import uk.gov.hmcts.docmosis.CancellationSignal
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

private const val ACCEPT = "accept"

enum class GitHubErrorKind { UNAUTHORIZED, SSO, NOT_FOUND, RATE_LIMITED, NETWORK, HTTP }

class GitHubError(
    val kind: GitHubErrorKind,
    message: String,
    val status: Int? = null,
    /** The page that authorises the token for the organisation's SAML SSO. */
    val ssoUrl: String? = null,
    val resetAt: Instant? = null,
) : Exception(message)

data class TreeEntry(val path: String, val type: String, val sha: String, val size: Long?)

data class Tree(val sha: String, val tree: List<TreeEntry>, val truncated: Boolean)

sealed interface CommitCheck {
    data object Unmodified : CommitCheck

    data class Modified(val sha: String, val etag: String?) : CommitCheck
}

data class Template(val path: String, val sha: String, val size: Long)

/** [headers] are keyed by lower-case name. */
class GitHubResponse(val status: Int, val statusText: String, val headers: Map<String, String>, val body: ByteArray) {
    val ok: Boolean get() = status in 200..299
    val text: String get() = String(body, Charsets.UTF_8)
}

/** Fetches a URL; throws [IOException] when GitHub can't be reached, and [CancellationException] when [signal] is cancelled. */
fun interface GitHubHttp {
    fun get(url: String, headers: Map<String, String>, signal: CancellationSignal?): GitHubResponse
}

object JdkGitHubHttp : GitHubHttp {
    private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    override fun get(url: String, headers: Map<String, String>, signal: CancellationSignal?): GitHubResponse {
        val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        val future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
        val unsubscribe = signal?.onCancel { future.cancel(true) }
        try {
            val response = future.get()
            val map = HashMap<String, String>()
            response.headers().map().forEach { (name, values) -> values.firstOrNull()?.let { map[name.lowercase()] = it } }
            return GitHubResponse(response.statusCode(), "", map, response.body())
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw CancellationException("interrupted")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExecutionException) {
            if (signal?.isCancelled == true) throw CancellationException("cancelled")
            throw IOException(e.cause?.message ?: e.message, e.cause)
        } catch (e: CompletionException) {
            throw IOException(e.cause?.message ?: e.message, e.cause)
        } finally {
            unsubscribe?.invoke()
        }
    }
}

/** A blob the listing keeps: a .docx under the folder, skipping Word's `~$` lock files. */
fun isTemplate(file: String, prefix: String): Boolean {
    if (prefix.isNotEmpty() && !file.startsWith("$prefix/")) return false
    val name = file.substring(file.lastIndexOf('/') + 1)
    return name.lowercase().endsWith(".docx") && !name.startsWith("~$")
}

private const val API_VERSION = "2022-11-28"
private const val WALK_CONCURRENCY = 8

class GitHubClient(
    private val http: GitHubHttp,
    private val token: String?,
    private val api: String = "https://api.github.com",
) {
    /** Resolves [ref] (or the default branch) to a commit sha, or reports that it matches [etag]. */
    fun commit(owner: String, repo: String, ref: String?, etag: String? = null): CommitCheck {
        val headers = linkedMapOf(ACCEPT to "application/vnd.github.sha")
        if (etag != null) headers["if-none-match"] = etag
        val response = request("/repos/$owner/$repo/commits/${encode(ref ?: "HEAD")}", headers, "$owner/$repo")
        if (response.status == 304) return CommitCheck.Unmodified
        return CommitCheck.Modified(response.text.trim(), response.headers["etag"])
    }

    fun tree(owner: String, repo: String, sha: String, recursive: Boolean, signal: CancellationSignal? = null): Tree {
        val query = if (recursive) "?recursive=1" else ""
        val response = request("/repos/$owner/$repo/git/trees/$sha$query", mapOf(ACCEPT to "application/vnd.github+json"), "$owner/$repo", signal)
        val json = Json.parseToJsonElement(response.text) as JsonObject
        val entries =
            (json["tree"] as? JsonArray).orEmpty().mapNotNull { element ->
                val entry = element as? JsonObject ?: return@mapNotNull null
                TreeEntry(
                    path = (entry["path"] as JsonPrimitive).content,
                    type = (entry["type"] as JsonPrimitive).content,
                    sha = (entry["sha"] as JsonPrimitive).content,
                    size = (entry["size"] as? JsonPrimitive)?.longOrNull,
                )
            }
        return Tree(
            sha = (json["sha"] as? JsonPrimitive)?.content ?: "",
            tree = entries,
            truncated = (json["truncated"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    fun blob(owner: String, repo: String, sha: String): ByteArray =
        request("/repos/$owner/$repo/git/blobs/$sha", mapOf(ACCEPT to "application/vnd.github.raw"), "$owner/$repo").body

    /**
     * Every template under [prefix] at commit [sha]. One recursive tree call covers most repos; when GitHub
     * truncates it, walks the folders under [prefix] one tree at a time.
     */
    fun templates(owner: String, repo: String, sha: String, prefix: String): List<Template> {
        val full = tree(owner, repo, sha, true)
        if (!full.truncated) return toTemplates(full.tree, "", prefix)

        val root = descend(owner, repo, sha, prefix) ?: return emptyList()
        return walkFolders(owner, repo, root, prefix)
    }

    /** The tree of the folder [prefix] at commit [sha], null when the repo has no such folder. */
    private fun descend(owner: String, repo: String, sha: String, prefix: String): Tree? {
        var root = tree(owner, repo, sha, false)
        for (part in if (prefix.isNotEmpty()) prefix.split('/') else emptyList()) {
            val next = root.tree.firstOrNull { it.type == "tree" && it.path == part } ?: return null
            root = tree(owner, repo, next.sha, false)
        }
        return root
    }

    /** Lists every template below [root], which holds the folder [prefix], with a pool of workers taking one folder's tree at a time. */
    private fun walkFolders(owner: String, repo: String, root: Tree, prefix: String): List<Template> {
        val found = ArrayList<Template>()
        val queue = ConcurrentLinkedQueue<Pair<String, String>>()
        val visit = { listing: Tree, base: String ->
            val children = listing.tree.filter { it.type == "tree" }.map { it.sha to if (base.isNotEmpty()) "$base/${it.path}" else it.path }
            synchronized(found) {
                queue.addAll(children)
                found.addAll(toTemplates(listing.tree, base, prefix))
            }
        }
        visit(root, prefix)
        // The first failure fails the walk: the other workers stop taking folders and their requests are cancelled.
        val stop = CancellationSignal()
        val failure = AtomicReference<Throwable?>()
        val worker = Runnable {
            try {
                while (!stop.isCancelled) {
                    val (treeSha, base) = queue.poll() ?: return@Runnable
                    visit(tree(owner, repo, treeSha, false, stop), base)
                }
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
                stop.cancel()
            }
        }
        val pool = Executors.newFixedThreadPool(WALK_CONCURRENCY) { runnable -> Thread(runnable, "template-walk").apply { isDaemon = true } }
        try {
            // Workers that find the queue empty exit early, so keep starting them while folders are queued.
            while (queue.isNotEmpty() && failure.get() == null) {
                val batch = (0 until minOf(WALK_CONCURRENCY, queue.size)).map { pool.submit(worker) }
                batch.forEach { it.get() }
            }
        } finally {
            pool.shutdown()
        }
        failure.get()?.let { throw it }
        return found.sortedBy { it.path }
    }

    private fun request(route: String, headers: Map<String, String>, repo: String, signal: CancellationSignal? = null): GitHubResponse {
        val all = linkedMapOf("x-github-api-version" to API_VERSION, "user-agent" to "hmcts-template-preview")
        all.putAll(headers)
        if (token != null) all["authorization"] = "Bearer $token"
        val response =
            try {
                http.get("$api$route", all, signal)
            } catch (e: IOException) {
                throw GitHubError(GitHubErrorKind.NETWORK, "Can't reach GitHub: ${e.message ?: e.javaClass.simpleName}")
            }
        if (response.ok || response.status == 304) return response
        throw errorFor(response, repo)
    }

    private fun encode(ref: String): String = URLEncoder.encode(ref, Charsets.UTF_8).replace("+", "%20")
}

private fun toTemplates(entries: List<TreeEntry>, base: String, prefix: String): List<Template> =
    entries.filter { it.type == "blob" }.mapNotNull { entry ->
        val file = if (base.isNotEmpty()) "$base/${entry.path}" else entry.path
        if (isTemplate(file, prefix)) Template(file, entry.sha, entry.size ?: 0) else null
    }

/** The SSO link is opened in the browser, so only an https page on github.com is kept. */
private fun githubPage(candidate: String?): String? {
    if (candidate == null) return null
    val uri = try { URI.create(candidate) } catch (_: IllegalArgumentException) { return null }
    return candidate.takeIf { uri.scheme == "https" && uri.host == "github.com" }
}

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

private fun rateLimitError(headers: Map<String, String>, status: Int): GitHubError {
    // retry-after comes with a secondary limit, which applies even when the primary limit has requests left.
    val retry = headers["retry-after"]?.toLongOrNull()
    val reset = headers["x-ratelimit-reset"]?.toLongOrNull()
    val resetAt =
        when {
            retry != null && retry > 0 -> Instant.now().plusSeconds(retry)
            reset != null && reset > 0 -> Instant.ofEpochSecond(reset)
            else -> null
        }
    return GitHubError(
        GitHubErrorKind.RATE_LIMITED,
        "GitHub's rate limit is used up${if (resetAt != null) "; it resets at ${TIME.format(resetAt)}" else ""}.",
        status,
        null,
        resetAt,
    )
}

fun errorFor(response: GitHubResponse, repo: String): GitHubError {
    val status = response.status
    val headers = response.headers
    if (status == 401) return GitHubError(GitHubErrorKind.UNAUTHORIZED, "GitHub rejected the token. Sign in to GitHub again.", status)

    val sso = headers["x-github-sso"]
    if (status == 403 && sso != null) {
        val url = githubPage(Regex("url=([^;\\s]+)").find(sso)?.groupValues?.get(1))
        return GitHubError(
            GitHubErrorKind.SSO,
            "The GitHub token isn't authorised for the organisation that owns $repo. Authorise it for SAML single sign-on${if (url != null) ": $url" else "."}",
            status,
            url,
        )
    }

    if (status == 429 || (status == 403 && (headers["x-ratelimit-remaining"] == "0" || "retry-after" in headers))) {
        return rateLimitError(headers, status)
    }

    if (status == 404) {
        return GitHubError(GitHubErrorKind.NOT_FOUND, "$repo doesn't exist, or the GitHub account you're signed in with can't see it.", status)
    }
    val reason = listOf(status.toString(), response.statusText).filter { it.isNotBlank() }.joinToString(" ")
    return GitHubError(GitHubErrorKind.HTTP, "GitHub answered $reason for $repo.", status)
}
