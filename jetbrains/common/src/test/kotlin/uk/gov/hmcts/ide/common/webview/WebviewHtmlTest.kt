package uk.gov.hmcts.ide.common.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class WebviewHtmlTest {
    private val origin = "http://hmcts-webview.local"
    private val page = WebviewPage(title = "Notify <picker>", script = "notify-picker.js", styles = listOf("webview.css", "notify.css"), bodyClass = "picker")

    @Test
    fun defaultsToTheExtensionsStrictPolicy() {
        val csp = WebviewHtml.csp(origin, "N", emptyMap())
        assertEquals(
            "default-src 'none'; style-src $origin; script-src 'nonce-N'; worker-src blob:; connect-src $origin; " +
                "img-src $origin data: blob:; font-src $origin data: blob:",
            csp,
        )
    }

    @Test
    fun letAPageReplaceDirectives() {
        val csp = WebviewHtml.csp(origin, "N", mapOf("style-src" to "$origin 'unsafe-inline'", "frame-src" to "blob:"))
        assertTrue(csp.contains("style-src $origin 'unsafe-inline'; script-src"))
        assertTrue(csp.endsWith("frame-src blob:"))
    }

    @Test
    fun rendersTheShimBeforeThePageScript() {
        val html = WebviewHtml.render(page, origin, "$origin/h/", "SHIM()", "N")
        assertTrue(html.indexOf("<script nonce=\"N\">SHIM()</script>") in 0 until html.indexOf("src=\"$origin/h/notify-picker.js\""))
        assertTrue(html.contains("""<script nonce="N" src="$origin/h/notify-picker.js"></script>"""))
        assertTrue(html.contains("""<link rel="stylesheet" href="$origin/h/webview.css">"""))
        assertTrue(html.contains("""<link rel="stylesheet" href="$origin/h/notify.css">"""))
        assertTrue(html.contains("""<body class="picker">"""))
        assertTrue(html.contains("""<div id="app"></div>"""))
    }

    @Test
    fun escapesTheTitleAndOmitsAnEmptyBodyClass() {
        val html = WebviewHtml.render(page.copy(bodyClass = null), origin, "$origin/h/", "", "N")
        assertTrue(html.contains("<title>Notify &lt;picker&gt;</title>"))
        assertTrue(html.contains("<body>"))
    }

    @Test
    fun generatesAFreshNonceEachTime() {
        assertNotEquals(WebviewHtml.nonce(), WebviewHtml.nonce())
        assertTrue(WebviewHtml.nonce().length >= 32)
    }

    @Test
    fun rejectsPathsThatClimbOutOfTheRoot() {
        assertNull(WebviewResources.normalise("../secret"))
        assertNull(WebviewResources.normalise("a/../../b"))
        assertNull(WebviewResources.normalise("a//b"))
        assertNull(WebviewResources.normalise("a\\b"))
        assertEquals("a/b.js", WebviewResources.normalise("/a/b.js"))
    }

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource(
        "app.js,text/javascript", "pdf.worker.min.mjs,text/javascript", "webview.css,text/css", "index.html,text/html",
        "x.svg,image/svg+xml", "x.woff2,font/woff2", "x.map,application/json", "x.bin,application/octet-stream",
        "noextension,application/octet-stream",
    )
    fun guessesMimeTypes(path: String, mime: String) = assertEquals(mime, WebviewResources.mimeType(path))

    @Test
    fun readsAssetsFromTheClasspathAndRefusesTraversal() {
        val resources = WebviewResources.fromClasspath(javaClass.classLoader, "/webview-test")
        assertEquals("body{margin:0}", resources.read("sample.css")?.toString(Charsets.UTF_8)?.trim())
        assertNull(resources.read("missing.css"))
        assertNull(resources.read("../webview-test/sample.css"))
        assertFalse(resources.read("sample.css") == null)
    }
}
