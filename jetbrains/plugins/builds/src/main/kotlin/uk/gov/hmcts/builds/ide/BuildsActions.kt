package uk.gov.hmcts.builds.ide

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import uk.gov.hmcts.builds.core.Node
import uk.gov.hmcts.builds.core.NodeInfo
import uk.gov.hmcts.builds.core.hasJenkinsLink
import uk.gov.hmcts.builds.core.infoOf
import java.awt.datatransfer.StringSelection

abstract class NodeAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    protected fun node(e: AnActionEvent): Node? = e.getData(BuildsDataKeys.NODE)

    protected fun info(e: AnActionEvent): NodeInfo = infoOf(node(e))
}

class RefreshAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        RefreshListener.refreshAll(e.project ?: return)
    }
}

class SetCredentialsAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        if (JenkinsService.getInstance(project).promptForCredentials()) RefreshListener.refreshAll(project)
    }
}

class OpenInJenkinsAction : NodeAction() {
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = info(e).url != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        info(e).url?.let(BrowserUtil::browse)
    }
}

class CopyLinkAction : NodeAction() {
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = hasJenkinsLink(node(e))
    }

    override fun actionPerformed(e: AnActionEvent) {
        info(e).url?.let { CopyPasteManager.getInstance().setContents(StringSelection(it)) }
    }
}

class OpenPullRequestAction : NodeAction() {
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = info(e).prUrl != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        info(e).prUrl?.let(BrowserUtil::browse)
    }
}

class InvestigateAction : NodeAction() {
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = info(e).failedBuild != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val failed = info(e).failedBuild ?: return
        Investigator.investigate(
            project,
            InvestigateTarget(
                repo = failed.target.repo.name,
                jobName = failed.target.jobName,
                buildNumber = failed.target.build.number,
                buildUrl = failed.target.build.url,
            ),
        )
    }
}

class SignInToGitHubAction : AnAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) = GitHubAuth.signIn(e.project)
}
