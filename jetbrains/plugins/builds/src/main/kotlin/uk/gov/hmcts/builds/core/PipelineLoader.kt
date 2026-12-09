package uk.gov.hmcts.builds.core

/** Fetches the children of tree rows from Jenkins. Calls block; run them off the UI thread. */
class PipelineLoader(
    private val client: JenkinsClient,
    private val baseUrl: String,
    private val repos: List<RepoEntry>,
    private val productViews: Map<String, String>,
) {
    fun roots(): List<Node> = buildTeams(repos, client.listViewsWithJobs(), productViews).map(::TeamNode)

    fun children(node: Node): List<Node> =
        when (node) {
            is TeamNode -> node.team.repos.map { repo -> repoNode(node.team.view?.jobs.orEmpty(), repo) }
            is RepoNode -> repoChildren(node)
            is GroupNode ->
                node.jobs.map { (job, pr) ->
                    JobNode(if (pr != null) "PR-$pr" else decodeJobName(job.name), node.repo, job, pr)
                }
            is JobNode -> buildNodes(node)
            is BuildNode -> client.getStages(node.target.build.url).map { StageNode(it, node.target) }
            else -> emptyList()
        }

    private fun repoNode(viewJobs: List<JenkinsViewJob>, repo: RepoEntry): RepoNode {
        val main = masterJobsFromView(viewJobs, repo.name).main
        return RepoNode(repo, main?.let { statusFromColor(it.color) })
    }

    private fun repoChildren(node: RepoNode): List<Node> {
        val repo = node.repo
        val main = client.listJobs(repoJobUrl(baseUrl, repo.name))
        val nightly =
            try {
                client.listJobs(repoJobUrl(baseUrl, repo.name, nightly = true))
            } catch (e: JenkinsError) {
                if (e.kind != JenkinsErrorKind.NOT_FOUND) throw e
                emptyList()
            }
        val jobs = classifyJobs(main, nightly)
        val nodes = ArrayList<Node>()
        jobs.master?.let { nodes.add(JobNode(decodeJobName(it.name), repo, it)) }
        jobs.nightly?.let { nodes.add(JobNode("Nightly ${decodeJobName(it.name)}", repo, it)) }
        if (jobs.branches.isNotEmpty()) {
            nodes.add(GroupNode("Branches (${jobs.branches.size})", repo, jobs.branches.map { GroupedJob(it) }))
        }
        if (jobs.prs.isNotEmpty()) {
            nodes.add(GroupNode("Pull requests (${jobs.prs.size})", repo, jobs.prs.map { GroupedJob(it.job, it.number) }))
        }
        return nodes.ifEmpty { listOf(MessageNode(NO_JOB, node.key)) }
    }

    private fun buildNodes(node: JobNode): List<Node> {
        val detail = client.getJob(node.job.url)
        if (detail.builds.isEmpty()) return listOf(MessageNode("No builds yet", node.key))
        val jobName = decodeJobName(node.job.name)
        return detail.builds.map { BuildNode(BuildTarget(node.repo, jobName, node.job.url, it), node.pr) }
    }

    companion object {
        const val NO_JOB = "No Jenkins job"
    }
}
