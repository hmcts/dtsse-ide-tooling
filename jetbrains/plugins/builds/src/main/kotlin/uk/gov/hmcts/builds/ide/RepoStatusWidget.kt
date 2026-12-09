package uk.gov.hmcts.builds.ide

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import uk.gov.hmcts.builds.core.BuildSummary
import uk.gov.hmcts.builds.core.JenkinsError
import uk.gov.hmcts.builds.core.childJobUrl
import uk.gov.hmcts.builds.core.repoJobUrl
import uk.gov.hmcts.builds.core.statusFromBuild
import uk.gov.hmcts.builds.core.statusWord
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicLong

class RepoStatusWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = RepoStatusWidget.ID

    override fun getDisplayName(): String = "HMCTS Builds"

    override fun createWidget(project: Project): StatusBarWidget = RepoStatusWidget(project)

    override fun isAvailable(project: Project): Boolean = true
}

/** Shows the last master build of the repo you are editing, and opens it on click. */
class RepoStatusWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.TextPresentation {
    private val log = logger<RepoStatusWidget>()
    private val workspace = CftWorkspace.getInstance(project)
    private val jenkins = JenkinsService.getInstance(project)
    private val job: Job = SupervisorJob(BuildsProjectScope.of(project).coroutineContext.job)
    private val scope = CoroutineScope(BuildsProjectScope.of(project).coroutineContext + job)
    private val latestRequest = AtomicLong()
    private var statusBar: StatusBar? = null

    @Volatile
    private var text = ""

    @Volatile
    private var tooltip: String? = null

    @Volatile
    private var buildUrl: String? = null

    override fun ID(): String = ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
        val connection = project.messageBus.connect(this)
        connection.subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun selectionChanged(event: FileEditorManagerEvent) = update()
            },
        )
        connection.subscribe(RefreshListener.TOPIC, RefreshListener { update() })
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(BuildsSettings.CHANGED, BuildsSettings.Listener { update() })
        workspace.onChange(this) { update() }
        scope.launch {
            while (isActive) {
                update()
                delay(BuildsSettings.getInstance().refreshMs)
            }
        }
    }

    fun update() {
        val request = latestRequest.incrementAndGet()
        val file = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.let { runCatching { it.toNioPath() }.getOrNull() }
        scope.launch(Dispatchers.IO) {
            try {
                load(request, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Could not update the build status: ${e.message}", e)
                if (request == latestRequest.get()) show("", null, null)
            }
        }
    }

    private fun load(request: Long, file: java.nio.file.Path?) {
        val repo = file?.let(workspace::repoFor)
        val client = repo?.let { jenkins.client() }
        if (request != latestRequest.get()) return
        if (repo == null || client == null) {
            show("", null, null)
            return
        }
        try {
            val base = jenkins.baseUrl
            val build = lastMasterBuild(client, base, repo.name)
            if (request != latestRequest.get()) return
            if (build == null) {
                show("${repo.name} master: no build", "Last master build of ${repo.name}", null)
            } else {
                show("${repo.name} master ${statusWord(statusFromBuild(build))}", "Last master build of ${repo.name}", build.url)
            }
            jenkins.markReady()
        } catch (e: JenkinsError) {
            if (request != latestRequest.get()) return
            if (jenkins.handleError(e)) show("${repo.name}: no Jenkins job", "Last master build of ${repo.name}", null) else show("", null, null)
        }
    }

    private fun lastMasterBuild(client: uk.gov.hmcts.builds.core.JenkinsClient, base: String, repoName: String): BuildSummary? {
        val repoJob = repoJobUrl(base, repoName)
        return try {
            client.getLastBuild(childJobUrl(repoJob, "master"))
        } catch (e: JenkinsError) {
            if (!jenkins.handleError(e)) throw e
            client.getLastBuild(childJobUrl(repoJob, "main"))
        }
    }

    private fun show(newText: String, newTooltip: String?, url: String?) {
        text = newText
        tooltip = newTooltip
        buildUrl = url
        statusBar?.updateWidget(ID)
    }

    override fun getText(): String = text

    override fun getAlignment(): Float = 0f

    override fun getTooltipText(): String? = tooltip

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { buildUrl?.let(BrowserUtil::browse) }

    override fun dispose() {
        job.cancel()
        statusBar = null
    }

    companion object {
        const val ID = "HmctsBuilds.RepoStatus"
    }
}
