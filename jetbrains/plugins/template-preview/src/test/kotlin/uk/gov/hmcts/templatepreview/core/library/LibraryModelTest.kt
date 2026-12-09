package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private const val REPOS_ACME_LETTERS_COMMITS_HEAD = "/repos/acme/letters/commits/HEAD"
private const val BEARER_REVOKED = "Bearer revoked"
private const val AUTHORIZATION = "authorization"
private const val DOCX_BYTES = "docx bytes"
private const val FORMS_A_DOCX = "forms/A.docx"
private const val LETTERS = "letters"
private const val ORDERS = "orders"

private val DOCX = DOCX_BYTES.toByteArray()
private val SHA = gitBlobSha(DOCX)
private val V2 = "docx bytes, version two".toByteArray()
private val SHA2 = gitBlobSha(V2)

private fun repoRoutes(name: String, files: List<String> = listOf(blobEntry(FORMS_A_DOCX, SHA, DOCX.size), blobEntry("forms/sub/B.docx")), held: Gate? = null): Map<String, Route> =
    mapOf(
        "/repos/acme/$name/commits/HEAD" to {
            assertTrue(held?.await() != false)
            response(200, "c1", mapOf("etag" to "\"c1\""))
        },
        "/repos/acme/$name/git/trees/c1?recursive=1" to { tree("t1", false, *files.toTypedArray()) },
        "/repos/acme/$name/git/blobs/$SHA" to { bytesResponse(DOCX) },
    )

private class RecordingHost : LibraryHost {
    val logs = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<String>()
    val signIns = CopyOnWriteArrayList<String>()
    val opened = CopyOnWriteArrayList<Path>()
    val updated = CopyOnWriteArrayList<Path>()

    @Volatile var state: ViewState? = null

    @Volatile var message: String? = null

    override fun log(line: String) {
        logs.add(line)
    }

    override fun stateChanged(state: ViewState, message: String?) {
        this.state = state
        this.message = message
    }

    override fun listingsChanged() = Unit

    override fun notifyError(error: Throwable) {
        errors.add("HMCTS Template Preview: ${error.message}")
    }

    override fun offerSignIn(text: String) {
        signIns.add(text)
    }

    override fun openPreview(file: Path) {
        opened.add(file)
    }

    override fun fileUpdated(file: Path) {
        updated.add(file)
    }
}

class LibraryModelTest {
    @TempDir lateinit var storage: Path

    private val pool = Executors.newCachedThreadPool()
    private val host = RecordingHost()

    @Volatile private var async = false

    @Volatile private var settings: JsonElement = Json.parseToJsonElement("""[{"repo":"acme/letters","path":"forms"}]""")

    @Volatile private var now = System.currentTimeMillis()

    @Volatile private var providers = listOf(TokenProvider(TokenSource.SAVED) { "tok" })
    private val executor = Executor { if (async) pool.execute(it) else it.run() }

    @AfterEach
    fun stop() {
        pool.shutdownNow()
    }

    private fun setSettings(json: String) {
        settings = Json.parseToJsonElement(json)
    }

    private fun view(http: FakeHttp = FakeHttp(repoRoutes(LETTERS) + repoRoutes(ORDERS))): Pair<LibraryModel, FakeHttp> =
        LibraryModel(storage, host, { settings }, { providers }, http, executor, executor, { now }) to http

    /** Checks now, then lists. */
    private fun settle(model: LibraryModel) {
        model.revalidate(true)
        model.children(null)
    }

