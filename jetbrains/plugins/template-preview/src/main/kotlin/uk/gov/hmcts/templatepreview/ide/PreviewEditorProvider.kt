package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Path

/**
 * Opens a `.docx` as a form and PDF preview. A `.docx` has no text editor, so there is no default editor for this
 * one to replace; it is placed after whichever editor an IDE does offer, as the VS Code extension keeps the default.
 */
class PreviewEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = isDocx(file) && file.isInLocalFileSystem

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = PreviewEditor(project, file)

    override fun getEditorTypeId(): String = EDITOR_TYPE_ID

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR

    companion object {
        const val EDITOR_TYPE_ID = "hmcts-template-preview"

        fun isDocx(file: VirtualFile): Boolean = !file.isDirectory && file.name.endsWith(".docx", ignoreCase = true)

        /** Opens [file] in the preview rather than any other editor offered for it. */
        fun open(project: Project, file: VirtualFile) {
            val manager = FileEditorManager.getInstance(project)
            OpenFileDescriptor(project, file).navigate(true)
            manager.setSelectedEditor(file, EDITOR_TYPE_ID)
        }

        fun open(project: Project, file: Path) {
            val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file) ?: return
            open(project, virtual)
        }
    }
}
