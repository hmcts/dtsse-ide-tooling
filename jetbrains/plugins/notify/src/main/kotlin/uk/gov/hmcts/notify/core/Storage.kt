package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.int
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.ide.common.string
import uk.gov.hmcts.notify.tools.SAFE_NAME
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Shared with the HMCTS Template Preview extension, so saved data and drafts survive the move. */
const val SIDECAR_FOLDER = ".hmcts-template-preview"

/** `JSON.stringify(value, null, 2)`: two-space indent, and empty objects and arrays on one line. */
fun prettyJson(value: JsonElement, indent: String = ""): String =
    when (value) {
        is JsonObject ->
            if (value.isEmpty()) {
                "{}"
            } else {
                val inner = "$indent  "
                value.entries.joinToString(",\n", "{\n", "\n$indent}") { (key, v) -> "$inner${JsonPrimitive(key)}: ${prettyJson(v, inner)}" }
            }
        is JsonArray ->
            if (value.isEmpty()) {
                "[]"
            } else {
                val inner = "$indent  "
                value.joinToString(",\n", "[\n", "\n$indent]") { "$inner${prettyJson(it, inner)}" }
            }
        is JsonNull -> "null"
        is JsonPrimitive -> value.toString()
    }

/** The JSON object in [file], or null when there is no file or it holds something else. Throws when it can't be read. */
fun readSidecar(file: Path): JsonObject? {
    if (!Files.exists(file)) return null
    val parsed = JsonTree.parse(Files.readString(file)) ?: throw IOException("it isn't valid JSON")
    return parsed.obj()
}

/** Writes [data] to [file], creating the sidecar folder with a `*` .gitignore so saved data is never committed. */
fun writeSidecar(root: Path, file: Path, data: JsonObject) {
    Files.createDirectories(file.parent)
    try {
        Files.writeString(root.resolve(SIDECAR_FOLDER).resolve(".gitignore"), "*\n", StandardOpenOption.CREATE_NEW)
    } catch (_: FileAlreadyExistsException) {
        // The sidecar already has its .gitignore.
    }
    Files.writeString(file, prettyJson(data) + "\n")
}

/** A template's saved data and draft, in `.hmcts-template-preview/notify/<product>/<template id>/`. */
class NotifyStorage(val root: Path, product: String, template: String) {
    val dataFile: Path
    val draftFile: Path

    init {
        require(SAFE_NAME.matches(product) && SAFE_NAME.matches(template)) { "Unexpected product or template id: $product/$template" }
        val folder = root.resolve(SIDECAR_FOLDER).resolve("notify").resolve(product).resolve(template)
        dataFile = folder.resolve("default.json")
        draftFile = folder.resolve("draft.json")
    }

    fun readData(): JsonObject? = readSidecar(dataFile)

    fun writeData(data: JsonObject) = writeSidecar(root, dataFile, data)

    fun readDraft(): Draft? {
        val saved = readSidecar(draftFile) ?: return null
        val body = saved["body"].string() ?: return null
        val baseVersion = saved["baseVersion"].int() ?: return null
        return Draft(saved["subject"].string().orEmpty(), body, baseVersion)
    }

    fun writeDraft(draft: Draft) {
        val fields = LinkedHashMap<String, JsonElement>()
        fields["subject"] = JsonPrimitive(draft.subject)
        fields["body"] = JsonPrimitive(draft.body)
        fields["baseVersion"] = JsonPrimitive(draft.baseVersion)
        writeSidecar(root, draftFile, JsonObject(fields))
    }

    fun deleteDraft() {
        Files.deleteIfExists(draftFile)
    }

    fun relative(file: Path): String = root.relativize(file).toString()
}
