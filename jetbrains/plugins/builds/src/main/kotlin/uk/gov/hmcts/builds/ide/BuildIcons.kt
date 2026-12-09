package uk.gov.hmcts.builds.ide

import com.intellij.icons.AllIcons
import com.intellij.ui.AnimatedIcon
import uk.gov.hmcts.builds.core.NodeIcon
import uk.gov.hmcts.builds.core.StatusIcon
import javax.swing.Icon

object BuildIcons {
    fun of(icon: NodeIcon): Icon? =
        when (icon) {
            NodeIcon.None -> null
            NodeIcon.Team -> AllIcons.Nodes.Folder
            NodeIcon.Repo -> AllIcons.Nodes.Module
            NodeIcon.Branches -> AllIcons.Vcs.Branch
            NodeIcon.PullRequests -> AllIcons.Vcs.Merge
            is NodeIcon.Status -> status(icon.icon)
        }

    private fun status(icon: StatusIcon): Icon =
        when (icon) {
            StatusIcon.PASSED -> AllIcons.RunConfigurations.TestPassed
            StatusIcon.FAILED -> AllIcons.RunConfigurations.TestFailed
            StatusIcon.WARNING -> AllIcons.General.Warning
            StatusIcon.ABORTED -> AllIcons.RunConfigurations.TestSkipped
            StatusIcon.RUNNING -> AnimatedIcon.Default.INSTANCE
            StatusIcon.NOT_BUILT -> AllIcons.RunConfigurations.TestNotRan
        }
}
