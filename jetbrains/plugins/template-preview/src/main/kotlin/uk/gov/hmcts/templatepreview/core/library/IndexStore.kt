package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool

const val MIN_CHECK_INTERVAL_MS = 5 * 60 * 1000L

data class LibraryIndex(
    val id: String,
    /** The commit the listing came from. */
    val commit: String,
    /** The ETag of the commit lookup, for a conditional recheck. */
    val etag: String?,
    val checkedAt: Long,
    val templates: List<Template>,
) {
    fun toJson(): JsonObject =
        JsonObject(
            linkedMapOf(
                "version" to JsonPrimitive(1),
                "id" to JsonPrimitive(id),
                "commit" to JsonPrimitive(commit),
                "etag" to (etag?.let(::JsonPrimitive) ?: JsonNull),
                "checkedAt" to JsonPrimitive(checkedAt),
                "templates" to
                    JsonArray(
                        templates.map {
                            JsonObject(linkedMapOf("path" to JsonPrimitive(it.path), "sha" to JsonPrimitive(it.sha), "size" to JsonPrimitive(it.size)))
                        },
                    ),
            ),
        )

    companion object {
        /** Null for anything that isn't a listing this version wrote. */
        fun fromJson(value: JsonElement?): LibraryIndex? {
            val obj = value as? JsonObject ?: return null
            fun string(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if ((obj["version"] as? JsonPrimitive)?.longOrNull != 1L) return null
            val id = string("id") ?: return null
            val commit = string("commit") ?: return null
            val checkedAt = (obj["checkedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val templates = (obj["templates"] as? JsonArray)?.map {
                val t = it as? JsonObject ?: return null
                Template(
                    (t["path"] as? JsonPrimitive)?.content ?: return null,
                    (t["sha"] as? JsonPrimitive)?.content ?: return null,
                    (t["size"] as? JsonPrimitive)?.longOrNull ?: 0,
                )
            } ?: return null
            return LibraryIndex(id, commit, string("etag"), checkedAt, templates)
        }
    }
}

data class Revalidation(
    val index: LibraryIndex,
    /** The commit lookup ran (it didn't fall inside the minimum interval). */
    val checked: Boolean,
    /** The listing was fetched again because the ref moved. */
    val changed: Boolean,
)

/** The persisted template listing of each library, rechecked against the ref's commit. */
class IndexStore(
    private val dir: Path,
    private val now: () -> Long = System::currentTimeMillis,
    private val executor: Executor = ForkJoinPool.commonPool(),
) {
    private class Running(val client: GitHubClient, val force: Boolean) {
        lateinit var future: CompletableFuture<Revalidation>
    }

    private val memory = ConcurrentHashMap<String, LibraryIndex>()
    private val inFlight = HashMap<String, Running>()

    fun file(id: String): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return dir.resolve("${hash.take(16)}.json")
    }

    fun load(library: LibraryConfig): LibraryIndex? {
        memory[library.id]?.let { return it }
        val stored = LibraryIndex.fromJson(readJson(file(library.id)))
        if (stored == null || stored.id != library.id) return null
        memory[library.id] = stored
        return stored
    }

    /**
     * Rechecks the ref unless it was checked within [minIntervalMs]; refetches the listing only when the commit
     * changed. A call joins a check already running with the same client, unless it is forced and that one isn't.
     * Otherwise it runs after that check, so a forced Refresh, or a new token after signing in, gets a result of
     * its own.
     */
    fun revalidate(
        library: LibraryConfig,
        client: GitHubClient,
        force: Boolean = false,
        minIntervalMs: Long = MIN_CHECK_INTERVAL_MS,
    ): CompletableFuture<Revalidation> =
        synchronized(inFlight) {
            val running = inFlight[library.id]
            if (running != null && running.client === client && (running.force || !force)) return running.future
            val after: CompletableFuture<Any?> =
                running?.future?.handle { _, _ -> null } ?: CompletableFuture.completedFuture(null)
            val entry = Running(client, force)
            // Registered before the work is started: an executor that runs it inline finishes, and unregisters, within the call.
            inFlight[library.id] = entry
            entry.future =
                after.thenApplyAsync({ run(library, client, force, minIntervalMs) }, executor).whenComplete { _, _ ->
                    synchronized(inFlight) { if (inFlight[library.id] === entry) inFlight.remove(library.id) }
                }
            entry.future
        }

    private fun run(library: LibraryConfig, client: GitHubClient, force: Boolean, minIntervalMs: Long): Revalidation {
        val current = load(library)
        if (current != null && !force && now() - current.checkedAt < minIntervalMs) {
            return Revalidation(current, checked = false, changed = false)
        }

        val check = client.commit(library.owner, library.repo, library.ref, current?.etag)
        if (current != null && (check is CommitCheck.Unmodified || (check as CommitCheck.Modified).sha == current.commit)) {
            val etag = if (check is CommitCheck.Modified) check.etag else current.etag
            val index = current.copy(checkedAt = now(), etag = etag)
            save(index)
            return Revalidation(index, checked = true, changed = false)
        }
        val modified =
            check as? CommitCheck.Modified
                ?: throw IllegalStateException("GitHub answered 304 for ${library.owner}/${library.repo} without a cached listing")

        val templates = client.templates(library.owner, library.repo, modified.sha, library.path)
        val index = LibraryIndex(library.id, modified.sha, modified.etag, now(), templates)
        save(index)
        return Revalidation(index, checked = true, changed = true)
    }

    private fun save(index: LibraryIndex) {
        memory[index.id] = index
        writeAtomic(file(index.id), index.toJson().toString())
    }
}

/** Waits for [this] and rethrows the failure itself, not the wrapper the future adds. */
fun <T> CompletableFuture<T>.await(): T =
    try {
        get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } catch (e: CompletionException) {
        throw e.cause ?: e
    }
