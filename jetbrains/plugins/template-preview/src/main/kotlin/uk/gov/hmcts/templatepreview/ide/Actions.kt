package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import uk.gov.hmcts.templatepreview.core.library.LibraryNode
import uk.gov.hmcts.templatepreview.core.library.SearchItem
import javax.swing.JList

/** Opens the selected or open `.docx` in the preview. */
class PreviewTemplateAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = e.project != null && file != null && PreviewEditorProvider.isDocx(file)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf(PreviewEditorProvider::isDocx)
        if (file == null) {
            FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.takeIf(PreviewEditorProvider::isDocx)
                ?.let { PreviewEditorProvider.open(project, it) }
            return
        }
        PreviewEditorProvider.open(project, file)
    }
}

class RefreshTemplatesAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        TemplateLibraryService.getInstance(e.project ?: return).refresh(true)
    }
}

class SignInToGitHubAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        TemplateLibraryService.getInstance(e.project ?: return).signIn()
    }
}

class ConfigureLibrariesAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) = open(e.project)

    companion object {
        fun open(project: Project?) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, TemplatePreviewConfigurable::class.java)
        }
    }
}

/** Previews the template selected in the Templates tree. */
class OpenLibraryTemplateAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && e.getData(TemplateDataKeys.NODE) is LibraryNode.TemplateFile
    }

    override fun actionPerformed(e: AnActionEvent) {
        val node = e.getData(TemplateDataKeys.NODE) as? LibraryNode.TemplateFile ?: return
        TemplateLibraryService.getInstance(e.project ?: return).open(node.library, node.template)
    }
}

/** Searches every template of every library by file name and folder. */
class SearchTemplatesAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val service = TemplateLibraryService.getInstance(project)
        service.background {
            if (service.model.configuredLibraries.isEmpty()) {
                javax.swing.SwingUtilities.invokeLater { ConfigureLibrariesAction.open(project) }
                return@background
            }
            service.model.loadCached()
            val items = service.model.searchItems()
            javax.swing.SwingUtilities.invokeLater { showPopup(project, service, items) }
            service.model.revalidate(false)
        }
    }

    private fun showPopup(project: Project, service: TemplateLibraryService, items: List<SearchItem>) {
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(items)
            .setTitle("Search Templates")
            .setNamerForFiltering { "${it.label} ${it.description}" }
            .setRenderer(
                object : ColoredListCellRenderer<SearchItem>() {
                    override fun customizeCellRenderer(list: JList<out SearchItem>, value: SearchItem?, index: Int, selected: Boolean, hasFocus: Boolean) {
                        value ?: return
                        append(value.label)
                        if (value.description.isNotEmpty()) append("  ${value.description}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                },
            )
            .setItemChosenCallback { service.open(it.library, it.template) }
            .setNamerForFiltering { "${it.label} ${it.description}" }
            .createPopup()
            .showCenteredInCurrentWindow(project)
    }
}
