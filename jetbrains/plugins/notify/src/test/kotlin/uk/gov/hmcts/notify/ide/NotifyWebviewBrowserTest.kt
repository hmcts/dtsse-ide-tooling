package uk.gov.hmcts.notify.ide

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.notify.core.DiffSide
import uk.gov.hmcts.notify.core.EditorEnvironment
import uk.gov.hmcts.notify.core.FakeNotify
import uk.gov.hmcts.notify.core.KEY
import uk.gov.hmcts.notify.core.NotifyEditorSession
import uk.gov.hmcts.notify.core.NotifyPanels
import uk.gov.hmcts.notify.core.NotifyService
import uk.gov.hmcts.notify.core.NotifySidebar
import uk.gov.hmcts.notify.core.PickerEnvironment
import uk.gov.hmcts.notify.core.SelectionStore
import uk.gov.hmcts.notify.core.TEMPLATE_BODY
import uk.gov.hmcts.notify.core.TEMPLATE_ID
import uk.gov.hmcts.notify.core.TEMPLATE_SUBJECT
import uk.gov.hmcts.notify.core.obj
import uk.gov.hmcts.notify.tools.KeyStore
import uk.gov.hmcts.notify.tools.NotifyClient
import uk.gov.hmcts.notify.tools.mergeProducts
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JFrame

/**
 * Loads the real Notify webview bundles, built from the VS Code extension, into a JCEF browser and drives them with
 * the real host logic against a stand-in for the Notify API. It needs a display:
 * `xvfb-run ./gradlew :plugins:notify:test -PjcefDisplay`. Without one it passes without doing anything.
 */
class NotifyWebviewBrowserTest : BasePlatformTestCase() {
    private val enabled get() = !GraphicsEnvironment.isHeadless() && WebviewHost.isSupported()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val frames = ArrayList<JFrame>()

    override fun setUp() {
        if (!GraphicsEnvironment.isHeadless()) super.setUp()
    }

    override fun tearDown() {
        try {
            frames.forEach(JFrame::dispose)
            pool.shutdownNow()
        } finally {
            if (!GraphicsEnvironment.isHeadless()) super.tearDown()
        }
    }

