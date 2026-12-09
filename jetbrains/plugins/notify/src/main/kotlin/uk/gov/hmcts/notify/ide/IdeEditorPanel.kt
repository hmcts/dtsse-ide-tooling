package uk.gov.hmcts.notify.ide

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.LightVirtualFile
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.notify.core.DiffSide
import uk.gov.hmcts.notify.core.EditorPanel
import uk.gov.hmcts.notify.core.EditorPanelFactory
import uk.gov.hmcts.notify.core.TemplateRef
import uk.gov.hmcts.notify.tools.NotifyProduct
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** The virtual file an editor tab shows; it holds nothing, the webview shows the template. */
class NotifyTemplateFile(templateId: String, @Volatile var title: String) : LightVirtualFile("$templateId.notify") {
    init {
        isWritable = false
    }

    /** Set once, by the panel that owns this file. */
    lateinit var panel: IdeEditorPanel
}

/** An editor tab in the IDE: opens [file] in the editor area, and carries messages to and from the webview in it. */
class IdeEditorPanel(
    private val project: Project,
    val file: NotifyTemplateFile,
    private val onMessage: (String) -> Unit,
) : EditorPanel {
    private class Attached(val editor: FileEditor, val host: WebviewHost)

    // A template can be open in several editors at once, such as a split or a tab in another window.
    private val attached = CopyOnWriteArrayList<Attached>()

    init {
        file.panel = this
    }

    /** An editor calls this when it has a webview; messages from it are accepted until it is detached. */
    fun attach(editor: FileEditor, host: WebviewHost) {
        attached.add(Attached(editor, host))
        host.onMessage { json -> if (attached.any { it.host === host }) onMessage(json) }
    }

    fun detach(editor: FileEditor) {
        attached.removeIf { it.editor === editor }
    }

    override fun reveal() {
        ApplicationManager.getApplication().invokeLater({
            if (!project.isDisposed) FileEditorManager.getInstance(project).openFile(file)
        }, ModalityState.nonModal())
    }

    /** Reaches every editor showing the template. Messages for a tab that is closed are dropped: its webview asks for the template again when it is reopened. */
    override fun post(json: String) {
        attached.forEach { it.host.post(json) }
    }

    override fun setTitle(title: String) {
        file.title = title
        ApplicationManager.getApplication().invokeLater({
            if (!project.isDisposed) FileEditorManager.getInstance(project).updateFilePresentation(file)
        }, ModalityState.nonModal())
    }

    override fun copyToClipboard(text: String) {
        ApplicationManager.getApplication().invokeLater({ CopyPasteManager.getInstance().setContents(StringSelection(text)) }, ModalityState.nonModal())
    }

    override fun openExternal(url: String) = BrowserUtil.browse(url)

    override fun showDiff(title: String, left: DiffSide, right: DiffSide) {
        ApplicationManager.getApplication().invokeLater({
            val factory = DiffContentFactory.getInstance()
            val request = SimpleDiffRequest(title, factory.create(left.text), factory.create(right.text), left.title, right.title)
            DiffManager.getInstance().showDiff(project, request)
        }, ModalityState.nonModal())
    }

    override fun chooseDataFile(startIn: Path): Path? {
        var chosen: Path? = null
        ApplicationManager.getApplication().invokeAndWait({
            val descriptor =
                FileChooserDescriptorFactory.singleFile()
                    .withExtensionFilter("JSON", "json")
                    .withTitle("Load Data")
                    .withDescription("Choose a JSON file of personalisation to merge into the form.")
            val start = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(startIn) ?: project.baseDir()
            chosen = FileChooser.chooseFile(descriptor, project, start)?.let { Path.of(it.path) }
        }, ModalityState.nonModal())
        return chosen
    }

    override fun showError(message: String) = NotifyNotifications.error(project, message)

    override fun log(line: String) = LOG.info(line)

    private fun Project.baseDir() = basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }

    companion object {
        private val LOG = Logger.getInstance(IdeEditorPanel::class.java)
    }
}

class IdeEditorPanelFactory(private val project: Project) : EditorPanelFactory {
    override fun create(product: NotifyProduct, template: TemplateRef, title: String, onMessage: (String) -> Unit): EditorPanel {
        val panel = IdeEditorPanel(project, NotifyTemplateFile(template.id, title), onMessage)
        panel.reveal()
        return panel
    }
}
