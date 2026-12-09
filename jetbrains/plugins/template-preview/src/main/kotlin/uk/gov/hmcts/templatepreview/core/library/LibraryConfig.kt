package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The setting's default, as the JSON the settings page edits. */
const val DEFAULT_LIBRARIES_JSON = "[\n  {\n    \"repo\": \"hmcts/rdo-docmosis\",\n    \"path\": \"Templates\"\n  }\n]"

data class LibraryConfig(
    /** Identifies the library across reloads: repo, ref and path together. */
    val id: String,
    val owner: String,
    val repo: String,
    /** Null means the repo's default branch. */
    val ref: String?,
    /** Folder prefix in the repo, without leading or trailing slashes; empty is the whole repo. */
    val path: String,
    val label: String,
)

data class ParsedLibraries(
    val libraries: List<LibraryConfig>,
    val errors: List<String>,
    /** Usable entries left out because they repeat an earlier one. */
    val warnings: List<String>,
)

private val OWNER = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")
private val REPO = Regex("[A-Za-z0-9._-]+")

fun normalisePath(value: String): String = value.split('/').filter { it != "" && it != "." }.joinToString("/")

private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

fun parseLibraries(raw: JsonElement?): ParsedLibraries {
    val libraries = ArrayList<LibraryConfig>()
    val errors = ArrayList<String>()
    val warnings = ArrayList<String>()
    if (raw == null || raw is JsonNull) return ParsedLibraries(libraries, errors, warnings)
    if (raw !is JsonArray) return ParsedLibraries(libraries, listOf("expected an array of libraries"), warnings)

    val seen = HashMap<String, Int>()
    raw.forEachIndexed { index, item ->
        val where = "entry ${index + 1}"
        if (item !is JsonObject) {
            errors.add("$where: expected an object with a \"repo\"")
            return@forEachIndexed
        }
        val parts = item["repo"]?.stringOrNull()?.trim()?.split('/') ?: emptyList()
        val owner = parts.getOrNull(0)
        val repo = parts.getOrNull(1)
        if (owner.isNullOrEmpty() || repo.isNullOrEmpty() || parts.size > 2 || !OWNER.matches(owner) || !REPO.matches(repo) || repo == "." || repo == "..") {
            errors.add("$where: \"repo\" must be \"owner/name\"")
            return@forEachIndexed
        }
        for (name in listOf("ref", "path", "label")) {
            val value = item[name]
            if (value != null && value.stringOrNull() == null) {
                errors.add("$where: \"$name\" must be a string")
                return@forEachIndexed
            }
        }
        val ref = item["ref"]?.stringOrNull()?.trim()?.ifEmpty { null }
        val folder = normalisePath(item["path"]?.stringOrNull() ?: "")
        if (".." in folder.split('/')) {
            errors.add("$where: \"path\" can't contain \"..\"")
            return@forEachIndexed
        }
        // GitHub matches owner and repo names case-insensitively; refs and paths are case-sensitive.
        val id = "${owner.lowercase()}/${repo.lowercase()}@${ref ?: ""}:$folder"
        val first = seen[id]
        if (first != null) {
            warnings.add("$where repeats entry $first (same repo, ref and path), so it is ignored")
            return@forEachIndexed
        }
        seen[id] = index + 1
        val label = item["label"]?.stringOrNull()?.trim()?.ifEmpty { null } ?: "$owner/$repo${if (folder.isNotEmpty()) "/$folder" else ""}"
        libraries.add(LibraryConfig(id, owner, repo, ref, folder, label))
    }
    return ParsedLibraries(libraries, errors, warnings)
}
