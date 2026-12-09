package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.assertThrows
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.notify.tools.KeyStore
import uk.gov.hmcts.notify.tools.KeyVaultError
import uk.gov.hmcts.notify.tools.NotifyClient
import uk.gov.hmcts.notify.tools.NotifyProduct
import uk.gov.hmcts.notify.tools.mergeProducts
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private class Env(val root: Path, val notify: FakeNotify, keys: () -> String = { KEY }) {
    val pool: ExecutorService =
        Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    val reads = CopyOnWriteArrayList<String>()
    var products: List<NotifyProduct> = mergeProducts(null)
    var apiOverride: String? = "https://notify.test"
    val service =
        NotifyService(
            KeyStore { vault, secret ->
                reads.add("$vault/$secret")
                keys()
            },
            { products },
            { apiOverride },
        ) { key -> NotifyClient(key, "https://notify.test", notify) }
    val panelsCreated = CopyOnWriteArrayList<FakePanel>()
    val panels =
        NotifyPanels(service, { root }, pool) { _, _, title, onMessage -> FakePanel(title, onMessage).also(panelsCreated::add) }
    val selection = object : SelectionStore {
        override var selected: String? = null
    }
    val sidebarView = FakePanel("picker") {}
    val sidebar =
        NotifySidebar(
            service,
            panels,
            selection,
            object : PickerEnvironment {
                override fun post(json: String) = sidebarView.post(json)

                override fun showError(message: String) {
                    sidebarView.showError(message)
                }

                override fun log(line: String) = sidebarView.log(line)
            },
            pool,
            { apiOverride },
        )
    val folder: Path = root.resolve(".hmcts-template-preview/notify/sptribs/$TEMPLATE_ID")

    fun close() {
        panels.dispose()
        pool.shutdownNow()
    }
}

private fun product(env: Env) = env.service.product("sptribs")!!

class NotifyEditorPanelTest {
    @TempDir lateinit var root: Path
    private val envs = ArrayList<Env>()

    @AfterEach
    fun close() = envs.forEach(Env::close)

    private fun setUp(delay: Long = 0, keys: () -> String = { KEY }): Env = Env(root, FakeNotify(delay), keys).also(envs::add)

    private fun opened(env: Env): FakePanel {
        env.sidebar.openTemplate("sptribs", TEMPLATE_ID)
        val panel = env.panelsCreated.last()
        panel.send("""{"type":"ready"}""")
        until("init") { panel.posted("init").size + panel.posted("loadError").size > 0 }
        return panel
    }

    @Test
    fun `opens a template from the side view and previews it through Notify`() {
        val env = setUp()
        val panel = opened(env)
        assertEquals("Notify: Hearing notice", panel.title)
        val init = panel.posted("init").first()
        val template = init.getValue("template").jsonObject
        assertEquals(
            obj("""{"id":"$TEMPLATE_ID","name":"Hearing notice","type":"email","version":3,"subject":"$TEMPLATE_SUBJECT","body":"Dear ((name)),\n\n((remote??Join by video.))"}"""),
            template,
        )
        assertEquals(obj("{}"), init.getValue("data"))
        assertEquals(
            Path.of(".hmcts-template-preview", "notify", "sptribs", TEMPLATE_ID, "default.json").toString(),
            init.getValue("dataPath").jsonPrimitive.content,
        )
        assertEquals(JsonPrimitive(false), init.getValue("staleDraft"))
        assertEquals(listOf("sptribs-aat/uk-gov-notify-api-key"), env.reads)

        panel.send("""{"type":"preview","id":1,"data":{"name":"Ann","remote":true}}""")
        until("the preview") { panel.posted("preview").isNotEmpty() }
        val preview = panel.posted("preview").first()
        assertEquals(JsonPrimitive(1), preview.getValue("request"))
        assertEquals(
            obj("""{"subject":"Hearing for ((case number))","body":"Dear Ann","html":"<p>Dear Ann</p>"}"""),
            preview.getValue("preview"),
        )
        assertEquals(JsonArray(listOf(JsonPrimitive("case number"))), preview.getValue("missing"))
        val call = env.notify.calls.first { it.method == "POST" }
        assertEquals(obj("""{"personalisation":{"case number":"((case number))","name":"Ann","remote":"yes"}}"""), call.body)
        assertEquals(SERVICE, issuerOf(call.token))
    }

