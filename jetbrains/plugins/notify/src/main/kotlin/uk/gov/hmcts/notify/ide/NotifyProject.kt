package uk.gov.hmcts.notify.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import uk.gov.hmcts.notify.core.NotifyPanels
import uk.gov.hmcts.notify.core.NotifySidebar
import java.nio.file.Path

/** One project's editor panels and side view. Saved data and drafts go under the project's root. */
@Service(Service.Level.PROJECT)
class NotifyProject(private val project: Project) : Disposable {
    private val app = NotifyApp.getInstance()

    val panels =
        NotifyPanels(
            app.service,
            { project.basePath?.let(Path::of) ?: Path.of(PathManager.getSystemPath(), "hmcts-notify") },
            app.pool,
            IdeEditorPanelFactory(project),
        )

    /** Set while the side view exists. */
    @Volatile var sidebar: NotifySidebar? = null

    init {
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            NotifySettings.CHANGED,
            NotifySettings.Listener { sidebar?.let { app.pool.execute(it::productsChanged) } },
        )
    }

    override fun dispose() {
        panels.dispose()
    }

    companion object {
        fun getInstance(project: Project): NotifyProject = project.service()
    }
}
