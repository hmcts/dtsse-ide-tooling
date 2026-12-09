package uk.gov.hmcts.templatepreview.ide

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import uk.gov.hmcts.docmosis.inferSchema
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.ide.common.webview.WebviewResources
import uk.gov.hmcts.templatepreview.core.HostMessages
import uk.gov.hmcts.templatepreview.core.TemplateInfo
import uk.gov.hmcts.templatepreview.core.WORKER_URI
import uk.gov.hmcts.templatepreview.core.field
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JFrame

/**
 * Loads the extension's real webview bundle into a real JCEF browser, so it only runs with a display:
 * `xvfb-run ./gradlew :plugins:template-preview:test -PjcefDisplay`. Without one it passes without doing anything.
 *
 * It checks the whole path of a preview: the bundle starts and says it is ready, takes the template, fetches
 * the pdf.js worker, asks for a render, and draws the PDF it is sent.
 */
class WebviewBundleBrowserTest : BasePlatformTestCase() {
    private val enabled get() = !GraphicsEnvironment.isHeadless() && WebviewHost.isSupported()

    override fun setUp() {
        if (!GraphicsEnvironment.isHeadless()) super.setUp()
    }

    override fun tearDown() {
        if (!GraphicsEnvironment.isHeadless()) super.tearDown()
    }

    fun testBundleBootsLoadsItsWorkerAndDrawsAPdf() {
        if (!enabled) return
        val real = PreviewEditor.resources()
        val served = ConcurrentLinkedQueue<String>()
        // The bundle is served unchanged. A prelude and an epilogue let the test see the page through its one message channel.
        val resources =
            WebviewResources { path ->
                served.add(path)
                if (path != "webview.js") return@WebviewResources real.read(path)
                PRELUDE.toByteArray() + real.read(path)!! + EPILOGUE.toByteArray()
            }
        val host = WebviewHost(testRootDisposable, resources, PreviewEditor.PAGE)
        val received = LinkedBlockingQueue<String>()
        host.onMessage { received.add(it) }

        val result = inferSchema(listOf(field("claimant.name")))
        val init =
            HostMessages.init(TemplateInfo("T.docx", result.root, result.warnings), JsonObject(emptyMap()), ".hmcts-template-preview/T/default.json", WORKER_URI, false)
        val frame =
            JFrame("webview").apply {
                host.component.preferredSize = Dimension(1000, 700)
                contentPane.add(host.component)
                pack()
                isVisible = true
            }
        try {
            host.load()
            val types = ArrayList<String>()
            val pageErrors = ArrayList<String>()
            var canvas: JsonObject? = null
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline && canvas == null) {
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                val json = received.poll(200, TimeUnit.MILLISECONDS) ?: continue
                val message = Json.parseToJsonElement(json) as JsonObject
                val type = (message["type"] as JsonPrimitive).content
                types.add(type)
                when (type) {
                    "ready" -> host.post(init)
                    "render" -> host.post(HostMessages.pdf(1, (message["id"] as JsonPrimitive).intOrNull!!, minimalPdf()))
                    "test-canvas" -> canvas = message
                    "test-error" -> pageErrors.add((message["message"] as JsonPrimitive).content)
                }
            }
            val context = "messages $types; page errors $pageErrors; served ${served.toList()}"
            assertTrue("expected ready, then render, then a drawn page; $context", types.indexOf("ready") in 0 until types.indexOf("render") && canvas != null)
            assertTrue("the pdf.js worker was never fetched; $context", "pdf.worker.min.mjs" in served)
            assertEquals(1, (canvas!!["pages"] as JsonPrimitive).intOrNull)
            assertTrue((canvas["width"] as JsonPrimitive).intOrNull!! > 0)
        } finally {
            frame.dispose()
        }
    }

    /** One page with a filled rectangle, and no fonts, so nothing depends on the viewer's font handling. */
    private fun minimalPdf(): ByteArray {
        val stream = "0.2 0.4 0.8 rg 20 20 160 160 re f"
        val objects =
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << >> >>",
                "<< /Length ${stream.length} >>\nstream\n$stream\nendstream",
            )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = ArrayList<Int>()
        objects.forEachIndexed { i, body ->
            offsets.add(out.length)
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append("%010d 00000 n \n".format(it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private companion object {
        const val PRELUDE =
            "(function(){var api=window.acquireVsCodeApi();window.__testApi=api;window.acquireVsCodeApi=function(){return api;};" +
                "window.addEventListener('error',function(e){api.postMessage({type:'test-error',message:String(e.message)});});" +
                "window.addEventListener('unhandledrejection',function(e){api.postMessage({type:'test-error',message:'rejection: '+String(e.reason)});});})();\n"
        const val EPILOGUE =
            "\n(function(){var t=setInterval(function(){var b=document.querySelector('.banner.error:not([hidden])');" +
                "if(b){api_error(b.textContent);}var c=document.querySelectorAll('canvas.pdf-page');" +
                "if(c.length){clearInterval(t);window.__testApi.postMessage({type:'test-canvas',pages:c.length,width:c[0].width});}},100);" +
                "var reported=false;function api_error(text){if(!reported){reported=true;window.__testApi.postMessage({type:'test-error',message:'banner: '+text});}}})();\n"
    }
}