    @Test
    fun `reuses the panel for a template that is already open`() {
        val env = setUp()
        opened(env)
        env.sidebar.openTemplate("sptribs", TEMPLATE_ID)
        assertEquals(1, env.panelsCreated.size)
        assertEquals(1, env.panelsCreated[0].revealed)
    }

    @Test
    fun `drops a preview overtaken by a newer request`() {
        val env = setUp(delay = 150)
        val panel = opened(env)
        panel.send("""{"type":"preview","id":1,"data":{"name":"Old"}}""")
        until("the first preview to start") { panel.posted("previewing").isNotEmpty() }
        panel.send("""{"type":"preview","id":2,"data":{"name":"New"}}""")
        until("a preview") { panel.posted("preview").isNotEmpty() }
        Thread.sleep(400)
        assertEquals(listOf(JsonPrimitive(2)), panel.posted("preview").map { it.getValue("request") })
    }

    @Test
    fun `delivers nothing for a preview that is cancelled`() {
        val env = setUp(delay = 300)
        val panel = opened(env)
        panel.send("""{"type":"preview","id":1,"data":{"name":"Ann"}}""")
        until("the preview to start") { panel.posted("previewing").isNotEmpty() }
        panel.send("""{"type":"cancelPreview"}""")
        Thread.sleep(500)
        assertTrue(panel.posted("preview").isEmpty())
        assertTrue(panel.posted("previewError").isEmpty())
    }

    @Test
    fun `saves the data and the draft, and removes the draft on revert`() {
        val env = setUp()
        val panel = opened(env)
        panel.send("""{"type":"dataChanged","data":{"name":"Ann"}}""")
        until("the data file") { Files.exists(env.folder.resolve("default.json")) }
        assertEquals(obj("""{"name":"Ann"}"""), obj(Files.readString(env.folder.resolve("default.json"))))
        assertEquals("*\n", Files.readString(root.resolve(".hmcts-template-preview/.gitignore")))

        panel.send("""{"type":"saveDraft","subject":"$TEMPLATE_SUBJECT","body":"Dear ((name)),\n\n((remote??Join by video.))\n\n((new_field))"}""")
        until("the draft") { Files.exists(env.folder.resolve("draft.json")) }
        assertEquals(
            obj("""{"subject":"$TEMPLATE_SUBJECT","body":"Dear ((name)),\n\n((remote??Join by video.))\n\n((new_field))","baseVersion":3}"""),
            obj(Files.readString(env.folder.resolve("draft.json"))),
        )

        panel.send("""{"type":"discardDraft"}""")
        until("the draft to go") { !Files.exists(env.folder.resolve("draft.json")) }
    }

    @Test
    fun `warns when Notify has a newer version than the draft was started from`() {
        val env = setUp()
        Files.createDirectories(env.folder)
        Files.writeString(env.folder.resolve("draft.json"), """{"subject":"s","body":"b ((x))","baseVersion":1}""")
        val panel = opened(env)
        val init = panel.posted("init").first()
        assertEquals(obj("""{"subject":"s","body":"b ((x))","baseVersion":1}"""), init.getValue("draft"))
        assertEquals(JsonPrimitive(true), init.getValue("staleDraft"))

        panel.send("""{"type":"saveDraft","subject":"s","body":"b ((x)) ((y))"}""")
        until("the draft to save") { Files.readString(env.folder.resolve("draft.json")).contains("((y))") }
        assertEquals(JsonPrimitive(1), obj(Files.readString(env.folder.resolve("draft.json"))).getValue("baseVersion"))
    }

