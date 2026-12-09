package uk.gov.hmcts.builds.ide

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.EnvironmentUtil
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import uk.gov.hmcts.builds.core.PromptVars
import uk.gov.hmcts.builds.core.firstFailedStage
import uk.gov.hmcts.builds.core.prNumberOf
import uk.gov.hmcts.builds.core.renderPrompt
import uk.gov.hmcts.builds.core.terminalName
import uk.gov.hmcts.ide.common.VpnState
import uk.gov.hmcts.ide.common.findOnPath
import uk.gov.hmcts.ide.common.splitCommand
import java.nio.file.Files
import java.nio.file.Path

data class InvestigateTarget(
    val repo: String,
    val jobName: String,
    val buildNumber: Int,
    val buildUrl: String,
    val branch: String? = null,
    val commit: String? = null,
    val failedStage: String? = null,
)

/** Opens a terminal running `hai "<prompt>"` in the workspace root, the way the VS Code extension does. */
object Investigator {
    fun investigate(project: Project, target: InvestigateTarget) {
        val name = terminalName(target.repo, target.jobName, target.buildNumber)
        if (focusExisting(project, name)) return

        val settings = BuildsSettings.getInstance().state
        val (command, args) = splitCommand(settings.investigateCommand.ifBlank { "hai" })
        val resolved = resolve(command)
        if (resolved == null) {
            Messages.showErrorDialog(
                project,
                "Can't find '$command' on PATH. Install @hmcts-cft/hai-cli (npm install -g @hmcts-cft/hai-cli), or change the command in Settings, HMCTS Builds.",
                "Investigate with Claude",
            )
            return
        }

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Preparing investigation", true) {
                private var prompt: String? = null
                private var proceed = true

                override fun run(indicator: ProgressIndicator) {
                    if (Vpn.state() == VpnState.DOWN) {
                        proceed = askToContinue(project)
                        if (!proceed) return
                    }
                    prompt = buildPrompt(project, target, settings.investigatePromptTemplate)
                }

                override fun onSuccess() {
                    val text = prompt ?: return
                    if (proceed) openTerminal(project, name, listOf(resolved) + args + text)
                }
            },
        )
    }

    private fun askToContinue(project: Project): Boolean {
        var answer = false
        ApplicationManager.getApplication().invokeAndWait {
            answer = Messages.showYesNoDialog(
                project,
                "The VPN looks down, so Claude cannot read the Jenkins build.",
                "Investigate with Claude",
                "Continue Anyway",
                "Cancel",
                Messages.getWarningIcon(),
            ) == Messages.YES
        }
        return answer
    }

    private fun buildPrompt(project: Project, target: InvestigateTarget, template: String): String {
        var branch = target.branch
        var commit = target.commit
        var failedStage = target.failedStage
        try {
            val client = JenkinsService.getInstance(project).client(10_000)
            if (client != null) {
                if (commit == null || branch == null) {
                    val revision = client.getRevision(target.buildUrl)
                    commit = commit ?: revision.commit
                    branch = branch ?: revision.branch
                }
                if (failedStage == null) failedStage = firstFailedStage(client.getStages(target.buildUrl))?.name
            }
        } catch (_: Exception) {
            // Details are best effort; the prompt drops whatever is missing.
        }

        val workspace = CftWorkspace.getInstance(project)
        val entry = workspace.repos.find { it.name == target.repo }
        val clonePath = if (entry != null && workspace.root != null) workspace.root.toString() + "/" + entry.path else ""
        val pr = prNumberOf(target.jobName)
        return renderPrompt(
            template,
            PromptVars(
                buildUrl = target.buildUrl,
                repo = target.repo,
                clonePath = clonePath,
                pr = if (pr != null) "PR #$pr" else "",
                branch = branch.orEmpty(),
                commit = commit.orEmpty(),
                failedStage = failedStage.orEmpty(),
            ),
        )
    }

    private fun resolve(command: String): String? {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val extensions = if (windows) listOf("", ".exe", ".cmd", ".bat") else listOf("")
        return findOnPath(command, EnvironmentUtil.getValue("PATH"), { Files.isExecutable(Path.of(it)) }, extensions)
    }

    private fun focusExisting(project: Project, name: String): Boolean {
        val tab = TerminalToolWindowTabsManager.getInstance(project).tabs.find { it.content.displayName == name } ?: return false
        ToolWindowManager.getInstance(project).getToolWindow("Terminal")?.activate {
            tab.content.manager?.setSelectedContent(tab.content)
        }
        return true
    }

    private fun openTerminal(project: Project, name: String, shellCommand: List<String>) {
        val root = CftWorkspace.getInstance(project).root?.toString() ?: project.basePath
        try {
            TerminalToolWindowTabsManager.getInstance(project).createTabBuilder()
                .tabName(name)
                .shellCommand(shellCommand)
                .also { builder -> root?.let(builder::workingDirectory) }
                .requestFocus(true)
                .createTab()
        } catch (e: Exception) {
            NotificationGroupManager.getInstance().getNotificationGroup(BuildsNotifications.GROUP)
                .createNotification("Could not open a terminal: ${e.message}", NotificationType.ERROR)
                .notify(project)
        }
    }
}