    private fun labels(model: LibraryModel, nodes: List<LibraryNode>) = nodes.map { model.describe(it).label }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $what; log ${host.logs}; errors ${host.errors}")
            Thread.sleep(10)
        }
    }

    @Test
    fun `asks for the configuration when the libraries are set to none`() {
        setSettings("[]")
        val (model, http) = view()
        assertEquals(emptyList<LibraryNode>(), model.children(null))
        assertEquals(ViewState.NO_LIBRARIES, host.state)
        assertEquals(0, http.calls.size)
    }

    @Test
    fun `lists the Templates folder of hmcts rdo-docmosis when the setting is unset`() {
        settings = Json.parseToJsonElement(DEFAULT_LIBRARIES_JSON)
        val http =
            FakeHttp(
                mapOf(
                    "/repos/hmcts/rdo-docmosis/commits/HEAD" to { response(200, "c1", mapOf("etag" to "\"c1\"")) },
                    "/repos/hmcts/rdo-docmosis/git/trees/c1?recursive=1" to {
                        tree("t1", false, blobEntry("Templates/CV-SPC-CLM-ENG-00001.docx"), blobEntry("Other/X.docx"))
                    },
                ),
            )
        val (model, _) = view(http)
        settle(model)
        assertEquals(ViewState.READY, host.state)
        assertEquals(listOf("CV-SPC-CLM-ENG-00001.docx"), labels(model, model.children(null)))
        assertTrue(http.count("/repos/hmcts/rdo-docmosis/") > 0)
    }

    @Test
    fun `doesn't touch the network until the view asks for its children`() {
        val (_, http) = view()
        assertEquals(0, http.calls.size)
    }

    @Test
    fun `lists a single library without a library level`() {
        val (model, _) = view()
        settle(model)
        val root = model.children(null)
        assertEquals(listOf("sub", "A.docx"), labels(model, root))
        assertEquals(ViewState.READY, host.state)
        val item = model.describe(root[1])
        assertEquals("${DOCX.size} B", item.description)
        assertTrue(item.tooltip!!.contains("acme/letters/forms/A.docx"))
    }

    @Test
    fun `groups by library when several are configured`() {
        setSettings("""[{"repo":"acme/letters","label":"Letters"},{"repo":"acme/orders","label":"Orders"}]""")
        val (model, _) = view()
        settle(model)
        val root = model.children(null)
        assertEquals(listOf("Letters", "Orders"), labels(model, root))
        assertEquals(listOf("forms"), labels(model, model.children(root[0])))
    }

    @Test
    fun `shows the sign-in state when there is no token`() {
        providers = emptyList()
        val (model, http) = view()
        model.children(null)
        settle(model)
        assertEquals(ViewState.SIGNED_OUT, host.state)
        assertEquals(0, http.calls.size)
    }

    @Test
    fun `lists the templates once the user signs in`() {
        providers = emptyList()
        val (model, http) = view()
        settle(model)
        assertEquals(ViewState.SIGNED_OUT, host.state)
        model.useToken("signed-in")
        assertEquals(ViewState.READY, host.state)
        assertEquals("Bearer signed-in", http.calls[0].headers[AUTHORIZATION])
    }

    @Test
    fun `downloads a template on first open and opens the cached copy after that`() {
        val (model, http) = view()
        settle(model)
        val template = model.children(null)[1] as LibraryNode.TemplateFile
        model.open(template.library, template.template)
        val file = storage.resolve("libraries/acme/letters/default/forms/A.docx")
        assertEquals(DOCX_BYTES, Files.readString(file))
        assertEquals(listOf(file), host.opened.toList())

        val before = http.calls.size
        model.open(template.library, template.template)
        assertEquals(before, http.calls.size)
        assertEquals(2, host.opened.size)
    }

    @Test
    fun `reports a missing repo`() {
        val (model, _) = view(FakeHttp())
        settle(model)
        assertEquals(ViewState.ERROR, host.state)
        assertTrue(Regex("acme/letters doesn't exist").containsMatchIn(host.errors.joinToString("\n")))
    }

    @Test
    fun `lists a library added while a check is running`() {
        async = true
        val held = Gate()
        val (model, http) = view(FakeHttp(repoRoutes(LETTERS, held = held) + repoRoutes(ORDERS)))
        model.children(null)
        awaitTrue("the first check to start") { http.count("/acme/letters/commits/") == 1 }
        setSettings("""[{"repo":"acme/letters","label":"Letters"},{"repo":"acme/orders","label":"Orders"}]""")
        pool.execute { model.reconfigure() }
        awaitTrue("orders to be listed") { http.count("/acme/orders/git/trees/") == 1 }
        held.open()
        awaitTrue("both libraries") { labels(model, model.children(null)) == listOf("Letters", "Orders") }
        val orders = model.children(null)[1]
        assertEquals(listOf("forms"), labels(model, model.children(orders)))
    }

    @Test
    fun `doesn't bring back a library removed while its check was running`() {
        setSettings("""[{"repo":"acme/letters"},{"repo":"acme/orders"}]""")
        val held = Gate()
        val (model, http) = view(FakeHttp(repoRoutes(LETTERS, emptyList()) + repoRoutes(ORDERS, held = held)))
        val refresh = Thread { model.revalidate(true) }.also { it.start() }
        awaitTrue("orders' check to start") { http.count("/acme/orders/commits/") == 1 }
        setSettings("""[{"repo":"acme/letters"}]""")
        model.reconfigure()
        held.open()
        refresh.join(10_000)
        assertEquals(ViewState.EMPTY, host.state)
        assertEquals(emptyList<LibraryNode>(), model.children(null))
    }

    @Test
    fun `falls back to the GitHub CLI's token when GitHub rejects the saved one`() {
        providers = listOf(TokenProvider(TokenSource.SAVED) { "revoked" }, TokenProvider(TokenSource.GH) { "cli" })
        val routes = repoRoutes(LETTERS).toMutableMap<String, Route>()
        routes[REPOS_ACME_LETTERS_COMMITS_HEAD] = { call ->
            if (call.headers[AUTHORIZATION] == BEARER_REVOKED) unauthorized() else response(200, "c1", mapOf("etag" to "\"c1\""))
        }
        val (model, http) = view(FakeHttp(routes))
        settle(model)
        assertEquals(ViewState.READY, host.state)
        assertEquals(emptyList<String>(), host.errors.toList())
        model.revalidate(true)
        assertEquals(1, http.calls.count { it.headers[AUTHORIZATION] == BEARER_REVOKED })
        assertEquals("Bearer cli", http.calls.last().headers[AUTHORIZATION])
    }

    @Test
    fun `asks the user to sign in once both tokens are rejected, without retrying them`() {
        providers = listOf(TokenProvider(TokenSource.SAVED) { "revoked" }, TokenProvider(TokenSource.GH) { "also-revoked" })
        val (model, http) = view(FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { unauthorized() })))
        settle(model)
        assertEquals(ViewState.SIGNED_OUT, host.state)
        assertEquals(listOf(BEARER_REVOKED, "Bearer also-revoked"), http.calls.map { it.headers[AUTHORIZATION] })
        model.revalidate(true)
        assertEquals(2, http.calls.size)
        assertTrue(Regex("Sign in to GitHub").containsMatchIn(host.signIns.joinToString("\n")))
    }

    @Test
    fun `logs a repeated library entry`() {
        setSettings("""[{"repo":"acme/letters"},{"repo":"ACME/letters"}]""")
        view()
        assertTrue(Regex("entry 2 repeats entry 1").containsMatchIn(host.logs.joinToString("\n")))
    }

    @Test
    fun `opens a cached template without a GitHub token`() {
        val (model, _) = view()
        settle(model)
        val template = model.children(null)[1] as LibraryNode.TemplateFile
        model.open(template.library, template.template)
        providers = emptyList()
        model.open(template.library, template.template)
        assertEquals(2, host.opened.size)
        assertEquals(emptyList<String>(), host.signIns.toList())
    }

    private class Moving {
        @Volatile var sha = "c1"

        @Volatile var held: Gate? = null
        val http =
            FakeHttp(
                mapOf(
                    REPOS_ACME_LETTERS_COMMITS_HEAD to { call ->
                        assertTrue(held?.await() != false)
                        if (call.headers["if-none-match"] == "\"$sha\"") response(304) else response(200, sha, mapOf("etag" to "\"$sha\""))
                    },
                    "/repos/acme/letters/git/trees/c1?recursive=1" to { tree("t1", false, blobEntry(FORMS_A_DOCX, SHA, DOCX.size)) },
                    "/repos/acme/letters/git/trees/c2?recursive=1" to { tree("t2", false, blobEntry(FORMS_A_DOCX, SHA2, V2.size)) },
                    "/repos/acme/letters/git/blobs/$SHA" to { bytesResponse(DOCX) },
                    "/repos/acme/letters/git/blobs/$SHA2" to { bytesResponse(V2) },
                ),
            )
    }

    private class Opened(val moving: Moving, val model: LibraryModel, val template: LibraryNode.TemplateFile, val file: Path)

    private fun openedOnce(): Opened {
        val moving = Moving()
        val (model, _) = view(moving.http)
        settle(model)
        val template = model.children(null)[0] as LibraryNode.TemplateFile
        model.open(template.library, template.template)
        now += MIN_CHECK_INTERVAL_MS + 1000
        async = true
        return Opened(moving, model, template, storage.resolve("libraries/acme/letters/default/forms/A.docx"))
    }

    @Test
    fun `when the list is older than the check interval, opens the cached copy at once, then downloads a newer version over it`() {
        val opened = openedOnce()
        opened.moving.sha = "c2"
        val held = Gate().also { opened.moving.held = it }
        opened.model.open(opened.template.library, opened.template.template)
        assertEquals(2, host.opened.size)
        assertEquals(DOCX_BYTES, Files.readString(opened.file))
        held.open()
        awaitTrue("the newer version") { Files.readString(opened.file) == "docx bytes, version two" }
        awaitTrue("the update notice") { host.updated.toList() == listOf(opened.file) }
        assertEquals(1, opened.moving.http.count("/git/blobs/$SHA2"))
    }

    @Test
    fun `when the list is older than the check interval, makes one conditional request when nothing changed`() {
        val opened = openedOnce()
        val before = opened.moving.http.calls.size
        opened.model.open(opened.template.library, opened.template.template)
        awaitTrue("the recheck") { opened.moving.http.calls.size == before + 1 }
        Thread.sleep(100)
        assertEquals(
            listOf(REPOS_ACME_LETTERS_COMMITS_HEAD to "\"c1\""),
            opened.moving.http.calls.drop(before).map { it.pathAndQuery to it.headers["if-none-match"] },
        )
    }

    @Test
    fun `listing the roots doesn't wait for a token lookup that is stuck`() {
        async = true
        val entered = Gate()
        val stuck = Gate()
        providers = listOf(TokenProvider(TokenSource.SAVED) { entered.open(); assertTrue(stuck.await()); "tok" })
        val (model, _) = view()
        pool.execute { model.revalidate(true) }
        assertTrue(entered.await())
        val listed = java.util.concurrent.CompletableFuture.supplyAsync({ model.children(null) }, pool)
        assertEquals(emptyList<LibraryNode>(), listed.get(5, java.util.concurrent.TimeUnit.SECONDS))
        stuck.open()
    }
}
