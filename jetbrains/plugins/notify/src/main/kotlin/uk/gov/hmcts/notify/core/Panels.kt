package uk.gov.hmcts.notify.core

import uk.gov.hmcts.notify.tools.NotifyProduct
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

data class TemplateRef(val id: String, val name: String)

/** An editor panel in the IDE, which can be closed and opened again. */
interface EditorPanel : EditorEnvironment {
    /** Brings the panel to the front, opening it again if it was closed. */
    fun reveal()
}

fun interface EditorPanelFactory {
    /** Opens a panel, titled [title]; the panel passes the text of each message its webview sends to [onMessage]. */
    fun create(product: NotifyProduct, template: TemplateRef, title: String, onMessage: (json: String) -> Unit): EditorPanel
}

/**
 * One editor panel per template, reused when the template is opened again. A session outlives its panel's tab: the
 * webview asks for the template again when it is reopened.
 */
class NotifyPanels(
    private val service: NotifyService,
    private val storageRoot: () -> Path,
    private val pool: Executor,
    private val factory: EditorPanelFactory,
) {
    private class Entry {
        var panel: EditorPanel? = null
        var session: NotifyEditorSession? = null
    }

    private val sessions = ConcurrentHashMap<String, Entry>()

    fun open(product: NotifyProduct, template: TemplateRef) {
        val id = "${product.id}/${template.id}"
        val entry = Entry()
        val existing = sessions.putIfAbsent(id, entry)
        if (existing != null) {
            existing.panel?.reveal()
            if (existing.session?.failed == true) existing.session?.load()
            return
        }
        try {
            val panel = factory.create(product, template, "Notify: ${template.name}") { json -> entry.session?.receive(json) }
            entry.panel = panel
            entry.session = NotifyEditorSession(service, panel, product, template.id, storageRoot(), pool)
        } catch (e: Throwable) {
            sessions.remove(id, entry)
            throw e
        }
    }

    fun dispose() {
        sessions.values.forEach { it.session?.dispose() }
        sessions.clear()
    }
}
