package uk.gov.hmcts.builds.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

const val DEFAULT_JENKINS_URL = "https://build.hmcts.net"

fun folderFor(repoName: String, nightly: Boolean = false): String {
    val first = repoName.firstOrNull()?.lowercaseChar() ?: 'a'
    val folder =
        when {
            first in 'd'..'i' -> "HMCTS_d_to_i"
            first in 'j'..'z' -> "HMCTS_j_to_z"
            else -> "HMCTS_a_to_c"
        }
    return if (nightly) "${folder}_Nightly" else folder
}

private fun trimBase(base: String) = base.trimEnd('/')

/** `encodeURIComponent` leaves `!'()*~` alone, so it is not the same as form encoding. */
private fun encodeComponent(text: String): String =
    URLEncoder.encode(text, Charsets.UTF_8)
        .replace("+", "%20")
        .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

fun repoJobUrl(base: String, repoName: String, nightly: Boolean = false): String =
    "${trimBase(base)}/job/${folderFor(repoName, nightly)}/job/${encodeComponent(repoName)}/"

/** [name] is a job name as Jenkins reports it, so already URL-encoded for branches. */
fun childJobUrl(repoJob: String, name: String): String = "${repoJob.trimEnd('/')}/job/$name/"

fun decodeJobName(name: String): String =
    try {
        URLDecoder.decode(name.replace("+", "%2B"), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        name
    }

private val PR_JOB = Regex("""^PR-(\d+)$""")

fun prNumberOf(jobName: String): Int? = PR_JOB.find(jobName)?.groupValues?.get(1)?.toIntOrNull()

data class ParsedBuildUrl(
    /** Job URL with a trailing slash. */
    val jobUrl: String,
    val number: Int,
    /** Build URL with a trailing slash. */
    val buildUrl: String,
    val repo: String? = null,
    val jobName: String? = null,
)

private val BUILD_PATH = Regex("""^(/(?:job/[^/]+/)+?)(\d+)(?:/.*)?$""")
private val JOB_SEGMENT = Regex("""job/([^/]+)/""")

fun parseBuildUrl(url: String): ParsedBuildUrl? {
    val parsed =
        try {
            URI(url.replace(" ", "%20"))
        } catch (_: Exception) {
            return null
        }
    val scheme = parsed.scheme ?: return null
    val authority = parsed.rawAuthority ?: return null
    val origin = "$scheme://$authority"
    val match = BUILD_PATH.find(parsed.rawPath ?: return null) ?: return null
    val jobPath = match.groupValues[1]
    val number = match.groupValues[2].toInt()
    val names = JOB_SEGMENT.findAll(jobPath).map { it.groupValues[1] }.toList()
    val hasRepo = names.size >= 3
    return ParsedBuildUrl(
        jobUrl = "$origin$jobPath",
        number = number,
        buildUrl = "$origin$jobPath$number/",
        repo = if (hasRepo) decodeJobName(names[1]) else null,
        jobName = if (hasRepo) decodeJobName(names[2]) else null,
    )
}
