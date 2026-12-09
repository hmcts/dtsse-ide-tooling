package uk.gov.hmcts.notify.ide

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.content.ContentFactory
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.notify.core.NotifySidebar
import uk.gov.hmcts.notify.core.PickerEnvironment
import javax.swing.JComponent
import javax.swing.SwingConstants

class PickerToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val component = createComponent(project, toolWindow)
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(component, "", false))
        ActionManager.getInstance().getAction("HmctsNotify.Refresh")?.let { toolWindow.setTitleActions(listOf(it)) }
    }

    private fun createComponent(project: Project, toolWindow: ToolWindow): JComponent {
        if (!WebviewHost.isSupported()) {
            return JBLabel("The embedded browser (JCEF) isn't available in this IDE runtime.", SwingConstants.CENTER)
        }
        val app = NotifyApp.getInstance()
        val notify = NotifyProject.getInstance(project)
        val host = WebviewHost(toolWindow.disposable, NotifyWebviews.resources, NotifyWebviews.picker())
        val environment =
            object : PickerEnvironment {
                override fun post(json: String) = host.post(json)

                override fun showError(message: String) = NotifyNotifications.error(project, message)

                override fun log(line: String) = LOG.info(line)
            }
        val sidebar = NotifySidebar(app.service, notify.panels, NotifySettings.getInstance(), environment, app.pool)
        notify.sidebar = sidebar
        Disposer.register(toolWindow.disposable) {
            sidebar.dispose()
            if (notify.sidebar === sidebar) notify.sidebar = null
        }
        host.onMessage { sidebar.receive(it) }
        host.load()
        return host.component
    }

    companion object {
        private val LOG = Logger.getInstance(PickerToolWindowFactory::class.java)
    }
}
