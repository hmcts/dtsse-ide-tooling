package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.HttpResult

class PipelineModelTest {
    private val repo = repoEntry("apps/pcs/pcs-api", "pcs")
    private val now = 1_700_000_000_000L

    private fun build(number: Int = 7, result: String? = "FAILURE", building: Boolean? = false, timestamp: Long? = now - 5 * 60_000, duration: Long? = 61_000) =
        BuildSummary(number, result, building, timestamp, duration, "https://b/job/F/job/pcs-api/job/PR-9/$number/")

    private fun target(jobName: String = "PR-9", build: BuildSummary = build()) = BuildTarget(repo, jobName, "https://b/job/F/job/pcs-api/job/$jobName/", build)

    @Test
    fun describesWhatMenuActionsNeed() {
        val team = Team("pcs", "PCS", listOf(repo), JenkinsViewWithJobs("PCS", "https://b/view/PCS/", emptyList()))
        assertEquals(NodeInfo(url = "https://b/view/PCS/"), infoOf(TeamNode(team)))
        assertEquals(NodeInfo(), infoOf(TeamNode(Team("x", "x", emptyList()))))
        assertEquals(NodeInfo(), infoOf(RepoNode(repo)))
        assertEquals(NodeInfo(), infoOf(null))

        val job = JobSummary("PR-9", "https://b/job/F/job/pcs-api/job/PR-9/")
        assertEquals(NodeInfo(job.url, "https://github.com/hmcts/pcs-api/pull/9"), infoOf(JobNode("PR-9", repo, job, 9)))
        assertEquals(NodeInfo(job.url), infoOf(JobNode("master", repo, job)))
    }

    @Test
    fun offersInvestigationOnlyForFailedOrUnstableBuilds() {
        val failed = infoOf(BuildNode(target(), 9))
        assertEquals("https://github.com/hmcts/pcs-api/pull/9", failed.prUrl)
        assertEquals(FailedBuild(target(), 9), failed.failedBuild)
        assertNull(infoOf(BuildNode(target(build = build(result = "SUCCESS")))).failedBuild)
        assertEquals(9, infoOf(BuildNode(target(build = build(result = "UNSTABLE")))).failedBuild?.pr)
        assertNull(infoOf(StageNode(Stage(name = "s", status = "FAILED"), target())).failedBuild)
        assertEquals("https://github.com/hmcts/pcs-api/pull/9", infoOf(StageNode(Stage(name = "s", status = "FAILED"), target())).prUrl)
        assertNull(infoOf(BuildNode(target("master"))).prUrl)
    }

    @Test
    fun copiesLinksFromJenkinsRowsButNotTeams() {
        val team = Team("pcs", "PCS", listOf(repo), JenkinsViewWithJobs("PCS", "v", emptyList()))
        assertFalse(hasJenkinsLink(TeamNode(team)))
        assertFalse(hasJenkinsLink(RepoNode(repo)))
        assertTrue(hasJenkinsLink(BuildNode(target())))
    }

    @Test
    fun keysRowsStablyAcrossRefreshes() {
        assertEquals(BuildNode(target()).key, BuildNode(target(build = build(result = "SUCCESS"))).key)
        assertEquals("group:apps/pcs/pcs-api:prs", GroupNode("Pull requests (1)", repo, listOf(GroupedJob(JobSummary("PR-9", "u"), 9))).key)
        assertEquals("group:apps/pcs/pcs-api:branches", GroupNode("Branches (1)", repo, listOf(GroupedJob(JobSummary("x", "u")))).key)
    }

    @Test
    fun presentsTeamsAndRepos() {
        val team = Team("pcs", "PCS", listOf(repo, repo), null)
        assertEquals(Presentation("PCS", "2 repos", "pcs\nNo Jenkins view", NodeIcon.Team, true), presentationOf(TeamNode(team), now))
        assertEquals("1 repo", presentationOf(TeamNode(team.copy(repos = listOf(repo))), now).description)
        assertEquals(Presentation("pcs-api", "", "hmcts/pcs-api", NodeIcon.Repo, true), presentationOf(RepoNode(repo), now))
        val red = presentationOf(RepoNode(repo, BuildStatus.FAILURE), now)
        assertEquals("master failure", red.description)
        assertEquals(NodeIcon.Status(StatusIcon.FAILED), red.icon)
    }

    @Test
    fun presentsJobsBuildsAndStages() {
        val job = JobSummary("master", "https://b/j/", lastBuild = build(result = "SUCCESS"))
        val jobRow = presentationOf(JobNode("master", repo, job), now)
        assertEquals("#7 success · 5m ago", jobRow.description)
        assertEquals("not built", presentationOf(JobNode("x", repo, JobSummary("x", "u")), now).description)
        assertEquals(NodeIcon.Status(StatusIcon.NOT_BUILT), presentationOf(JobNode("x", repo, JobSummary("x", "u")), now).icon)
        assertEquals(NodeIcon.Status(StatusIcon.RUNNING), presentationOf(JobNode("x", repo, JobSummary("x", "u", "blue_anime")), now).icon)

        val buildRow = presentationOf(BuildNode(target()), now)
        assertEquals("#7", buildRow.text)
        assertEquals("failure · 1m · 5m ago", buildRow.description)
        assertEquals("running · 5m ago", presentationOf(BuildNode(target(build = build(result = null, building = true))), now).description)

        val paused = presentationOf(StageNode(Stage(name = "Approve", status = "PAUSED_PENDING_INPUT", durationMillis = 90_000), target()), now)
        assertEquals("waiting for input · 1m", paused.description)
        assertFalse(paused.expandable)
        assertEquals(Presentation("none yet"), presentationOf(MessageNode("none yet", "k"), now))
    }

