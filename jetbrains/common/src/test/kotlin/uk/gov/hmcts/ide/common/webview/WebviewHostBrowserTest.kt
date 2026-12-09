package uk.gov.hmcts.ide.common.webview

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import java.awt.GraphicsEnvironment
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JFrame

/**
 * Drives a real JCEF browser, so it only runs with a display: `xvfb-run ./gradlew :common:test -PjcefDisplay`.
 * Without one it passes without doing anything.
 */
class WebviewHostBrowserTest : BasePlatformTestCase() {
    private val enabled get() = !GraphicsEnvironment.isHeadless() && WebviewHost.isSupported()

    override fun setUp() {
        if (!GraphicsEnvironment.isHeadless()) super.setUp()
    }

    override fun tearDown() {
        if (!GraphicsEnvironment.isHeadless()) super.tearDown()
    }

    fun testPageBootsWithTheShimThemeAndMessages() {
        if (!enabled) return
        val script =
            """
            const api = acquireVsCodeApi();
            api.setState({n: 1});
            window.addEventListener('message', e => api.postMessage({
              echo: e.data,
              origin: e.origin,
              hasForeground: getComputedStyle(document.documentElement).getPropertyValue('--vscode-foreground').startsWith('#'),
              state: api.getState(),
              styled: getComputedStyle(document.body).color
            }));
            api.postMessage({ready: true});
            fetch('data.json').then(r => r.json()).then(j => api.postMessage({fetched: j}));
            """.trimIndent()
        val resources = WebviewResources { path ->
            when (path) {
                "page.js" -> script.toByteArray()
                "style.css" -> "body{color:rgb(1,2,3)}".toByteArray()
                "data.json" -> """{"ok":1}""".toByteArray()
                else -> null
            }
        }
        val host = WebviewHost(testRootDisposable, resources, WebviewPage("Test", "page.js", listOf("style.css")))
        val received = LinkedBlockingQueue<String>()
        host.onMessage { received.add(it) }
        host.post("""{"early":true}""")
        val frame = JFrame("webview").apply {
            contentPane.add(host.component)
            setSize(600, 400)
            isVisible = true
        }
        try {
            host.load()
            val messages = ArrayList<String>()
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline && messages.size < 3) {
                UIUtil.dispatchAllInvocationEvents()
                received.poll(200, TimeUnit.MILLISECONDS)?.let(messages::add)
            }
            assertContainsElements(messages, """{"ready":true}""", """{"fetched":{"ok":1}}""")
            assertContainsElements(
                messages,
                """{"echo":{"early":true},"origin":"vscode-webview://hmcts-ide","hasForeground":true,"state":{"n":1},"styled":"rgb(1, 2, 3)"}""",
            )
        } finally {
            frame.dispose()
        }
    }
}