    @Test
    fun `copies, diffs and opens the template in Notify`() {
        val env = setUp()
        val panel = opened(env)
        panel.send("""{"type":"copy","what":"body","text":"the body"}""")
        until("the clipboard") { panel.clipboard == "the body" }
        until("the confirmation") { panel.posted("info").any { it.getValue("message").jsonPrimitive.content.startsWith("Copied the body") } }

        panel.send("""{"type":"showDiff","subject":"New subject","body":"New body"}""")
        until("the diff") { panel.diffs.isNotEmpty() }
        val (title, left, right) = panel.diffs.first()
        assertEquals("Hearing notice: Notify v3 ↔ draft", title)
        assertEquals("Subject: $TEMPLATE_SUBJECT\n\nDear ((name)),\n\n((remote??Join by video.))\n", left.text)
        assertEquals("Subject: New subject\n\nNew body\n", right.text)

        panel.send("""{"type":"openInNotify"}""")
        until("the browser") { panel.opened.isNotEmpty() }
        assertEquals("https://www.notifications.service.gov.uk/services/$SERVICE/templates/$TEMPLATE_ID", panel.opened[0])
    }

    @Test
    fun `previews with the key read again after the keys are forgotten`() {
        val env = setUp()
        val panel = opened(env)
        env.service.forgetKeys()
        panel.send("""{"type":"preview","id":1,"data":{"name":"Ann"}}""")
        until("the preview") { panel.posted("preview").isNotEmpty() }
        assertEquals(listOf("sptribs-aat/uk-gov-notify-api-key", "sptribs-aat/uk-gov-notify-api-key"), env.reads)
    }

    @Test
    fun `signs with a rotated key once the old one is forgotten`() {
        val rotated = "26785a09-ab16-4eb0-8407-a37497a57599"
        var key = KEY
        val env = setUp(keys = { key })
        val panel = opened(env)
        key = "rotated-$rotated-${KEY.takeLast(36)}"
        env.service.forgetKeys()
        panel.send("""{"type":"preview","id":1,"data":{}}""")
        until("the preview") { panel.posted("preview").isNotEmpty() }
        assertEquals(rotated, issuerOf(env.notify.calls.first { it.method == "POST" }.token))
    }

    @Test
    fun `loads again when a template that failed to load is reopened or retried`() {
        val fail = AtomicBoolean(true)
        val env = setUp(keys = { if (fail.get()) throw KeyVaultError("az is signed out") else KEY })
        val product = product(env)
        env.panels.open(product, TemplateRef(TEMPLATE_ID, "x"))
        val panel = env.panelsCreated.single()
        panel.send("""{"type":"ready"}""")
        until("the error") { panel.posted("loadError").isNotEmpty() }

        env.panels.open(product, TemplateRef(TEMPLATE_ID, "x"))
        until("the second error") { panel.posted("loadError").size > 1 }
        assertEquals(1, env.panelsCreated.size)
        assertEquals(1, panel.revealed)

        fail.set(false)
        panel.send("""{"type":"retry"}""")
        until("init after the retry") { panel.posted("init").isNotEmpty() }
        assertEquals("Notify: Hearing notice", panel.title)

        env.panels.open(product, TemplateRef(TEMPLATE_ID, "x"))
        Thread.sleep(150)
        assertEquals(1, panel.posted("init").size)
    }

    @Test
    fun `tells the webview it is loading again on a retry after a failure`() {
        val fail = AtomicBoolean(true)
        val env = setUp(keys = { if (fail.get()) throw KeyVaultError("down") else KEY })
        env.panels.open(product(env), TemplateRef(TEMPLATE_ID, "x"))
        val panel = env.panelsCreated.single()
        panel.send("""{"type":"ready"}""")
        until("the error") { panel.posted("loadError").isNotEmpty() }
        fail.set(false)
        panel.send("""{"type":"retry"}""")
        until("init") { panel.posted("init").isNotEmpty() }
        assertEquals(listOf("loadError", "loading", "init"), panel.posted.map { it.getValue("type").jsonPrimitive.content })
    }