    @Test
    fun presentsGroups() {
        assertEquals(NodeIcon.Branches, presentationOf(GroupNode("Branches (1)", repo, listOf(GroupedJob(JobSummary("x", "u")))), now).icon)
        assertEquals(NodeIcon.PullRequests, presentationOf(GroupNode("Pull requests (1)", repo, listOf(GroupedJob(JobSummary("PR-1", "u"), 1))), now).icon)
    }

    private fun loader(vararg routes: Pair<String, String>): PipelineLoader {
        val transport = FakeTransport { call ->
            val route = routes.firstOrNull { it.first in call.url }
            if (route == null) HttpResult(404, "", call.url) else HttpResult(200, route.second, call.url)
        }
        return PipelineLoader(JenkinsClient("https://b", transport = transport), "https://b", listOf(repo), mapOf("pcs" to "PCS"))
    }

    @Test
    fun loadsTeamsWithTheMasterStatusOfEachRepo() {
        val views = """{"views":[{"name":"PCS","url":"v","jobs":[{"name":"master","url":"https://b/job/HMCTS_j_to_z/job/pcs-api/job/master/","color":"red"}]}]}"""
        val roots = loader("tree=views" to views).roots()
        val team = (roots.single() as TeamNode).team
        assertEquals("PCS", team.label)
        assertEquals(listOf(RepoNode(repo, BuildStatus.FAILURE)), loader("tree=views" to views).children(TeamNode(team)))
    }

    @Test
    fun loadsRepoJobsBranchesAndPrs() {
        val main = """{"jobs":[{"name":"master","url":"u/master"},{"name":"PR-3","url":"u/PR-3"},{"name":"PR-12","url":"u/PR-12"},{"name":"feature%2Fa","url":"u/f"}]}"""
        val nightly = """{"jobs":[{"name":"master","url":"u/nightly"}]}"""
        val rows = loader("HMCTS_j_to_z_Nightly" to nightly, "HMCTS_j_to_z/job/pcs-api/api" to main).children(RepoNode(repo))
        assertEquals(listOf("master", "Nightly master", "Branches (1)", "Pull requests (2)"), rows.map { presentationOf(it, now).text })
        val prs = loader().children(rows[3])
        assertEquals(listOf("PR-12", "PR-3"), prs.map { (it as JobNode).label })
        assertEquals(listOf(12, 3), prs.map { (it as JobNode).pr })
        assertEquals(listOf("feature/a"), loader().children(rows[2]).map { (it as JobNode).label })
    }

    @Test
    fun toleratesAMissingNightlyFolderButNotOtherFailures() {
        val main = """{"jobs":[{"name":"master","url":"u/master"}]}"""
        assertEquals(1, loader("HMCTS_j_to_z/job/pcs-api/api" to main).children(RepoNode(repo)).size)
        val none = loader("HMCTS_j_to_z/job/pcs-api/api" to """{"jobs":[]}""").children(RepoNode(repo))
        assertEquals(listOf(MessageNode(PipelineLoader.NO_JOB, "repo:apps/pcs/pcs-api")), none)
        val unreachable = PipelineLoader(JenkinsClient("https://b", transport = FakeTransport.offline("down")), "https://b", listOf(repo), emptyMap())
        assertEquals(JenkinsErrorKind.NETWORK, org.junit.jupiter.api.assertThrows<JenkinsError> { unreachable.children(RepoNode(repo)) }.kind)
    }

    @Test
    fun loadsBuildsAndStages() {
        val job = JobNode("PR-9", repo, JobSummary("PR-9", "https://b/job/F/job/pcs-api/job/PR-9/"), 9)
        val builds = loader("tree=builds" to """{"builds":[{"number":2,"result":"SUCCESS","url":"https://b/b/2/"}]}""").children(job)
        val node = builds.single() as BuildNode
        assertEquals(9, node.pr)
        assertEquals("PR-9", node.target.jobName)
        val stages = loader("wfapi" to """{"stages":[{"id":"1","name":"Build","status":"SUCCESS"}]}""").children(node)
        assertEquals(listOf("Build"), stages.map { (it as StageNode).stage.name })
        assertEquals(listOf(MessageNode("No builds yet", job.key)), loader("tree=builds" to "{}").children(job))
        assertEquals(emptyList<Node>(), loader().children(MessageNode("m", "k")))
    }
}
