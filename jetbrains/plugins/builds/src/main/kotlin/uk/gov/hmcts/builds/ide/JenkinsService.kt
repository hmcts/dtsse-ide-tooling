package uk.gov.hmcts.builds.ide

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import uk.gov.hmcts.builds.core.JenkinsClient
import uk.gov.hmcts.builds.core.JenkinsError
import uk.gov.hmcts.builds.core.JenkinsErrorKind
import java.util.concurrent.CopyOnWriteArrayList

enum class ServiceState { READY, NO_CREDENTIALS, VPN_DOWN }

/** Credentials, the client built from them, and what the last failure says about reaching Jenkins. */
@Service(Service.Level.PROJECT)
class JenkinsService(private val project: Project) : Disposable {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var state: ServiceState = ServiceState.READY
        private set

    @Volatile
    var baseUrl: String = ""
        private set

    @Volatile
    private var cached: JenkinsClient? = null

    @Volatile
    private var creds: CredentialStore.Resolved? = null

    @Volatile
    private var warnedAuth = false

    init {
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(BuildsSettings.CHANGED, BuildsSettings.Listener { invalidate() })
    }

    fun onStateChange(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        Disposer.register(parent) { listeners.remove(listener) }
    }

    fun invalidate() {
        cached = null
        creds = null
        warnedAuth = false
    }

    /** Null when there are no credentials; the state is then [ServiceState.NO_CREDENTIALS]. Blocks: call off the EDT. */
    fun client(timeoutMs: Long? = null): JenkinsClient? {
        val resolved = creds ?: CredentialStore.load(CftWorkspace.getInstance(project).root)
        if (resolved == null) {
            setState(ServiceState.NO_CREDENTIALS)
            return null
        }
        creds = resolved
        baseUrl = resolved.url
        if (timeoutMs != null) return JenkinsClient(resolved.url, resolved.username, resolved.token, timeoutMs = timeoutMs)
        return cached ?: JenkinsClient(resolved.url, resolved.username, resolved.token).also { cached = it }
    }

    /** Records what an error means for the whole service. Returns true for a missing job (404). */
    fun handleError(error: Throwable): Boolean {
        if (error !is JenkinsError) throw error
        when (error.kind) {
            JenkinsErrorKind.NOT_FOUND -> return true
            JenkinsErrorKind.NETWORK, JenkinsErrorKind.HTTP -> setState(ServiceState.VPN_DOWN)
            JenkinsErrorKind.AUTH -> {
                setState(ServiceState.NO_CREDENTIALS)
                warnAuth()
            }
        }
        return false
    }

    fun markReady() = setState(ServiceState.READY)

    /** Asks for credentials. Returns true when they were stored; [onSaved] runs once they are saved and the service invalidated. Must run on the EDT. */
    fun promptForCredentials(onSaved: () -> Unit = {}): Boolean {
        val dialog = CredentialsDialog(project, BuildsSettings.getInstance().state.jenkinsUrl, CredentialStore.storedUsername().orEmpty())
        if (!dialog.showAndGet()) return false
        ApplicationManager.getApplication().executeOnPooledThread {
            CredentialStore.save(dialog.enteredUrl, dialog.enteredUsername, dialog.enteredToken)
            invalidate()
            markReady()
            BuildsSettings.getInstance().notifyChanged()
            onSaved()
        }
        return true
    }

    private fun setState(next: ServiceState) {
        if (state == next) return
        state = next
        listeners.forEach { it() }
    }

    private fun warnAuth() {
        if (warnedAuth) return
        warnedAuth = true
        NotificationGroupManager.getInstance().getNotificationGroup(BuildsNotifications.GROUP)
            .createNotification("Jenkins rejected the credentials.", NotificationType.WARNING)
            .addAction(NotificationAction.createSimple("Set Credentials") { ApplicationManager.getApplication().invokeLater { promptForCredentials() } })
            .notify(project)
    }

    override fun dispose() = listeners.clear()

    companion object {
        fun getInstance(project: Project): JenkinsService = project.service()
    }
}
