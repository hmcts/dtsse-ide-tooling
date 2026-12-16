package uk.gov.hmcts.ide.common.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.get
import uk.gov.hmcts.ide.common.string

class WebviewShimTest {
    private val theme = mapOf("--vscode-foreground" to "#fff", "--vscode-font-family" to "\"A B\", sans-serif")

    @Test
    fun definesAcquireVsCodeApiWithTheThreeMethods() {
        val script = WebviewShim.script("function (m) { bridge(m); }", theme, "vscode-dark")
        assertTrue(script.contains("window.acquireVsCodeApi = function"))
        assertTrue(script.contains("postMessage: function"))
        assertTrue(script.contains("getState: function"))
        assertTrue(script.contains("setState: function"))
    }

    @Test
    fun postsMessagesAsJsonThroughTheBridge() {
        val script = WebviewShim.script("function (m) { bridge(m); }", theme, "vscode-dark")
        assertTrue(script.contains("var post = function (m) { bridge(m); };"))
        assertTrue(script.contains("post(JSON.stringify("))
    }

    @Test
    fun refusesASecondAcquire() {
        assertTrue(WebviewShim.script("function () {}", theme, "vscode-dark").contains("has already been acquired"))
    }

    @Test
    fun embedsTheInitialThemeAsJson() {
        val json = JsonTree.parse(WebviewShim.themeJson(theme, "vscode-light"))
        assertEquals("vscode-light", json["kind"].string())
        assertEquals("\"A B\", sans-serif", json["variables"]["--vscode-font-family"].string())
    }

    @Test
    fun buildsTheScriptThatReappliesTheTheme() {
        val script = WebviewShim.applyThemeScript(theme, "vscode-dark")
        assertTrue(script.startsWith("window.__hmctsApplyTheme && window.__hmctsApplyTheme({"))
        assertTrue(script.contains("\"--vscode-foreground\":\"#fff\""))
    }
}