    @Test
    fun `keeps a revert sent while a draft save is in flight`() {
        val env = setUp()
        val panel = opened(env)
        for (i in 0 until 20) {
            panel.send("""{"type":"saveDraft","subject":"$TEMPLATE_SUBJECT","body":"changed $i"}""")
            panel.send("""{"type":"discardDraft"}""")
            until("the revert") { panel.posted("info").size > i }
            Thread.sleep(5)
            assertFalse(Files.exists(env.folder.resolve("draft.json")))
        }
    }

    @Test
    fun `opens a template without waiting for its product's template list`() {
        val env = setUp()
        env.notify.listFails = true
        env.sidebar.openTemplate("sptribs", TEMPLATE_ID)
        val panel = env.panelsCreated.single()
        assertEquals("Notify: $TEMPLATE_ID", panel.title)
        panel.send("""{"type":"ready"}""")
        until("init") { panel.posted("init").isNotEmpty() }
        assertEquals("Notify: Hearing notice", panel.title)
    }

    @Test
    fun `titles a new panel with the template name when the list is already loaded`() {
        val env = setUp()
        env.service.templates(product(env))
        env.sidebar.openTemplate("sptribs", TEMPLATE_ID)
        assertEquals("Notify: Hearing notice", env.panelsCreated.last().title)
    }

    @Test
    fun `shows why the key could not be read`() {
        val env = setUp(keys = { throw KeyVaultError("Forbidden: you have no read access to secrets in the Key Vault amp-aat.") })
        env.panels.open(product(env), TemplateRef(TEMPLATE_ID, "x"))
        val panel = env.panelsCreated.single()
        panel.send("""{"type":"ready"}""")
        until("the error") { panel.posted("loadError").isNotEmpty() }
        assertEquals(
            JsonPrimitive("Forbidden: you have no read access to secrets in the Key Vault amp-aat."),
            panel.posted("loadError")[0].getValue("message"),
        )
    }

    @Test
    fun `merges a data file the person chooses, and says when it isn't one`() {
        val env = setUp()
        val panel = opened(env)
        val good = root.resolve("good.json").also { Files.writeString(it, """{"name":"Bea"}""") }
        panel.chosen = good
        panel.send("""{"type":"loadData"}""")
        until("the data") { panel.posted("data").isNotEmpty() }
        assertEquals(obj("""{"name":"Bea"}"""), panel.posted("data")[0].getValue("data"))

        val array = root.resolve("array.json").also { Files.writeString(it, "[1]") }
        panel.chosen = array
        panel.send("""{"type":"loadData"}""")
        until("the complaint") { panel.posted("info").any { it.getValue("message").jsonPrimitive.content.contains("must contain a JSON object") } }

        val broken = root.resolve("broken.json").also { Files.writeString(it, "{") }
        panel.chosen = broken
        panel.send("""{"type":"loadData"}""")
        until("the second complaint") { panel.posted("info").any { it.getValue("message").jsonPrimitive.content == "Couldn't load broken.json: it isn't valid JSON" } }
    }

    @Test
    fun `saves data on request and reports it`() {
        val env = setUp()
        val panel = opened(env)
        panel.send("""{"type":"saveData","data":{"name":"Ann"}}""")
        until("the confirmation") { panel.posted("info").isNotEmpty() }
        val relative = Path.of(".hmcts-template-preview", "notify", "sptribs", TEMPLATE_ID, "default.json").toString()
        assertEquals(JsonPrimitive("Saved $relative"), panel.posted("info")[0].getValue("message"))
        assertEquals(obj("""{"name":"Ann"}"""), obj(Files.readString(env.folder.resolve("default.json"))))
    }

    @Test
    fun `ignores unreadable saved data and says so`() {
        val env = setUp()
        Files.createDirectories(env.folder)
        Files.writeString(env.folder.resolve("default.json"), "{ nope")
        val panel = opened(env)
        assertEquals(obj("{}"), panel.posted("init")[0].getValue("data"))
        assertTrue(panel.posted("info").any { it.getValue("message").jsonPrimitive.content.startsWith("Ignored unreadable") })
    }

