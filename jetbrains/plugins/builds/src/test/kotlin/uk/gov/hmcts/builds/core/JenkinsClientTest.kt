package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import uk.gov.hmcts.ide.common.HttpResult

class JenkinsClientTest {
    private fun client(transport: FakeTransport, auth: Boolean = true) =
        if (auth) JenkinsClient("https://j/", "u", "t", transport) else JenkinsClient("https://j/", transport = transport)

    private fun errorOf(block: () -> Unit) = assertThrows(JenkinsError::class.java, block)

    @Test
    fun sendsBasicAuthAndTheRightUrls() {
        val transport = FakeTransport.json(
            """{"views":[{"name":"PCS","url":"v","jobs":[{"name":"j","url":"ju","color":"blue"}]},{"name":"Empty","url":"e"}]}""",
        )
        assertEquals(
            listOf(
                JenkinsViewWithJobs("PCS", "v", listOf(JenkinsViewJob("j", "ju", "blue"))),
                JenkinsViewWithJobs("Empty", "e", emptyList()),
            ),
            client(transport).listViewsWithJobs(),
        )
        val call = transport.calls.single()
        assertEquals("https://j/api/json?tree=views[name,url,jobs[name,url,color]]", call.url)
        assertEquals("Basic dTp0", call.headers["Authorization"])
        assertEquals("application/json", call.headers["Accept"])
    }

    @Test
    fun omitsAuthWithoutCredentials() {
        val transport = FakeTransport.json("{}")
        assertEquals(emptyList<JenkinsViewWithJobs>(), client(transport, auth = false).listViewsWithJobs())
        assertNull(transport.calls[0].headers["Authorization"])
    }

    @Test
    fun readsViewsJobsBuildsAndStages() {
        val seen = ArrayList<String>()
        val transport = FakeTransport { call ->
            seen.add(call.url)
            val body = when {
                "tree=jobs" in call.url -> """{"jobs":[{"name":"master","url":"m"}]}"""
                "tree=builds" in call.url -> """{"builds":[{"number":1,"url":"b"}]}"""
                "tree=lastBuild" in call.url -> """{"lastBuild":null}"""
                "wfapi" in call.url -> """{"stages":[{"name":"Build","status":"SUCCESS"}]}"""
                else -> """{"number":5,"url":"b5"}"""
            }
            HttpResult(200, body, call.url)
        }
        val c = client(transport)
        assertEquals(listOf(JobSummary("master", "m")), c.listJobs("https://j/job/F/job/r"))
        assertEquals(1, c.getJob("https://j/job/F/job/r/job/master/", 5).builds.size)
        assertNull(c.getLastBuild("https://j/job/x/"))
        assertEquals("Build", c.getStages("https://j/job/x/1/")[0].name)
        assertEquals(5, c.getBuild("https://j/job/x/1").number)
        assertEquals(
            "https://j/job/F/job/r/api/json?tree=jobs[name,url,color,lastBuild[number,result,building,timestamp,duration,url]]",
            seen[0],
        )
        assertTrue("{0,5}" in seen[1])
    }

    @Test
    fun readsBuildFields() {
        val build = client(
            FakeTransport.json("""{"lastBuild":{"number":7,"result":"FAILURE","building":false,"timestamp":1700000000000,"duration":61000,"url":"https://j/job/x/7/"}}"""),
        ).getLastBuild("u")
        assertEquals(BuildSummary(7, "FAILURE", false, 1700000000000, 61000, "https://j/job/x/7/"), build)
    }

    @Test
    fun defaultsEmptyCollections() {
        val c = client(FakeTransport.json("{}"))
        assertEquals(emptyList<JobSummary>(), c.listJobs("u"))
        assertEquals(emptyList<BuildSummary>(), c.getJob("u").builds)
        assertNull(c.getLastBuild("u"))
        assertEquals(emptyList<Stage>(), c.getStages("u"))
    }

    @Test
    fun readsTheBuiltRevision() {
        val c = client(
            FakeTransport.json("""{"actions":[{},{"lastBuiltRevision":{"SHA1":"abc","branch":[{"name":"refs/remotes/origin/feat/x"}]}}]}"""),
        )
        assertEquals(BuildRevision("abc", "feat/x"), c.getRevision("b"))
        assertEquals(BuildRevision(), client(FakeTransport.json("""{"actions":[{"lastBuiltRevision":{}}]}""")).getRevision("b"))
        assertEquals(BuildRevision(), client(FakeTransport.json("{}")).getRevision("b"))
    }

    @ParameterizedTest(name = "maps HTTP {0} to {1}")
    @CsvSource("401,AUTH", "403,AUTH", "404,NOT_FOUND", "500,HTTP")
    fun mapsHttpStatuses(status: Int, kind: JenkinsErrorKind) {
        val error = errorOf { client(FakeTransport.status(status)).listViewsWithJobs() }
        assertEquals(kind, error.kind)
        assertEquals(status, error.status)
    }

    @Test
    fun mapsTransportFailuresToNetworkErrors() {
        val error = errorOf { client(FakeTransport.offline("getaddrinfo ENOTFOUND")).listViewsWithJobs() }
        assertEquals(JenkinsErrorKind.NETWORK, error.kind)
        assertTrue("ENOTFOUND" in error.message!!)
    }

    @Test
    fun treatsARedirectToTheLoginPageAsAnAuthProblem() {
        val error = errorOf { client(FakeTransport.json("<html>", url = "https://j/login?from=%2F")).listViewsWithJobs() }
        assertEquals(JenkinsErrorKind.AUTH, error.kind)
    }

    @Test
    fun reportsOtherNonJsonResponsesAsAnHttpProblem() {
        val error = errorOf { client(FakeTransport.json("<html>")).listViewsWithJobs() }
        assertEquals(JenkinsErrorKind.HTTP, error.kind)
    }

    @Test
    fun findsFailedAndPausedStages() {
        val stages = listOf(Stage(name = "a", status = "SUCCESS"), Stage(name = "b", status = "FAILED"), Stage(name = "c", status = "PAUSED_PENDING_INPUT"))
        assertEquals("b", firstFailedStage(stages)?.name)
        assertEquals("c", pausedStage(stages)?.name)
        assertNull(firstFailedStage(emptyList()))
    }
}
