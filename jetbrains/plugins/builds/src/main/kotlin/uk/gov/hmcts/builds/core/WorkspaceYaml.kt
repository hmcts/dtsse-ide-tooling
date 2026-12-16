package uk.gov.hmcts.builds.core

import org.yaml.snakeyaml.Yaml

data class RepoEntry(
    /** Clone path relative to the workspace root, such as `apps/pcs/pcs-api`. */
    val path: String,
    /** GitHub repository name, which is also the Jenkins job name. */
    val name: String,
    /** `owner/name`. */
    val slug: String,
    /** Product under `apps/`, or null for `libs/` and `platops/`. */
    val product: String? = null,
    val ref: String? = null,
)

private val SLUG = Regex("""^(?:(?:https?://|git@)github\.com[/:])?([^/\s]+/[^/\s]+?)(?:\.git)?/?$""")

private fun slugOf(url: String): String? = SLUG.find(url.trim())?.groupValues?.get(1)

fun parseWorkspaceYaml(text: String): List<RepoEntry> {
    val doc: Any? =
        try {
            Yaml().load<Any?>(text)
        } catch (_: Exception) {
            return emptyList()
        }
    val repos = (doc as? Map<*, *>)?.get("repos") as? Map<*, *> ?: return emptyList()

    val entries = ArrayList<RepoEntry>()
    for ((key, value) in repos) {
        val path = key.toString()
        val url = if (value is String) value else (value as? Map<*, *>)?.get("url")
        val slug = (url as? String)?.let(::slugOf) ?: continue
        val segments = path.split('/')
        entries.add(
            RepoEntry(
                path = path,
                name = slug.substringAfter('/'),
                slug = slug,
                product = if (segments[0] == "apps" && segments.size >= 3) segments[1] else null,
                ref = (value as? Map<*, *>)?.get("ref") as? String,
            ),
        )
    }
    return entries
}
