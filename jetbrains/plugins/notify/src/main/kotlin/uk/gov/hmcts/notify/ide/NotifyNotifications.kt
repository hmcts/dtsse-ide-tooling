package uk.gov.hmcts.notify.ide

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

object NotifyNotifications {
    const val GROUP = "GOV.UK Notify Templates"

    fun error(project: Project?, message: String) = show(project, message, NotificationType.ERROR)

    fun info(project: Project?, message: String) = show(project, message, NotificationType.INFORMATION)

    private fun show(project: Project?, message: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup(GROUP).createNotification(message, type).notify(project)
    }
}
