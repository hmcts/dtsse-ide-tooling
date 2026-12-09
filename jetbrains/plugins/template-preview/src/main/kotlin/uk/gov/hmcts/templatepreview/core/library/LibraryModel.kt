package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.JsonElement
import uk.gov.hmcts.templatepreview.core.errorMessage
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

enum class ViewState { NO_LIBRARIES, SIGNED_OUT, LOADING, ERROR, EMPTY, READY }

sealed interface LibraryNode {
    data class Library(val library: LibraryConfig) : LibraryNode

    data class Folder(val library: LibraryConfig, val folder: String) : LibraryNode

    data class TemplateFile(val library: LibraryConfig, val template: Template) : LibraryNode
}

/** What a tree row shows. */
data class NodeView(
    val label: String,
    val description: String?,
    val tooltip: String?,
    val expandable: Boolean,
    /** A library whose last check failed. */
    val failed: Boolean = false,
)

/** What the model needs from its surroundings. Every callback may arrive on any thread. */
interface LibraryHost {
    fun log(line: String)

    /** [message] is a line to show above the tree, or null. */
    fun stateChanged(state: ViewState, message: String?)

    /** The listings changed, so the tree should be rebuilt. */
    fun listingsChanged()

    /** A failure the user asked for, or one with no saved list to fall back on. */
    fun notifyError(error: Throwable)

    fun offerSignIn(text: String)

    fun openPreview(file: Path)

    /** The cached copy of a template that may be open was replaced on disk, so whatever shows it should reload. */
    fun fileUpdated(file: Path)
}

class SignInNeeded : Exception("Not signed in to GitHub")

private fun isUnauthorized(error: Throwable?): Boolean = error is GitHubError && error.kind == GitHubErrorKind.UNAUTHORIZED

private class Listing(@Volatile var index: LibraryIndex, val map: FolderMap)

/**
 * The Templates view's logic: lists the configured libraries' templates, keeps the listings fresh against GitHub
 * and downloads templates to open. Methods block, so call them off the event dispatch thread.
 */
