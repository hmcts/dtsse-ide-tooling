package uk.gov.hmcts.builds.ide

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import kotlinx.coroutines.CoroutineScope

/** The coroutine scope that lives as long as the project, for polling and background loads. */
@Service(Service.Level.PROJECT)
class BuildsProjectScope(val scope: CoroutineScope) {
    companion object {
        fun of(project: Project): CoroutineScope = project.service<BuildsProjectScope>().scope
    }
}

@Service(Service.Level.APP)
class BuildsAppScope(val scope: CoroutineScope) {
    companion object {
        fun get(): CoroutineScope = service<BuildsAppScope>().scope
    }
}

/** Published on a project's message bus when the user asks to reload everything. */
fun interface RefreshListener {
    fun refreshRequested()

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<RefreshListener> = Topic.create("HMCTS Builds refresh", RefreshListener::class.java)

        /** Drops the cached credentials and client, then asks the tree and status bar to reload. */
        fun refreshAll(project: Project) {
            JenkinsService.getInstance(project).invalidate()
            project.messageBus.syncPublisher(TOPIC).refreshRequested()
        }
    }
}