    /** A page in a visible frame, and the messages it has sent. */
    private inner class Page(page: com.intellij.openapi.Disposable, webview: uk.gov.hmcts.ide.common.webview.WebviewPage) {
        val host = WebviewHost(page, NotifyWebviews.resources, webview)
        val received = CopyOnWriteArrayList<String>()
        private val inbox = LinkedBlockingQueue<String>()

        init {
            host.onMessage {
                received.add(it)
                inbox.add(it)
            }
            frames.add(
                JFrame("webview").apply {
                    contentPane.add(host.component)
                    setSize(900, 700)
                    isVisible = true
                },
            )
        }

        fun types(): List<String> = received.map { obj(it).getValue("type").jsonPrimitive.content }

        fun awaitType(type: String) {
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline && type !in types()) {
                UIUtil.dispatchAllInvocationEvents()
                inbox.poll(100, TimeUnit.MILLISECONDS)
            }
            assertContainsElements(types(), type)
        }
    }

    private fun service(notify: FakeNotify): NotifyService =
        NotifyService(KeyStore { _, _ -> KEY }, { mergeProducts(null) }, { null }) { NotifyClient(it, "https://notify.test", notify) }

    private fun environment(page: Page, posted: MutableList<String>) =
        object : EditorEnvironment {
            override fun post(json: String) {
                posted.add(json)
                page.host.post(json)
            }

            override fun setTitle(title: String) {
                // Not exercised by this test.
            }

            override fun copyToClipboard(text: String) {
                // Not exercised by this test.
            }

            override fun openExternal(url: String) {
                // Not exercised by this test.
            }

            override fun showDiff(title: String, left: DiffSide, right: DiffSide) {
                // Not exercised by this test.
            }

            override fun chooseDataFile(startIn: Path): Path? = null

            override fun showError(message: String) {
                // Not exercised by this test.
            }

            override fun log(line: String) {
                // Not exercised by this test.
            }
        }

    fun testPickerBundleBootsAndTheSideViewAnswersIt() {
        if (!enabled) return
        val notify = FakeNotify()
        val service = service(notify)
        val page = Page(testRootDisposable, NotifyWebviews.picker())
        val posted = CopyOnWriteArrayList<String>()
        val panels = NotifyPanels(service, { Files.createTempDirectory("notify-test") }, pool) { _, _, _, _ -> throw AssertionError("no panel expected") }
        val sidebar =
            NotifySidebar(
                service,
                panels,
                object : SelectionStore {
                    override var selected: String? = "sptribs"
                },
                object : PickerEnvironment {
                    override fun post(json: String) {
                        posted.add(json)
                        page.host.post(json)
                    }

                    override fun showError(message: String) {
                        // Not exercised by this test.
                    }

                    override fun log(line: String) {
                        // Not exercised by this test.
                    }
                },
                pool,
            )
        page.host.onMessage { sidebar.receive(it) }
        page.host.load()

        page.awaitType("ready")
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && posted.none { obj(it)["type"] == JsonPrimitive("templates") }) {
            UIUtil.dispatchAllInvocationEvents()
            Thread.sleep(50)
        }
        assertEquals(listOf("init", "loading", "templates"), posted.map { obj(it).getValue("type").jsonPrimitive.content })
        assertEquals(listOf("ready"), page.types())
    }

    fun testEditorBundleBootsLoadsTheTemplateAndAsksForNotifyPreview() {
        if (!enabled) return
        val notify = FakeNotify()
        val root = Files.createTempDirectory("notify-test")
        val page = Page(testRootDisposable, NotifyWebviews.editor())
        val posted = CopyOnWriteArrayList<String>()
        val service = service(notify)
        val session = NotifyEditorSession(service, environment(page, posted), service.product("sptribs")!!, TEMPLATE_ID, root, pool)
        page.host.onMessage { session.receive(it) }
        page.host.load()

        page.awaitType("ready")
        page.awaitType("preview")
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && posted.none { obj(it)["type"] == JsonPrimitive("preview") }) {
            UIUtil.dispatchAllInvocationEvents()
            Thread.sleep(50)
        }
        assertEquals(listOf("init", "previewing", "preview"), posted.map { obj(it).getValue("type").jsonPrimitive.content })
        assertEquals(JsonPrimitive(1), obj(page.received.last { obj(it)["type"] == JsonPrimitive("preview") }).getValue("id"))
        assertEquals(JsonArray(listOf(JsonPrimitive("case number"), JsonPrimitive("name"))), obj(posted.last()).getValue("missing"))
        session.dispose()
    }

    fun testEditorBundleOpensASavedDraftInEditMode() {
        if (!enabled) return
        val notify = FakeNotify()
        val root = Files.createTempDirectory("notify-test")
        val folder = root.resolve(".hmcts-template-preview/notify/sptribs/$TEMPLATE_ID")
        Files.createDirectories(folder)
        Files.writeString(folder.resolve("draft.json"), """{"subject":"$TEMPLATE_SUBJECT","body":"${TEMPLATE_BODY.replace("\n", "\\n")} ((added))","baseVersion":2}""")
        val page = Page(testRootDisposable, NotifyWebviews.editor())
        val posted = CopyOnWriteArrayList<String>()
        val service = service(notify)
        val session = NotifyEditorSession(service, environment(page, posted), service.product("sptribs")!!, TEMPLATE_ID, root, pool)
        page.host.onMessage { session.receive(it) }
        page.host.load()

        page.awaitType("ready")
        page.awaitType("cancelPreview")
        assertEquals(JsonPrimitive(true), obj(posted.first()).getValue("staleDraft"))
        assertFalse(page.types().contains("preview"))
        session.dispose()
    }
}
