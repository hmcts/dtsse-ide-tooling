package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.ide.common.webview.WebviewPage
import uk.gov.hmcts.ide.common.webview.WebviewResources
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.SwingConstants

/** The `.docx` preview: the extension's own webview bundle in a browser, driven by a [PreviewSession]. */
class PreviewEditor(project: Project, private val virtualFile: VirtualFile) : UserDataHolderBase(), FileEditor {
    private val content: JComponent

    init {
        content =
            if (WebviewHost.isSupported()) {
                val host = WebviewHost(this, resources(), PAGE)
                PreviewSession(project, virtualFile, host, this)
                host.load()
                host.component
            } else {
                JBLabel("The template preview needs the IDE's embedded browser (JCEF), which this runtime doesn't have.", SwingConstants.CENTER)
            }
    }

    override fun getComponent(): JComponent = content

    override fun getPreferredFocusedComponent(): JComponent = content

    override fun getName(): String = "HMCTS Template Preview"

    override fun getFile(): VirtualFile = virtualFile

    override fun setState(state: FileEditorState) = Unit

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = virtualFile.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun dispose() = Unit

    companion object {
        const val RESOURCE_ROOT = "/webview"
        val PAGE = WebviewPage(title = "HMCTS Template Preview", script = "webview.js", styles = listOf("webview.css"))

        fun resources(): WebviewResources = WebviewResources.fromClasspath(PreviewEditor::class.java.classLoader, RESOURCE_ROOT)
    }
}
