package uk.gov.hmcts.builds.ide

import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uk.gov.hmcts.builds.core.AlertDetail
import uk.gov.hmcts.builds.core.FinishedEvent
import uk.gov.hmcts.builds.core.GitHubError
import uk.gov.hmcts.builds.core.GitHubErrorKind
import uk.gov.hmcts.builds.core.IDLE_POLL_MS
import uk.gov.hmcts.builds.core.JenkinsClient
import uk.gov.hmcts.builds.core.OpenPr
import uk.gov.hmcts.builds.core.PrBuildState
import uk.gov.hmcts.builds.core.anyPending
import uk.gov.hmcts.builds.core.awaitingStatus
import uk.gov.hmcts.builds.core.canRunAlerts
import uk.gov.hmcts.builds.core.evaluate
import uk.gov.hmcts.builds.core.firstFailedStage
import uk.gov.hmcts.builds.core.formatAlert
import uk.gov.hmcts.builds.core.formatInputAlert
import uk.gov.hmcts.builds.core.jenkinsStatusOf
import uk.gov.hmcts.builds.core.markInput
import uk.gov.hmcts.builds.core.nextPollDelay
import uk.gov.hmcts.builds.core.parseBuildUrl
import uk.gov.hmcts.builds.core.pausedStage
import uk.gov.hmcts.builds.core.searchMyOpenPrs

/**
 * Polls GitHub for the user's open PRs and alerts when a Jenkins build finishes or waits for input.
 * It is application-wide, so one IDE process alerts once however many projects are open.
 */
@Service(Service.Level.APP)
class PrAlertService(private val scope: CoroutineScope) : Disposable {
    private val log = logger<PrAlertService>()
    private val store = AlertStateStore.getInstance()
    private var job: Job? = null
    private val pollLock = Mutex()

    init {
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(BuildsSettings.CHANGED, BuildsSettings.Listener { restart() })
    }

