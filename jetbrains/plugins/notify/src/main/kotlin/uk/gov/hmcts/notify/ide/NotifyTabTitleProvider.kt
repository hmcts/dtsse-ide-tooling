package uk.gov.hmcts.notify.ide

import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** Titles the tab with the template's name, which isn't known until the template has loaded. */
class NotifyTabTitleProvider : EditorTabTitleProvider {
    override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = (file as? NotifyTemplateFile)?.title
}
