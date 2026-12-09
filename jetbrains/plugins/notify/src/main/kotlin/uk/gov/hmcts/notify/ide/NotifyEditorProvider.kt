package uk.gov.hmcts.notify.ide

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorLocation
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import uk.gov.hmcts.ide.common.webview.WebviewHost
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.SwingConstants

class NotifyEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file is NotifyTemplateFile

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = NotifyFileEditor(file as NotifyTemplateFile)

    override fun getEditorTypeId(): String = "hmcts-notify-template"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

/** The editor tab of one template: a webview running the extension's editor bundle. */
class NotifyFileEditor(private val templateFile: NotifyTemplateFile) : UserDataHolderBase(), FileEditor {
    private val host: WebviewHost? = if (WebviewHost.isSupported()) WebviewHost(this, NotifyWebviews.resources, NotifyWebviews.editor()) else null

    private val component: JComponent =
        host?.component ?: JBLabel("The embedded browser (JCEF) isn't available in this IDE runtime, so the editor can't open.", SwingConstants.CENTER)

    init {
        if (host != null) {
            templateFile.panel.attach(this, host)
            host.load()
        }
    }

    override fun getComponent(): JComponent = component

    override fun getPreferredFocusedComponent(): JComponent = component

    override fun getName(): String = "GOV.UK Notify template"

    override fun getFile(): VirtualFile = templateFile

    override fun setState(state: FileEditorState) {
        // The editor has no restorable state.
    }

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = true

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
        // The editor never modifies itself, so there are no property changes to report.
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
        // Nothing is registered by addPropertyChangeListener.
    }

    override fun getCurrentLocation(): FileEditorLocation? = null

    override fun dispose() {
        templateFile.panel.detach(this)
    }
}
