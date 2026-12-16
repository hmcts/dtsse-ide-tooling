package uk.gov.hmcts.builds.ide

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity

/** Starts the application-wide PR alerts the first time a project opens. */
class BuildsStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        PrAlertService.getInstance().start()
    }
}
