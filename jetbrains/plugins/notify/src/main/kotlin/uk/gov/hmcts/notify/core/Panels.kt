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
    private class Entry(val session: NotifyEditorSession) {
        var panel: EditorPanel? = null
    }

    /** Lets the session exist before its panel does: the panel is made last, so a session that can't be built opens no tab. */
    private class LatePanel : EditorEnvironment {
        lateinit var target: EditorEnvironment

        override fun post(json: String) = target.post(json)

        override fun setTitle(title: String) = target.setTitle(title)

        override fun copyToClipboard(text: String) = target.copyToClipboard(text)

        override fun openExternal(url: String) = target.openExternal(url)

        override fun showDiff(title: String, left: DiffSide, right: DiffSide) = target.showDiff(title, left, right)

        override fun chooseDataFile(startIn: Path): Path? = target.chooseDataFile(startIn)

        override fun showError(message: String) = target.showError(message)

        override fun log(line: String) = target.log(line)
    }

    private val sessions = ConcurrentHashMap<String, Entry>()

    /** Throws when the template can't be opened, for the caller to report; nothing is opened then. */
    fun open(product: NotifyProduct, template: TemplateRef) {
        val id = "${product.id}/${template.id}"
        if (reuse(sessions[id])) return
        val late = LatePanel()
        val entry = Entry(NotifyEditorSession(service, late, product, template.id, storageRoot(), pool))
        val raced = sessions.putIfAbsent(id, entry)
        if (raced != null) {
            entry.session.dispose()
            reuse(raced)
            return
        }
        try {
            val panel = factory.create(product, template, "Notify: ${template.name}") { json -> entry.session.receive(json) }
            late.target = panel
            entry.panel = panel
        } catch (e: Throwable) {
            sessions.remove(id, entry)
            entry.session.dispose()
            throw e
        }
    }

    private fun reuse(existing: Entry?): Boolean {
        existing ?: return false
        existing.panel?.reveal()
        if (existing.session.failed) existing.session.load()
        return true
    }

    fun dispose() {
        sessions.values.forEach { it.session.dispose() }
        sessions.clear()
    }
}
