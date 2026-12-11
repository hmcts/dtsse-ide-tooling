package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.get
import uk.gov.hmcts.ide.common.string

class GitHubTest {
    private val node = """
        {"number":5,"title":"T","url":"https://github.com/hmcts/pcs-api/pull/5","headRefName":"feat","headRefOid":"abc",
         "repository":{"nameWithOwner":"hmcts/pcs-api","name":"pcs-api"},
         "commits":{"nodes":[{"commit":{"statusCheckRollup":{"contexts":{"nodes":[
           {"context":"continuous-integration/jenkins/pr-head","state":"FAILURE","targetUrl":"https://b/job/x/1/"},{},null]}}}}]}}
    """.trimIndent()

    private fun search(vararg nodes: String) = """{"data":{"search":{"nodes":[${nodes.joinToString(",")}]}}}"""

    private fun failure(status: Int) = assertThrows(GitHubError::class.java) { searchMyOpenPrs("t", FakeTransport.status(status)) }

    @Test
    fun mapsSearchResultsAndSendsTheQuery() {
        val transport = FakeTransport.json(
            search(node, "null", "{}", node.replace("\"headRefOid\":\"abc\",", ""), node.replace("\"number\":5,", "")),
        )
        val prs = searchMyOpenPrs("tok", transport, "hmcts")
        assertEquals(
            listOf(
                OpenPr(
                    "hmcts/pcs-api", "pcs-api", 5, "T", "https://github.com/hmcts/pcs-api/pull/5", "abc", "feat",
                    listOf(PrStatus("continuous-integration/jenkins/pr-head", PrState.FAILURE, "https://b/job/x/1/")),
                ),
            ),
            prs,
        )
        val call = transport.calls.single()
        assertEquals("https://api.github.com/graphql", call.url)
        assertEquals("POST", call.method)
        assertEquals("is:pr is:open author:@me org:hmcts", JsonTree.parse(call.body!!)["variables"]["q"].string())
        assertEquals("Bearer tok", call.headers["Authorization"])
    }

    @Test
    fun copesWithPrsThatHaveNoStatusesOrOptionalFields() {
        val prs = searchMyOpenPrs(
            "t",
            FakeTransport.json("""{"data":{"search":{"nodes":[{"number":1,"headRefOid":"x","repository":{"nameWithOwner":"o/r","name":"r"}}]}}}"""),
        )
        assertEquals(OpenPr("o/r", "r", 1, "", "", "x", "", emptyList()), prs[0])
        assertEquals(emptyList<OpenPr>(), searchMyOpenPrs("t", FakeTransport.json("""{"data":{}}""")))
    }

    @Test
    fun ignoresStatusesWithAnUnknownState() {
        val unknown = node.replace("\"FAILURE\"", "\"WEIRD\"")
        assertEquals(emptyList<PrStatus>(), searchMyOpenPrs("t", FakeTransport.json(search(unknown)))[0].statuses)
    }

    @Test
    fun reportsFailuresByKind() {
        assertEquals(GitHubErrorKind.AUTH, failure(401).kind)
        assertEquals(GitHubErrorKind.AUTH, failure(403).kind)
        assertEquals(GitHubErrorKind.HTTP, failure(500).kind)
        val noData = assertThrows(GitHubError::class.java) { searchMyOpenPrs("t", FakeTransport.json("""{"errors":[]}""")) }
        assertEquals(GitHubErrorKind.HTTP, noData.kind)
        val down = assertThrows(GitHubError::class.java) { searchMyOpenPrs("t", FakeTransport.offline("offline")) }
        assertEquals(GitHubErrorKind.NETWORK, down.kind)
    }
}