    @Volatile
    private var offeredSignIn = false

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            delay(INITIAL_DELAY_MS)
            while (isActive) {
                val next =
                    try {
                        withContext(Dispatchers.IO) { pollLock.withLock { poll() } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.warn("PR alerts: ${e.message}")
                        IDLE_POLL_MS
                    }
                delay(next)
            }
        }
    }

    @Synchronized
    fun restart() {
        job?.cancel()
        job = null
        start()
    }

    private fun poll(): Long {
        val settings = BuildsSettings.getInstance().state
        if (!settings.prAlertsEnabled) return IDLE_POLL_MS
        val workspaces = CftWorkspace.open()
        val repos = workspaces.flatMap { CftWorkspace.getInstance(it).repos }
        if (!canRunAlerts(settings.prAlertsScope, repos.size)) return IDLE_POLL_MS

        val token = GitHubAuth.token()
        if (token == null) {
            offerSignIn()
            return IDLE_POLL_MS
        }
        var prs =
            try {
                searchMyOpenPrs(token)
            } catch (e: GitHubError) {
                if (e.kind == GitHubErrorKind.AUTH) offerSignIn()
                throw e
            }
        if (settings.prAlertsScope == BuildsSettings.SCOPE_WORKSPACE) {
            val slugs = repos.map { it.slug.lowercase() }.toSet()
            prs = prs.filter { it.slug.lowercase() in slugs }
        }

        val previous = store.read()
        val (next, events) = evaluate(previous, prs)
        store.write(next)
        events.forEach(::notifyFinished)
        checkInputs(prs)
        return nextPollDelay(anyPending(prs) || awaitingStatus(previous, prs))
    }

    private fun jenkinsClient(timeoutMs: Long): JenkinsClient? {
        CftWorkspace.open().firstOrNull()?.let { return JenkinsService.getInstance(it).client(timeoutMs) }
        val stored = CredentialStore.load(null) ?: return null
        return JenkinsClient(stored.url, stored.username, stored.token, timeoutMs = timeoutMs)
    }

    /** The project that holds the PR's repo, so Investigate opens its terminal there. */
    private fun projectFor(slug: String): Project? {
        val withWorkspace = CftWorkspace.open()
        return withWorkspace.firstOrNull { project -> CftWorkspace.getInstance(project).repos.any { it.slug.equals(slug, ignoreCase = true) } }
            ?: withWorkspace.firstOrNull()
            ?: ProjectManager.getInstance().openProjects.firstOrNull()
    }

    private fun checkInputs(prs: List<OpenPr>) {
        for (pr in prs) {
            val status = jenkinsStatusOf(pr.statuses)
            val build = if (status?.state == PrBuildState.PENDING && status.targetUrl != null) parseBuildUrl(status.targetUrl) else null
            if (build == null) continue
            try {
                val client = jenkinsClient(8_000) ?: continue
                val stage = pausedStage(client.getStages(build.buildUrl)) ?: continue
                val marked = markInput(store.read(), build.buildUrl)
                if (!marked.isNew) continue
                store.write(marked.state)
                alert(NotificationType.WARNING, formatInputAlert(pr.repo, pr.number, stage.name), pr.slug) { notification ->
                    openActions(notification, build.buildUrl, pr.url)
                }
            } catch (_: Exception) {
                // Off the VPN the stages are unreachable; the status-based alerts still work.
            }
        }
    }

    private fun notifyFinished(event: FinishedEvent) {
        val build = event.targetUrl?.let(::parseBuildUrl)
        val target =
            build?.let {
                InvestigateTarget(
                    repo = event.pr.repo,
                    jobName = it.jobName ?: "PR-${event.pr.number}",
                    buildNumber = it.number,
                    buildUrl = it.buildUrl,
                    branch = event.pr.headRef,
                    commit = event.pr.headSha,
                )
            }
        var detail = AlertDetail()
        var failedStage: String? = null
        if (build != null) {
            try {
                val client = jenkinsClient(8_000)
                if (client != null) {
                    val info = client.getBuild(build.buildUrl)
                    val duration = info.duration?.takeIf { it != 0L }
                    if (event.state != PrBuildState.SUCCESS) failedStage = firstFailedStage(client.getStages(build.buildUrl))?.name
                    detail = AlertDetail(failedStage, duration)
                }
            } catch (_: Exception) {
                // Not on the VPN: alert without the enrichment.
            }
        }

        val type = if (event.state == PrBuildState.SUCCESS) NotificationType.INFORMATION else NotificationType.ERROR
        val withStage = target?.copy(failedStage = failedStage)
        alert(type, formatAlert(event, detail), event.pr.slug) { notification ->
            openActions(notification, build?.buildUrl ?: event.targetUrl ?: event.pr.url, event.pr.url)
            if (event.state != PrBuildState.SUCCESS && withStage != null) {
                notification.addAction(
                    NotificationAction.createSimple("Investigate with Claude") {
                        projectFor(event.pr.slug)?.let { Investigator.investigate(it, withStage) }
                    },
                )
            }
        }
    }

    private fun openActions(notification: Notification, buildUrl: String, prUrl: String) {
        notification.addAction(NotificationAction.createSimple("Open Build") { BrowserUtil.browse(buildUrl) })
        notification.addAction(NotificationAction.createSimple("Open PR") { BrowserUtil.browse(prUrl) })
    }

    private fun alert(type: NotificationType, message: String, slug: String, configure: (Notification) -> Unit) {
        val notification = NotificationGroupManager.getInstance().getNotificationGroup(BuildsNotifications.GROUP)
            .createNotification("HMCTS Builds", message, type)
        configure(notification)
        notification.notify(projectFor(slug))
    }

    private fun offerSignIn() {
        if (offeredSignIn) return
        offeredSignIn = true
        NotificationGroupManager.getInstance().getNotificationGroup(BuildsNotifications.GROUP)
            .createNotification("Sign in to GitHub to get alerts when your pull request builds finish.", NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimple("Sign in") { GitHubAuth.signIn(null) })
            .notify(null)
    }

    override fun dispose() {
        job?.cancel()
    }

    companion object {
        private const val INITIAL_DELAY_MS = 5_000L

        fun getInstance(): PrAlertService = service()
    }
}