    @Test
    fun `reports a failed preview with the request it answers`() {
        val env = setUp()
        val panel = opened(env)
        env.notify.previewFails = true
        panel.send("""{"type":"preview","id":7,"data":{"name":"Ann"}}""")
        until("the error") { panel.posted("previewError").isNotEmpty() }
        val error = panel.posted("previewError")[0]
        assertEquals(JsonPrimitive(7), error.getValue("request"))
        assertEquals(JsonPrimitive("GOV.UK Notify returned 400: BadRequestError: Missing personalisation: name"), error.getValue("message"))
        assertTrue(panel.log.any { it.contains("failed: GOV.UK Notify returned 400") })
    }
}

class NotifySideViewTest {
    @TempDir lateinit var root: Path
    private val envs = ArrayList<Env>()

    @AfterEach
    fun close() = envs.forEach(Env::close)

    private fun setUp(): Env = Env(root, FakeNotify()).also(envs::add)

    @Test
    fun `lists the products, then the chosen product's templates`() {
        val env = setUp()
        val view = env.sidebarView
        env.sidebar.receive("""{"type":"ready"}""")
        until("init") { view.posted("init").isNotEmpty() }
        val init = view.posted("init")[0]
        assertTrue(init.getValue("products").jsonArray.any { it.jsonObject.getValue("id").jsonPrimitive.content == "sptribs" })
        assertNull(init["selected"])

        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("templates") { view.posted("templates").isNotEmpty() }
        assertEquals(
            obj("""{"type":"loading","product":"sptribs","message":"Reading the API key from sptribs-aat…"}"""),
            view.posted("loading")[0],
        )
        val templates = view.posted("templates")[0]
        assertEquals(JsonPrimitive("sptribs"), templates.getValue("product"))
        assertEquals(obj("""{"id":"$TEMPLATE_ID","name":"Hearing notice","type":"email"}"""), templates.getValue("templates").jsonArray[0])
        assertEquals("sptribs", env.selection.selected)

        env.sidebar.receive("""{"type":"refresh"}""")
        until("the refresh") { view.posted("templates").size > 1 }
        assertEquals(2, env.notify.calls.count { it.path == "/v2/templates" })
        assertEquals(1, env.reads.size)

        env.service.forgetKeys()
        env.sidebar.keysForgotten()
        until("the status") { view.posted("status").isNotEmpty() }
        env.sidebar.receive("""{"type":"refresh"}""")
        until("the reload") { view.posted("templates").size > 2 }
        assertEquals(2, env.reads.size)
    }

    @Test
    fun `remembers the chosen product and loads it when the view opens again`() {
        val env = setUp()
        env.selection.selected = "sptribs"
        env.sidebar.receive("""{"type":"ready"}""")
        until("templates") { env.sidebarView.posted("templates").isNotEmpty() }
        assertEquals(JsonPrimitive("sptribs"), env.sidebarView.posted("init")[0].getValue("selected"))
    }

    @Test
    fun `shows the Notify API the plugin was pointed at`() {
        val env = setUp()
        env.sidebar.receive("""{"type":"ready"}""")
        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("templates") { env.sidebarView.posted("templates").isNotEmpty() }
        assertTrue(
            env.sidebarView.posted("templates")[0].getValue("status").jsonPrimitive.content
                .contains("Using the Notify API at https://notify.test, set by HMCTS_NOTIFY_URL."),
        )
    }

