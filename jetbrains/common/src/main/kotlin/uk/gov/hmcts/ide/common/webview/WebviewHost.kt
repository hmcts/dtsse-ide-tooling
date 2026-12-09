package uk.gov.hmcts.ide.common.webview

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import org.cef.CefApp
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.callback.CefCallback
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JComponent

/**
 * Runs a VS Code webview bundle inside a JCEF browser.
 *
 * The page is served from [resources] under a private `http` origin, so its CSP and relative asset URLs behave
 * as they do in VS Code. An `acquireVsCodeApi()` shim runs ahead of the page script; its `postMessage`
 * reaches [onMessage] handlers and [post] reaches the page as a `message` event.
 *
 * Check [isSupported] first; JCEF is missing from some IDE runtimes. Handlers run on the event dispatch thread.
 * Messages posted before the page has loaded are held and delivered once it has.
 */
class WebviewHost(
    parent: Disposable,
    private val resources: WebviewResources,
    private val page: WebviewPage,
) : Disposable {
    private val id = UUID.randomUUID().toString()
    private val browser = JBCefBrowser()
    private val query = JBCefJSQuery.create(browser as JBCefBrowserBase)
    private val handlers = CopyOnWriteArrayList<(String) -> Unit>()
    private val pending = ArrayList<String>()
    private var ready = false
    private var loaded = false

    val component: JComponent get() = browser.component

    init {
        Disposer.register(parent, this)
        Disposer.register(this, query)
        Disposer.register(this, browser)
        hosts[id] = this
        registerSchemeHandler()

        query.addHandler { json ->
            ApplicationManager.getApplication().invokeLater { handlers.forEach { it(json) } }
            null
        }
        browser.jbCefClient.addLoadHandler(
            object : CefLoadHandlerAdapter() {
                override fun onLoadStart(browser: CefBrowser, frame: CefFrame, transitionType: CefRequest.TransitionType) {
                    if (frame.isMain) synchronized(pending) { ready = false }
                }

                override fun onLoadEnd(browser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                    if (!frame.isMain) return
                    val queued = synchronized(pending) {
                        ready = true
                        pending.toList().also { pending.clear() }
                    }
                    queued.forEach(::run)
                }
            },
            browser.cefBrowser,
        )

        val bus = ApplicationManager.getApplication().messageBus.connect(this)
        bus.subscribe(LafManagerListener.TOPIC, LafManagerListener { applyTheme() })
        bus.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { applyTheme() })
    }

    /** Registers [handler] for messages the page sends; the argument is the JSON text of the message. */
    fun onMessage(handler: (json: String) -> Unit) {
        handlers.add(handler)
    }

    /** Sends [json], which must be valid JSON, to the page's `message` listeners as the event's `data`. */
    fun post(json: String) {
        val script = WebviewMessages.toPageScript(json)
        val deliver = synchronized(pending) {
            if (!ready) pending.add(script)
            ready
        }
        if (deliver) run(script)
    }

    /** Loads the page. Call once, after the handlers are registered. */
    fun load() {
        check(!loaded) { "Webview already loaded" }
        loaded = true
        browser.createImmediately()
        browser.loadURL("$ORIGIN/$id/$INDEX")
    }

    fun openDevTools() = browser.openDevtools()

    fun applyTheme() {
        run(WebviewShim.applyThemeScript(IdeTheme.variables(), IdeTheme.kind()))
    }

    private fun run(script: String) {
        val cef = browser.cefBrowser
        cef.executeJavaScript(script, cef.url, 0)
    }

    private fun indexHtml(): ByteArray {
        val bridge = "function (message) { ${query.inject("message")} }"
        val shim = WebviewShim.script(bridge, IdeTheme.variables(), IdeTheme.kind())
        val nonce = WebviewHtml.nonce()
        return WebviewHtml.render(page, ORIGIN, "$ORIGIN/$id/", shim, nonce).toByteArray(Charsets.UTF_8)
    }

    private fun read(path: String): ByteArray? = if (path == INDEX) indexHtml() else resources.read(path)

    override fun dispose() {
        hosts.remove(id)
        handlers.clear()
    }

    companion object {
        /**
         * Unique per loaded copy of this class. Every plugin bundles its own copy, and a shared domain would let one
         * copy's scheme handler replace another's.
         */
        val DOMAIN = "hmcts-webview-${UUID.randomUUID().toString().take(8)}.local"
        private val ORIGIN = "http://$DOMAIN"
        private const val INDEX = "index.html"
        private val hosts = ConcurrentHashMap<String, WebviewHost>()
        private var registered = false

        fun isSupported(): Boolean = JBCefApp.isSupported()

        @Synchronized
        private fun registerSchemeHandler() {
            if (registered) return
            registered = true
            CefApp.getInstance().registerSchemeHandlerFactory("http", DOMAIN) { _, _, _, request ->
                resolve(request.url)?.let(::BytesHandler)
            }
        }

        private fun resolve(url: String): Pair<String, ByteArray?>? {
            val path = url.removePrefix("$ORIGIN/").substringBefore('?').substringBefore('#')
            val hostId = path.substringBefore('/')
            val host = hosts[hostId] ?: return null
            val relative = URLDecoder.decode(path.substringAfter('/', ""), Charsets.UTF_8)
            return relative to host.read(relative)
        }
    }

    private class BytesHandler(private val resolved: Pair<String, ByteArray?>) : CefResourceHandler {
        private val bytes = resolved.second
        private var offset = 0

        override fun processRequest(request: CefRequest, callback: CefCallback): Boolean {
            callback.Continue()
            return true
        }

        override fun getResponseHeaders(response: CefResponse, responseLength: IntRef, redirectUrl: StringRef) {
            response.setHeaderByName("Cache-Control", "no-store", true)
            if (bytes == null) {
                response.status = 404
                response.mimeType = "text/plain"
                responseLength.set(0)
                return
            }
            response.status = 200
            response.mimeType = WebviewResources.mimeType(resolved.first)
            responseLength.set(bytes.size)
        }

        override fun readResponse(dataOut: ByteArray, bytesToRead: Int, bytesRead: IntRef, callback: CefCallback): Boolean {
            val data = bytes ?: return false.also { bytesRead.set(0) }
            val count = minOf(bytesToRead, data.size - offset)
            if (count <= 0) {
                bytesRead.set(0)
                return false
            }
            System.arraycopy(data, offset, dataOut, 0, count)
            offset += count
            bytesRead.set(count)
            return true
        }

        override fun cancel() {
            // The body is served from memory, so there is nothing to abort.
        }
    }
}
