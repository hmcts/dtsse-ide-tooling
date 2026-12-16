package uk.gov.hmcts.builds.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import uk.gov.hmcts.ide.common.HttpCall
import uk.gov.hmcts.ide.common.HttpTransport
import uk.gov.hmcts.ide.common.JdkHttpTransport
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.get
import uk.gov.hmcts.ide.common.int
import uk.gov.hmcts.ide.common.items
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.ide.common.string
import java.io.IOException

enum class PrState { PENDING, SUCCESS, FAILURE, ERROR, EXPECTED }

data class PrStatus(val context: String, val state: PrState, val targetUrl: String? = null)

data class OpenPr(
    val slug: String,
    val repo: String,
    val number: Int,
    val title: String,
    val url: String,
    val headSha: String,
    val headRef: String,
    val statuses: List<PrStatus>,
)

enum class GitHubErrorKind { AUTH, NETWORK, HTTP }

class GitHubError(val kind: GitHubErrorKind, message: String) : Exception(message)

private const val QUERY = """query(${'$'}q: String!) {
  search(query: ${'$'}q, type: ISSUE, first: 50) {
    nodes {
      ... on PullRequest {
        number
        title
        url
        headRefName
        headRefOid
        repository { nameWithOwner name }
        commits(last: 1) {
          nodes { commit { statusCheckRollup { contexts(first: 50) { nodes { ... on StatusContext { context state targetUrl } } } } } }
        }
      }
    }
  }
}"""

fun searchMyOpenPrs(token: String, transport: HttpTransport = JdkHttpTransport, org: String = "hmcts"): List<OpenPr> {
    val body =
        buildJsonObject {
            put("query", QUERY)
            put("variables", buildJsonObject { put("q", "is:pr is:open author:@me org:$org") })
        }.toString()
    val response =
        try {
            transport.send(
                HttpCall(
                    url = "https://api.github.com/graphql",
                    method = "POST",
                    headers = mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
                    body = body,
                    timeoutMs = 20_000,
                ),
            )
        } catch (e: IOException) {
            throw GitHubError(GitHubErrorKind.NETWORK, "Can't reach GitHub: ${e.message}")
        }
    if (response.status == 401 || response.status == 403) {
        throw GitHubError(GitHubErrorKind.AUTH, "GitHub rejected the token (${response.status})")
    }
    if (response.status !in 200..299) throw GitHubError(GitHubErrorKind.HTTP, "GitHub returned ${response.status}")
    val data = JsonTree.parse(response.body)["data"].obj() ?: throw GitHubError(GitHubErrorKind.HTTP, "GitHub returned no data")

    return data["search"]["nodes"].items().mapNotNull { node ->
        val repository = node["repository"]
        val slug = repository["nameWithOwner"].string()
        val name = repository["name"].string()
        val number = node["number"].int()
        val headSha = node["headRefOid"].string()
        if (slug == null || name == null || number == null || headSha == null) return@mapNotNull null
        val contexts = node["commits"]["nodes"].items().firstOrNull()["commit"]["statusCheckRollup"]["contexts"]["nodes"]
        OpenPr(
            slug = slug,
            repo = name,
            number = number,
            title = node["title"].string() ?: "",
            url = node["url"].string() ?: "",
            headSha = headSha,
            headRef = node["headRefName"].string() ?: "",
            statuses =
                contexts.items().mapNotNull { context ->
                    val contextName = context["context"].string()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val state = context["state"].string()?.let { runCatching { PrState.valueOf(it) }.getOrNull() } ?: return@mapNotNull null
                    PrStatus(contextName, state, context["targetUrl"].string())
                },
        )
    }
}
