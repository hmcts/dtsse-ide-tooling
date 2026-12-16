package uk.gov.hmcts.builds.core

import uk.gov.hmcts.ide.common.formatDuration
import uk.gov.hmcts.ide.common.relativeTime

data class BuildTarget(val repo: RepoEntry, val jobName: String, val jobUrl: String, val build: BuildSummary)

data class GroupedJob(val job: JobSummary, val pr: Int? = null)

/** A row of the pipelines tree. [key] identifies the row across refreshes. */
sealed interface Node {
    val key: String
}

data class TeamNode(val team: Team) : Node {
    override val key = "team:${team.product}"
}

data class RepoNode(val repo: RepoEntry, val masterStatus: BuildStatus? = null) : Node {
    override val key = "repo:${repo.path}"
}

data class GroupNode(val label: String, val repo: RepoEntry, val jobs: List<GroupedJob>) : Node {
    override val key = "group:${repo.path}:${if (jobs.firstOrNull()?.pr != null) "prs" else "branches"}"
}

data class JobNode(val label: String, val repo: RepoEntry, val job: JobSummary, val pr: Int? = null) : Node {
    override val key = "job:${job.url}"
}

data class BuildNode(val target: BuildTarget, val pr: Int? = null) : Node {
    override val key = "build:${target.build.url}"
}

data class StageNode(val stage: Stage, val target: BuildTarget) : Node {
    override val key = "stage:${target.build.url}:${stage.id ?: stage.name}"
}

data class MessageNode(val text: String, val parentKey: String) : Node {
    override val key = "message:$parentKey"
}

data class FailedBuild(val target: BuildTarget, val pr: Int?)

data class NodeInfo(val url: String? = null, val prUrl: String? = null, val failedBuild: FailedBuild? = null)

fun prUrl(repo: RepoEntry, number: Int): String = "https://github.com/${repo.slug}/pull/$number"

/** What the context-menu actions need to know about a row. */
fun infoOf(node: Node?): NodeInfo =
    when (node) {
        is TeamNode -> node.team.view?.let { NodeInfo(url = it.url) } ?: NodeInfo()
        is JobNode -> NodeInfo(url = node.job.url, prUrl = node.pr?.let { prUrl(node.repo, it) })
        is BuildNode -> buildInfo(node.target, failedCandidate = true)
        is StageNode -> buildInfo(node.target, failedCandidate = false)
        else -> NodeInfo()
    }

private fun buildInfo(target: BuildTarget, failedCandidate: Boolean): NodeInfo {
    val pr = prNumberOf(target.jobName)
    val status = statusFromBuild(target.build)
    val failed = failedCandidate && (status == BuildStatus.FAILURE || status == BuildStatus.UNSTABLE)
    return NodeInfo(
        url = target.build.url,
        prUrl = pr?.let { prUrl(target.repo, it) },
        failedBuild = if (failed) FailedBuild(target, pr) else null,
    )
}

/** Whether Copy Link applies: any Jenkins-backed row except a team. */
fun hasJenkinsLink(node: Node?): Boolean = node !is TeamNode && infoOf(node).url != null

sealed interface NodeIcon {
    data object None : NodeIcon

    data object Team : NodeIcon

    data object Repo : NodeIcon

    data object Branches : NodeIcon

    data object PullRequests : NodeIcon

    data class Status(val icon: StatusIcon) : NodeIcon
}

data class Presentation(
    val text: String,
    val description: String = "",
    val tooltip: String? = null,
    val icon: NodeIcon = NodeIcon.None,
    val expandable: Boolean = false,
)

fun presentationOf(node: Node, now: Long): Presentation =
    when (node) {
        is MessageNode -> Presentation(node.text)
        is TeamNode -> {
            val team = node.team
            Presentation(
                text = team.label,
                description = "${team.repos.size} ${if (team.repos.size == 1) "repo" else "repos"}",
                tooltip = listOf(team.product, team.view?.url ?: "No Jenkins view").joinToString("\n"),
                icon = NodeIcon.Team,
                expandable = true,
            )
        }
        is RepoNode ->
            Presentation(
                text = node.repo.name,
                description = node.masterStatus?.let { "master ${statusWord(it)}" }.orEmpty(),
                tooltip = node.repo.slug,
                icon = node.masterStatus?.let { NodeIcon.Status(iconFor(it)) } ?: NodeIcon.Repo,
                expandable = true,
            )
        is GroupNode ->
            Presentation(
                text = node.label,
                icon = if (node.jobs.firstOrNull()?.pr != null) NodeIcon.PullRequests else NodeIcon.Branches,
                expandable = true,
            )
        is JobNode -> {
            val build = node.job.lastBuild
            val status = if (build != null) statusFromBuild(build) else statusFromColor(node.job.color)
            val age = build?.timestamp?.takeIf { it != 0L }?.let { " · ${relativeTime(it, now)}" }.orEmpty()
            Presentation(
                text = node.label,
                description = if (build != null) "#${build.number} ${statusWord(status)}$age" else "not built",
                tooltip = node.job.url,
                icon = NodeIcon.Status(iconFor(status)),
                expandable = true,
            )
        }
        is BuildNode -> {
            val build = node.target.build
            val status = statusFromBuild(build)
            val parts = ArrayList<String>()
            parts.add(statusWord(status))
            if (build.building != true && (build.duration ?: 0) != 0L) parts.add(formatDuration(build.duration!!))
            build.timestamp?.takeIf { it != 0L }?.let { parts.add(relativeTime(it, now)) }
            Presentation(
                text = "#${build.number}",
                description = parts.joinToString(" · "),
                tooltip = build.url,
                icon = NodeIcon.Status(iconFor(status)),
                expandable = true,
            )
        }
        is StageNode ->
            Presentation(
                text = node.stage.name,
                description =
                    listOfNotNull(
                        "waiting for input".takeIf { node.stage.status == "PAUSED_PENDING_INPUT" },
                        node.stage.durationMillis?.takeIf { it != 0L }?.let(::formatDuration),
                    ).joinToString(" · "),
                icon = NodeIcon.Status(iconFor(statusFromStage(node.stage.status))),
            )
    }