    @Test
    fun `lists the products again when the setting changes`() {
        val env = setUp()
        val view = env.sidebarView
        env.sidebar.receive("""{"type":"ready"}""")
        until("the products") { view.posted("init").isNotEmpty() }
        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("templates") { view.posted("templates").isNotEmpty() }

        env.products = mergeProducts(parseProducts("""[{"id":"extra","label":"Extra","vault":"extra-aat","secret":"notify-key"}]"""))
        env.sidebar.productsChanged()
        until("the new list") { view.posted("init").size > 1 }
        val init = view.posted("init")[1]
        assertTrue(init.getValue("products").jsonArray.any { it.jsonObject.getValue("id").jsonPrimitive.content == "extra" })
        assertEquals(JsonPrimitive("sptribs"), init.getValue("selected"))
        assertEquals(1, view.posted("templates").size)

        env.products = mergeProducts(parseProducts("""[{"id":"sptribs","label":"SPTribs","vault":"other-aat","secret":"notify-key"}]"""))
        env.sidebar.productsChanged()
        until("the templates with the new key") { view.posted("templates").size > 1 }
        assertEquals(listOf("sptribs-aat/uk-gov-notify-api-key", "other-aat/notify-key"), env.reads)
    }

    @Test
    fun `forgets a selection the setting no longer lists`() {
        val env = setUp()
        env.selection.selected = "sptribs"
        env.sidebar.receive("""{"type":"ready"}""")
        until("templates") { env.sidebarView.posted("templates").isNotEmpty() }
        env.products = mergeProducts(null).filter { it.id != "sptribs" }
        env.sidebar.productsChanged()
        until("the new list") { env.sidebarView.posted("init").size > 1 }
        assertNull(env.sidebarView.posted("init")[1]["selected"])
    }

    @Test
    fun `shows the error when a product's templates can't be loaded`() {
        val env = setUp()
        env.notify.listFails = true
        env.sidebar.receive("""{"type":"ready"}""")
        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("the error") { env.sidebarView.posted("error").isNotEmpty() }
        assertEquals(JsonPrimitive("GOV.UK Notify returned 500: down"), env.sidebarView.posted("error")[0].getValue("message"))
        env.notify.listFails = false
        env.sidebar.receive("""{"type":"refresh"}""")
        until("the templates") { env.sidebarView.posted("templates").isNotEmpty() }
    }

    @Test
    fun `opens no panel for a template whose id can't be a folder name`() {
        val env = setUp()
        assertThrows<IllegalArgumentException> { env.panels.open(product(env), TemplateRef("../x", "x")) }
        assertTrue(env.panelsCreated.isEmpty())
        env.sidebar.receive("""{"type":"ready"}""")
        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("templates") { env.sidebarView.posted("templates").isNotEmpty() }
        env.sidebar.receive("""{"type":"openTemplate","template":"../x"}""")
        until("the error") { env.sidebarView.errors.isNotEmpty() }
        assertTrue(env.panelsCreated.isEmpty())
    }

    @Test
    fun `shows the error and loads again when setting up the editor throws`() {
        val env = setUp()
        env.panels.open(product(env), TemplateRef(TEMPLATE_ID, "x"))
        val panel = env.panelsCreated.single()
        panel.failSetTitle = true
        panel.send("""{"type":"ready"}""")
        until("the error") { panel.posted("loadError").isNotEmpty() }
        panel.failSetTitle = false
        env.panels.open(product(env), TemplateRef(TEMPLATE_ID, "x"))
        until("init after reopening") { panel.posted("init").isNotEmpty() }
    }

    @Test
    fun `refuses to open a template of a product that isn't listed`() {
        val env = setUp()
        val error = assertThrows<IllegalStateException> { env.sidebar.openTemplate("nope", TEMPLATE_ID) }
        assertEquals("No Notify product \"nope\": check the products setting.", error.message)
    }

    @Test
    fun `opens the selected product's template when the view asks`() {
        val env = setUp()
        env.sidebar.receive("""{"type":"ready"}""")
        env.sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        until("templates") { env.sidebarView.posted("templates").isNotEmpty() }
        env.sidebar.receive("""{"type":"openTemplate","template":"$TEMPLATE_ID"}""")
        until("the panel") { env.panelsCreated.isNotEmpty() }
        assertEquals("Notify: Hearing notice", env.panelsCreated[0].title)
    }
}

private fun parseProducts(text: String) = JsonTree.parse(text)
