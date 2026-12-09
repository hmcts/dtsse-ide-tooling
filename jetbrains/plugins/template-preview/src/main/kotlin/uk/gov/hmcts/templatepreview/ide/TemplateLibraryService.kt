package uk.gov.hmcts.templatepreview.ide

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.util.concurrency.AppExecutorUtil
import uk.gov.hmcts.templatepreview.core.errorMessage
import uk.gov.hmcts.templatepreview.core.library.GitHubError
import uk.gov.hmcts.templatepreview.core.library.GitHubErrorKind
import uk.gov.hmcts.templatepreview.core.library.LibraryConfig
import uk.gov.hmcts.templatepreview.core.library.LibraryHost
import uk.gov.hmcts.templatepreview.core.library.LibraryModel
import uk.gov.hmcts.templatepreview.core.library.Template
import uk.gov.hmcts.templatepreview.core.library.ViewState
import uk.gov.hmcts.templatepreview.core.library.baseName
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** The Templates tool window's data for one project: the listings of the configured libraries and the GitHub sign-in. */
@Service(Service.Level.PROJECT)
class TemplateLibraryService(private val project: Project) : LibraryHost, Disposable {
    private val log = logger<TemplateLibraryService>()
    private val listeners = CopyOnWriteArrayList<Runnable>()

    @Volatile var state: ViewState = ViewState.LOADING
        private set

    /** Counts the changes to the listings, so a view can tell whether the tree it built is current. */
    private val version = AtomicInteger()

    val listingsVersion: Int get() = version.get()

    @Volatile var message: String? = null
        private set

    val model: LibraryModel =
        LibraryModel(
            storage = systemDirectory(),
            host = this,
            settings = { TemplatePreviewSettings.getInstance().librariesJson() },
            tokenProviders = CredentialStore::providers,
            background = AppExecutorUtil.getAppExecutorService(),
        )

    init {
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(TemplatePreviewSettings.CHANGED, TemplatePreviewSettings.Listener { background { model.reconfigure() } })
    }

    override fun dispose() {
        listeners.clear()
    }

    /** [listener] runs on the event dispatch thread whenever the listings or the state change. */
    fun onChange(parent: Disposable, listener: Runnable) {
        listeners.add(listener)
        com.intellij.openapi.util.Disposer.register(parent) { listeners.remove(listener) }
    }

    private fun fire() {
        ApplicationManager.getApplication().invokeLater({ listeners.forEach { it.run() } }, ModalityState.any())
    }

    fun background(work: () -> Unit) {
        AppExecutorUtil.getAppExecutorService().execute {
            try {
                work()
            } catch (e: Exception) {
                log.warn("Template library task failed", e)
                notify(errorMessage(e), NotificationType.ERROR)
            }
        }
    }

    fun refresh(force: Boolean) = background { model.revalidate(force) }

    fun open(library: LibraryConfig, template: Template) {
        object : Task.Backgroundable(project, "Downloading ${baseName(template.path)}", true) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                model.open(library, template)
            }
        }.queue()
    }

    fun signIn() {
        ApplicationManager.getApplication().invokeLater {
            val dialog = TokenDialog(project)
            if (!dialog.showAndGet()) return@invokeLater
            val token = dialog.value
            background {
                CredentialStore.saveGithubToken(token)
                model.useToken(token)
            }
        }
    }

    override fun log(line: String) = log.info(line)

    override fun stateChanged(state: ViewState, message: String?) {
        this.state = state
        this.message = message
        fire()
    }

    override fun listingsChanged() {
        version.incrementAndGet()
        fire()
    }

    override fun fileUpdated(file: Path) {
        LocalFileSystem.getInstance().refreshNioFiles(listOf(file), true, false, null)
    }

    override fun notifyError(error: Throwable) {
        val text = "HMCTS Template Preview: ${errorMessage(error)}"
        val notification = group().createNotification(text, NotificationType.ERROR)
        if (error is GitHubError && error.kind == GitHubErrorKind.SSO && error.ssoUrl != null) {
            notification.addAction(NotificationAction.createSimpleExpiring("Authorise") { BrowserUtil.browse(error.ssoUrl) })
        } else if (error is GitHubError && error.kind == GitHubErrorKind.UNAUTHORIZED) {
            notification.addAction(NotificationAction.createSimpleExpiring("Sign in to GitHub") { signIn() })
        }
        notification.notify(project)
    }

    override fun offerSignIn(text: String) {
        group().createNotification(text, NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Sign in to GitHub") { signIn() })
            .notify(project)
    }

    override fun openPreview(file: Path) {
        ApplicationManager.getApplication().invokeLater({ PreviewEditorProvider.open(project, file) }, project.disposed)
    }

    private fun notify(text: String, type: NotificationType) {
        group().createNotification("HMCTS Template Preview: $text", type).notify(project)
    }

    private fun group() = NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)

    companion object {
        const val NOTIFICATION_GROUP = "HMCTS Template Preview"

        fun systemDirectory(): Path = Path.of(PathManager.getSystemPath(), "hmcts-template-preview")

        fun getInstance(project: Project): TemplateLibraryService = project.service()
    }
}
