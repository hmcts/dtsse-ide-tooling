package uk.gov.hmcts.ide.common.webview

import uk.gov.hmcts.ide.common.JsonTree

/** Messages travel as JSON text in both directions. */
object WebviewMessages {
    /**
     * The origin of the messages the page receives. The bundles check for the `vscode-webview://` scheme before they
     * trust a message, as VS Code's own webviews carry it.
     */
    const val PAGE_MESSAGE_ORIGIN = "vscode-webview://hmcts-ide"

    /** The JS that delivers [json] to the page as `window` `message` event data. */
    fun toPageScript(json: String): String {
        requireNotNull(JsonTree.parse(json)) { "Webview messages must be valid JSON: $json" }
        return "window.dispatchEvent(new MessageEvent('message', {data: ${escapeForScript(json)}, origin: '$PAGE_MESSAGE_ORIGIN'}));"
    }

    /** JSON allows U+2028 and U+2029 raw inside strings; older JS parsers reject them in source. */
    internal fun escapeForScript(json: String): String =
        json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
}
