package uk.gov.hmcts.ide.common.webview

import java.security.SecureRandom
import java.util.Base64

/**
 * A page that runs one bundled script. Paths are relative to the resource root, as in the extensions'
 * `webviewHtml.ts`.
 */
data class WebviewPage(
    val title: String,
    val script: String,
    val styles: List<String> = emptyList(),
    /** Directives replacing the defaults, such as `style-src`. */
    val csp: Map<String, String> = emptyMap(),
    val bodyClass: String? = null,
)

object WebviewHtml {
    fun nonce(): String = ByteArray(24).also(SecureRandom()::nextBytes).let { Base64.getEncoder().encodeToString(it) }

    fun csp(origin: String, nonce: String, overrides: Map<String, String>): String {
        val directives = linkedMapOf(
            "default-src" to "'none'",
            "style-src" to origin,
            "script-src" to "'nonce-$nonce'",
            "worker-src" to "blob:",
            "connect-src" to origin,
            "img-src" to "$origin data: blob:",
            "font-src" to "$origin data: blob:",
        )
        directives.putAll(overrides)
        return directives.entries.joinToString("; ") { (name, value) -> "$name $value" }
    }

    /** [shim] runs inline, ahead of the page script, so `acquireVsCodeApi` exists when the bundle starts. */
    fun render(page: WebviewPage, origin: String, base: String, shim: String, nonce: String): String {
        val styles = page.styles.joinToString("\n") { """<link rel="stylesheet" href="$base$it">""" }
        val bodyClass = page.bodyClass?.let { """ class="${escape(it)}"""" }.orEmpty()
        return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta http-equiv="Content-Security-Policy" content="${escape(csp(origin, nonce, page.csp))}">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<script nonce="$nonce">$shim</script>
$styles
<title>${escape(page.title)}</title>
</head>
<body$bodyClass>
<div id="app"></div>
<script nonce="$nonce" src="$base${page.script}"></script>
</body>
</html>"""
    }

    internal fun escape(text: String): String =
        text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}