class LibraryModel(
    storage: Path,
    private val host: LibraryHost,
    /** The `templateLibraries` setting as it is now. */
    private val settings: () -> JsonElement?,
    private val tokenProviders: () -> List<TokenProvider>,
    private val http: GitHubHttp = JdkGitHubHttp,
    private val background: Executor = Executor { Thread(it, "template-library").apply { isDaemon = true }.start() },
    indexExecutor: Executor = background,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val store = IndexStore(storage.resolve("library-index"), now, indexExecutor)
    private val blobs = BlobCache(storage)
    private val listings = ConcurrentHashMap<String, Listing>()
    private val errors = ConcurrentHashMap<String, Throwable>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val notified: MutableSet<Throwable> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    private val rejected: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val tokenOf = Collections.synchronizedMap(IdentityHashMap<GitHubClient, String>())

    @Volatile private var libraries: List<LibraryConfig> = emptyList()

    @Volatile private var configErrors: List<String> = emptyList()

    private var current: GitHubClient? = null
    private var token: Token? = null
    private var tokenResolved = false

    @Volatile private var signedOut = false

    /** Guards the cached-listing load alone, so the event dispatch thread never waits on a lock held across token lookups. */
    private val cacheLock = Any()

    @Volatile private var cachedLoaded = false

    @Volatile private var started = false

    init {
        readConfig()
        updateState()
    }

    val configuredLibraries: List<LibraryConfig> get() = libraries

    fun hasListing(library: LibraryConfig): Boolean = listings.containsKey(library.id)

    /** The children of [node], or the roots when it is null. Kicks off the first check of the libraries. */
    fun children(node: LibraryNode?): List<LibraryNode> {
        if (node == null) {
            loadCached()
            if (!started) {
                started = true
                background.execute { revalidate(false) }
            }
            if (libraries.none { listings.containsKey(it.id) }) return emptyList()
            if (libraries.size == 1) return folderChildren(libraries[0], "")
            return libraries.map { LibraryNode.Library(it) }
        }
        return when (node) {
            is LibraryNode.Library -> folderChildren(node.library, "")
            is LibraryNode.Folder -> folderChildren(node.library, node.folder)
            is LibraryNode.TemplateFile -> emptyList()
        }
    }

    fun describe(node: LibraryNode): NodeView =
        when (node) {
            is LibraryNode.Library -> libraryView(node.library)
            is LibraryNode.Folder -> NodeView(baseName(node.folder), null, null, true)
            is LibraryNode.TemplateFile -> {
                val (library, template) = node
                NodeView(baseName(template.path), formatSize(template.size), tooltip(library, template, listings[library.id]?.index), false)
            }
        }

    private fun libraryView(library: LibraryConfig): NodeView {
        val listing = listings[library.id]
        val error = errors[library.id]
        val ref = library.ref ?: "default branch"
        val description = if (error != null) errorMessage(error) else if (listing != null) "$ref · ${listing.index.templates.size}" else "Loading..."
        val tooltip =
            "${library.owner}/${library.repo}${if (library.path.isNotEmpty()) "/${library.path}" else ""} @ $ref" +
                (if (listing != null) " (${listing.index.commit.take(7)})" else "") +
                (if (error != null) "\n${errorMessage(error)}" else "")
        return NodeView(library.label, description, tooltip, listing != null, failed = error != null)
    }

    private fun folderChildren(library: LibraryConfig, folder: String): List<LibraryNode> {
        val listing = listings[library.id] ?: return emptyList()
        val (folders, files) = listing.map.children(folder).let { it.folders to it.files }
        return folders.map { LibraryNode.Folder(library, it) } + files.map { LibraryNode.TemplateFile(library, it) }
    }

    private fun readConfig() {
        val parsed = parseLibraries(settings())
        libraries = parsed.libraries
        configErrors = parsed.errors
        for (problem in parsed.errors + parsed.warnings) host.log("templateLibraries: $problem")
    }

    private fun isConfigured(library: LibraryConfig): Boolean = libraries.any { it.id == library.id }

    /** Called when the `templateLibraries` setting changes. */
    fun reconfigure() {
        readConfig()
        for (id in listings.keys + errors.keys + failedAt.keys) {
            if (libraries.none { it.id == id }) {
                listings.remove(id)
                errors.remove(id)
                failedAt.remove(id)
            }
        }
        synchronized(cacheLock) { cachedLoaded = false }
        refreshView()
        if (started) {
            loadCached()
            revalidate(false)
        }
    }

    /** Reads the persisted listings, without touching the network. */
    fun loadCached() {
        if (cachedLoaded) return
        synchronized(cacheLock) {
            if (cachedLoaded) return
            for (library in libraries.filter { !listings.containsKey(it.id) }) {
                try {
                    store.load(library)?.let { setListing(library, it) }
                } catch (e: Exception) {
                    host.log("Couldn't read the cached list for ${library.label}: ${errorMessage(e)}")
                }
            }
            cachedLoaded = true
        }
        updateState()
    }

    /** Ignored for a library that has been removed from the settings since its check started. */
    private fun setListing(library: LibraryConfig, index: LibraryIndex) {
        if (!isConfigured(library)) return
        val existing = listings[library.id]
        if (existing != null && existing.index.commit == index.commit && existing.index.templates == index.templates) {
            existing.index = index
            return
        }
        listings[library.id] = Listing(index, FolderMap(index.templates, library.path))
    }

    @Synchronized
    private fun resolvedToken(): Token? {
        if (!tokenResolved) {
            token = resolveToken(tokenProviders(), rejected)
            tokenResolved = true
        }
        return token
    }

    @Synchronized
    private fun forgetToken() {
        token = null
        tokenResolved = false
    }

    @Synchronized
    private fun client(): GitHubClient? {
        val token = resolvedToken()
        signedOut = token == null
        if (token == null) return null
        val existing = current
        if (existing == null || tokenOf[existing] != token.value) {
            val created = GitHubClient(http, token.value)
            tokenOf[created] = token.value
            current = created
        }
        return current
    }

    /** Stops using a token GitHub answered 401 for, so the next lookup tries the other source. */
    @Synchronized
    private fun reject(client: GitHubClient) {
        tokenOf[client]?.let { rejected.add(it) }
        if (current === client) current = null
        forgetToken()
    }

    /** Runs [work] with a client; after a 401, once more with the next token available. */
    private fun <T> withClient(work: (GitHubClient) -> T): T {
        val client = client() ?: throw SignInNeeded()
        try {
            return work(client)
        } catch (error: GitHubError) {
            if (!isUnauthorized(error)) throw error
            reject(client)
            val next = client() ?: throw error
            try {
                return work(next)
            } catch (retryError: GitHubError) {
                if (isUnauthorized(retryError)) reject(next)
                throw retryError
            }
        }
    }

    /**
     * Rechecks every library, or just [only]. [force] skips the minimum interval. Failures raise a notification
     * when the user asked, or when there is no saved list to fall back on. Each call reads the libraries
     * configured now; checks already running for them are joined in the index store.
     */
    fun revalidate(force: Boolean, sessionsChanged: Boolean = false, only: List<LibraryConfig>? = null) {
        val retryFailed = force || sessionsChanged
        if (libraries.isEmpty()) {
            updateState()
            return
        }
        loadCached()
        val due =
            (only ?: libraries).filter { library ->
                isConfigured(library) && (retryFailed || now() - (failedAt[library.id] ?: 0) >= MIN_CHECK_INTERVAL_MS)
            }
        if (due.isEmpty()) return
        updateState(ViewState.LOADING)
        if (retryFailed && signedOut) forgetToken()
        val client = client()
        if (client == null) {
            updateState()
            if (force) host.offerSignIn("Sign in to GitHub to list the templates.")
            return
        }
        val unlisted = due.filter { !listings.containsKey(it.id) }.map { it.id }.toSet()
        val failures = retryUnauthorized(due, client, check(due, client, force), force)
        reportFailures(failures, unlisted, force)
    }

    /** Rechecks the libraries the token was rejected for with a fresh one; returns [failures] with their outcome replaced. */
    private fun retryUnauthorized(due: List<LibraryConfig>, client: GitHubClient, failures: Map<LibraryConfig, Throwable>, force: Boolean): Map<LibraryConfig, Throwable> {
        val unauthorized = due.filter { isUnauthorized(failures[it]) }
        if (unauthorized.isEmpty()) return failures
        reject(client)
        val next = client() ?: return failures
        val retried = check(unauthorized, next, force)
        if (unauthorized.any { isUnauthorized(retried[it]) }) {
            reject(next)
            signedOut = true
        }
        return (failures - unauthorized.toSet()) + retried
    }

    private fun reportFailures(failures: Map<LibraryConfig, Throwable>, unlisted: Set<String>, force: Boolean) {
        val notify = LinkedHashMap<String, Throwable>()
        for ((library, failure) in failures) {
            if (!isConfigured(library)) continue
            errors[library.id] = failure
            failedAt[library.id] = now()
            if (force || library.id in unlisted) notify[errorMessage(failure)] = failure
        }
        refreshView()
        for (failure in notify.values) if (notified.add(failure)) host.notifyError(failure)
    }

    /** Checks each library with [client], recording the listings it gets, and returns the failures. */
    private fun check(libs: List<LibraryConfig>, client: GitHubClient, force: Boolean): Map<LibraryConfig, Throwable> {
        val failures = LinkedHashMap<LibraryConfig, Throwable>()
        val pending = libs.map { it to store.revalidate(it, client, force) }
        for ((library, future) in pending) {
            try {
                val result = future.await()
                if (!isConfigured(library)) continue
                errors.remove(library.id)
                failedAt.remove(library.id)
                setListing(library, result.index)
                if (result.changed) host.log("${library.label}: ${result.index.templates.size} templates at ${result.index.commit.take(7)}")
            } catch (error: Exception) {
                failures[library] = error
                if (isConfigured(library)) host.log("${library.label}: ${errorMessage(error)}")
            }
        }
        return failures
    }

    private fun refreshView() {
        host.listingsChanged()
        updateState()
    }

    private fun updateState(override: ViewState? = null) {
        val listed = libraries.mapNotNull { listings[it.id] }
        val hasListing = listed.isNotEmpty()
        val state =
            when {
                libraries.isEmpty() -> ViewState.NO_LIBRARIES
                hasListing -> if (listed.any { it.index.templates.isNotEmpty() }) ViewState.READY else ViewState.EMPTY
                signedOut -> ViewState.SIGNED_OUT
                override != null -> override
                libraries.all { errors.containsKey(it.id) } -> ViewState.ERROR
                else -> ViewState.LOADING
            }
        val notes = ArrayList<String>()
        if (configErrors.isNotEmpty()) notes.add("Some template libraries are misconfigured: ${configErrors.joinToString("; ")}.")
        if (hasListing && signedOut) notes.add("Showing the saved list. Sign in to GitHub to check for changes.")
        if (libraries.size == 1 || !hasListing) {
            notes.addAll(libraries.mapNotNull { errors[it.id]?.let(::errorMessage) }.distinct())
        }
        host.stateChanged(state, notes.takeIf { it.isNotEmpty() }?.joinToString(" "))
    }

    /** Uses a token the user just saved, then checks the libraries again. */
    fun useToken(value: String) {
        rejected.remove(value)
        synchronized(this) {
            token = Token(value, TokenSource.SAVED)
            tokenResolved = true
        }
        signedOut = false
        revalidate(true, true)
    }

    /** The cached copy when it holds the listed blob; otherwise the blob is downloaded first. */
    fun download(library: LibraryConfig, template: Template): Path =
        blobs.ensure(library.source(), template) { withClient { it.blob(library.owner, library.repo, template.sha) } }.file

    /**
     * Opens the cached copy when it holds the listed blob; otherwise downloads that blob first. When the
     * library's list is older than the check interval, rechecks it alongside, and if the template has
     * changed, downloads the new version over the file the preview has open.
     */
    fun open(library: LibraryConfig, template: Template) {
        val checkedAt = listings[library.id]?.index?.checkedAt ?: 0
        val recheck = if (now() - checkedAt >= MIN_CHECK_INTERVAL_MS) background.let { java.util.concurrent.CompletableFuture.runAsync({ revalidate(false, false, listOf(library)) }, it) } else null
        try {
            host.openPreview(download(library, template))
        } catch (_: SignInNeeded) {
            host.offerSignIn("Sign in to GitHub to download ${baseName(template.path)}.")
            return
        } catch (error: Exception) {
            host.log("Couldn't open ${library.owner}/${library.repo}/${template.path}: ${errorMessage(error)}")
            host.notifyError(error)
            return
        }
        recheck?.thenRun { updateOpened(library, template) }
    }

    private fun updateOpened(library: LibraryConfig, opened: Template) {
        if (!isConfigured(library)) return
        val latest = listings[library.id]?.index?.templates?.firstOrNull { it.path == opened.path } ?: return
        if (latest.sha == opened.sha) return
        try {
            host.fileUpdated(download(library, latest))
        } catch (error: Exception) {
            host.log("Couldn't update ${library.owner}/${library.repo}/${latest.path}: ${errorMessage(error)}")
        }
    }

    /** The templates of every listed library, for the search dialog. */
    fun searchItems(): List<SearchItem> =
        searchItems(libraries.mapNotNull { library -> listings[library.id]?.let { LibraryListing(library, it.index.templates) } })

    private fun tooltip(library: LibraryConfig, template: Template, index: LibraryIndex?): String {
        val ref = library.ref ?: "default branch"
        val commit = index?.let { " (${it.commit.take(7)})" } ?: ""
        return "${library.owner}/${library.repo}/${template.path}\n$ref$commit · ${formatSize(template.size)}"
    }
}
