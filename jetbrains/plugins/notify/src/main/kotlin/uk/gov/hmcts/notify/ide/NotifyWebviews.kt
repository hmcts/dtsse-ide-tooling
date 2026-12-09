package uk.gov.hmcts.notify.ide

import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.ide.common.webview.WebviewPage
import uk.gov.hmcts.ide.common.webview.WebviewResources

/** The extension's own webview bundles, built into the plugin under `/webview`. */
object NotifyWebviews {
    val resources: WebviewResources = WebviewResources.fromClasspath(NotifyWebviews::class.java.classLoader, "/webview")

    fun picker() =
        WebviewPage(
            title = "GOV.UK Notify templates",
            script = "notify-picker.js",
            styles = listOf("webview.css", "notify.css"),
            bodyClass = "picker",
        )

    fun editor(): WebviewPage {
        val origin = "http://${WebviewHost.DOMAIN}"
        return WebviewPage(
            title = "GOV.UK Notify template",
            script = "notify-editor.js",
            styles = listOf("webview.css", "notify.css"),
            // Notify's email HTML is styled inline and may show images from anywhere.
            csp = mapOf("style-src" to "$origin 'unsafe-inline'", "img-src" to "$origin https: data:"),
        )
    }
}
