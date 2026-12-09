package uk.gov.hmcts.builds.core

import kotlinx.serialization.json.JsonElement
import uk.gov.hmcts.ide.common.HttpCall
import uk.gov.hmcts.ide.common.HttpResult
import uk.gov.hmcts.ide.common.HttpTransport
import uk.gov.hmcts.ide.common.JdkHttpTransport
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.basicAuth
import uk.gov.hmcts.ide.common.bool
import uk.gov.hmcts.ide.common.get
import uk.gov.hmcts.ide.common.int
import uk.gov.hmcts.ide.common.items
import uk.gov.hmcts.ide.common.long
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.ide.common.string
import java.io.IOException

enum class JenkinsErrorKind { AUTH, NOT_FOUND, NETWORK, HTTP }

class JenkinsError(val kind: JenkinsErrorKind, message: String, val status: Int? = null) : Exception(message)

data class BuildSummary(
    val number: Int,
    val result: String? = null,
    val building: Boolean? = null,
    val timestamp: Long? = null,
    val duration: Long? = null,
    val url: String,
)

data class JobSummary(
    val name: String,
    val url: String,
    val color: String? = null,
    val lastBuild: BuildSummary? = null,
)

data class JobDetail(val builds: List<BuildSummary>)

data class Stage(
    val id: String? = null,
    val name: String,
    val status: String,
    val durationMillis: Long? = null,
)

data class JenkinsViewJob(val name: String, val url: String, val color: String? = null)

data class JenkinsViewWithJobs(
    override val name: String,
    override val url: String,
    val jobs: List<JenkinsViewJob>,
) : JenkinsView

data class BuildRevision(val commit: String? = null, val branch: String? = null)

private const val BUILD_FIELDS = "number,result,building,timestamp,duration,url"
private val ORIGIN_PREFIX = Regex("^(?:refs/remotes/)?origin/")
private val LOGIN_URL = Regex("/login|securityRealm", RegexOption.IGNORE_CASE)

private fun JsonElement?.toBuild(): BuildSummary? {
    if (this == null || this.string() != null) return null
    return BuildSummary(
        number = this["number"].int() ?: return null,
        result = this["result"].string(),
        building = this["building"].bool(),
        timestamp = this["timestamp"].long(),
        duration = this["duration"].long(),
        url = this["url"].string() ?: "",
    )
}

class JenkinsClient(
    baseUrl: String,
    username: String? = null,
    token: String? = null,
    private val transport: HttpTransport = JdkHttpTransport,
    private val timeoutMs: Long = 15_000,
) {
    private val base = baseUrl.trimEnd('/')
    private val auth: String? = if (!username.isNullOrEmpty() && !token.isNullOrEmpty()) basicAuth(username, token) else null

    private fun request(url: String): HttpResult {
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        auth?.let { headers["Authorization"] = it }
        val response =
            try {
                transport.send(HttpCall(url = url, headers = headers, timeoutMs = timeoutMs))
            } catch (e: IOException) {
                throw JenkinsError(JenkinsErrorKind.NETWORK, "Can't reach Jenkins: ${e.message}")
            }
        when {
            response.status == 401 || response.status == 403 ->
                throw JenkinsError(JenkinsErrorKind.AUTH, "Jenkins rejected the credentials (${response.status})", response.status)
            response.status == 404 -> throw JenkinsError(JenkinsErrorKind.NOT_FOUND, "Not found: $url", 404)
            response.status !in 200..299 -> throw JenkinsError(JenkinsErrorKind.HTTP, "Jenkins returned ${response.status}", response.status)
        }
        return response
    }

    private fun json(url: String): JsonElement {
        val response = request(url)
        return JsonTree.parse(response.body)
            ?: if (LOGIN_URL.containsMatchIn(response.url)) {
                throw JenkinsError(JenkinsErrorKind.AUTH, "Jenkins redirected to its login page; the credentials may be missing")
            } else {
                throw JenkinsError(JenkinsErrorKind.HTTP, "Jenkins returned a response that was not JSON", response.status)
            }
    }

    private fun abs(url: String) = "${url.trimEnd('/')}/"

    fun listViewsWithJobs(): List<JenkinsViewWithJobs> =
        json("$base/api/json?tree=views[name,url,jobs[name,url,color]]")["views"].items().map { view ->
            JenkinsViewWithJobs(
                name = view["name"].string() ?: "",
                url = view["url"].string() ?: "",
                jobs = view["jobs"].items().map { JenkinsViewJob(it["name"].string() ?: "", it["url"].string() ?: "", it["color"].string()) },
            )
        }

    fun listJobs(folderUrl: String): List<JobSummary> {
        val tree = "jobs[name,url,color,lastBuild[$BUILD_FIELDS]]"
        return json("${abs(folderUrl)}api/json?tree=$tree")["jobs"].items().map { job ->
            JobSummary(
                name = job["name"].string() ?: "",
                url = job["url"].string() ?: "",
                color = job["color"].string(),
                lastBuild = job["lastBuild"].toBuild(),
            )
        }
    }

    fun getJob(jobUrl: String, limit: Int = 10): JobDetail =
        JobDetail(
            json("${abs(jobUrl)}api/json?tree=builds[$BUILD_FIELDS]{0,$limit}")["builds"].items().mapNotNull { it.toBuild() },
        )

    fun getLastBuild(jobUrl: String): BuildSummary? =
        json("${abs(jobUrl)}api/json?tree=lastBuild[$BUILD_FIELDS]")["lastBuild"].toBuild()

    fun getBuild(buildUrl: String): BuildSummary =
        json("${abs(buildUrl)}api/json?tree=$BUILD_FIELDS").toBuild()
            ?: throw JenkinsError(JenkinsErrorKind.HTTP, "Jenkins returned an unexpected build")

    fun getStages(buildUrl: String): List<Stage> =
        json("${abs(buildUrl)}wfapi/describe")["stages"].items().map { stage ->
            Stage(
                id = stage["id"].string(),
                name = stage["name"].string() ?: "",
                status = stage["status"].string() ?: "",
                durationMillis = stage["durationMillis"].long(),
            )
        }

    fun getRevision(buildUrl: String): BuildRevision {
        val data = json("${abs(buildUrl)}api/json?tree=actions[lastBuiltRevision[SHA1,branch[name]]]")
        val revision = data["actions"].items().map { it["lastBuiltRevision"] }.firstOrNull { it.obj() != null }
        val commit = revision["SHA1"].string()?.takeIf { it.isNotEmpty() }
        val branch = revision["branch"].items().firstOrNull()["name"].string()?.takeIf { it.isNotEmpty() }
        return BuildRevision(commit, branch?.replace(ORIGIN_PREFIX, ""))
    }
}

fun firstFailedStage(stages: List<Stage>): Stage? = stages.find { it.status == "FAILED" }

fun pausedStage(stages: List<Stage>): Stage? = stages.find { it.status == "PAUSED_PENDING_INPUT" }
