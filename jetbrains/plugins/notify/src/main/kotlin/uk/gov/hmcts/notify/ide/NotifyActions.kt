package uk.gov.hmcts.notify.ide

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.ProjectManager

class RefreshAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val sidebar = NotifyProject.getInstance(e.project ?: return).sidebar ?: return
        NotifyApp.getInstance().pool.execute(sidebar::refresh)
    }
}

class ForgetKeysAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val app = NotifyApp.getInstance()
        app.service.forgetKeys()
        ProjectManager.getInstance().openProjects.forEach { NotifyProject.getInstance(it).sidebar?.keysForgotten() }
        NotifyNotifications.info(e.project, "Forgot the GOV.UK Notify API keys.")
    }
}
