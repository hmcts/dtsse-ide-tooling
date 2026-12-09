package uk.gov.hmcts.notify.ide

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotifyWebviewBundleTest {
    private fun text(path: String): String {
        val bytes = NotifyWebviews.resources.read(path)
        assertNotNull(bytes, "$path is in the plugin")
        return String(bytes!!)
    }

    @Test
    fun `holds both bundles and their styles`() {
        for (file in listOf("notify-picker.js", "notify-editor.js", "webview.css", "notify.css")) {
            assertTrue(text(file).isNotEmpty(), file)
        }
    }

    @Test
    fun `leaves out the product table in notify-tools products`() {
        assertFalse(text("notify-editor.js").contains("sptribs-aat"))
        assertFalse(text("notify-picker.js").contains("sptribs-aat"))
    }

    @Test
    fun `uses the VS Code webview API the host stands in for`() {
        assertTrue(text("notify-editor.js").contains("acquireVsCodeApi"))
        assertTrue(text("notify-picker.js").contains("vscode-webview://"))
    }

    @Test
    fun `serves nothing outside the bundle`() {
        assertTrue(NotifyWebviews.resources.read("../META-INF/plugin.xml") == null)
        assertTrue(NotifyWebviews.resources.read("missing.js") == null)
    }
}
