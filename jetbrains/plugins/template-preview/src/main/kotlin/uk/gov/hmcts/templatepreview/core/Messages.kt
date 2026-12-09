package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import uk.gov.hmcts.docmosis.ObjectSchema

private const val MESSAGE = "message"
private const val REQUEST = "request"
private const val TEMPLATE = "template"

data class TemplateInfo(val name: String, val schema: ObjectSchema, val warnings: List<String>) {
    fun toJson(): JsonObject =
        JsonObject(
            linkedMapOf(
                "name" to JsonPrimitive(name),
                "schema" to schema.toJson(),
                "warnings" to JsonArray(warnings.map(::JsonPrimitive)),
            ),
        )
}

data class RenderErrorField(val path: String, val reason: String)

/** The messages the host sends to the webview; the shapes are those of `extensions/template-preview/src/messages.ts`. */
object HostMessages {
    private fun message(type: String, vararg fields: Pair<String, JsonElement>): String =
        JsonObject(linkedMapOf<String, JsonElement>("type" to JsonPrimitive(type)).apply { putAll(fields) }).toString()

    fun init(template: TemplateInfo, data: JsonObject, dataPath: String, workerUri: String, dev: Boolean): String =
        message(
            "init",
            TEMPLATE to template.toJson(),
            "data" to data,
            "dataPath" to JsonPrimitive(dataPath),
            "workerUri" to JsonPrimitive(workerUri),
            "dev" to JsonPrimitive(dev),
        )

    fun template(template: TemplateInfo): String = message(TEMPLATE, TEMPLATE to template.toJson())

    fun data(data: JsonObject): String = message("data", "data" to data)

    fun rendering(seq: Int): String = message("rendering", "seq" to JsonPrimitive(seq))

    /**
     * JSON has no byte arrays, so the PDF travels as a binary string, one character per byte, which pdf.js
     * accepts wherever it accepts a Uint8Array.
     */
    fun pdf(seq: Int, request: Int, bytes: ByteArray): String =
        message(
            "pdf",
            "seq" to JsonPrimitive(seq),
            REQUEST to JsonPrimitive(request),
            "bytes" to JsonPrimitive(String(bytes, Charsets.ISO_8859_1)),
        )

    fun renderError(seq: Int, request: Int, message: String, fields: List<RenderErrorField>): String =
        message(
            "renderError",
            "seq" to JsonPrimitive(seq),
            REQUEST to JsonPrimitive(request),
            MESSAGE to JsonPrimitive(message),
            "fields" to
                JsonArray(
                    fields.map {
                        JsonObject(linkedMapOf("path" to JsonPrimitive(it.path), "reason" to JsonPrimitive(it.reason)))
                    },
                ),
        )

    fun invalid(request: Int, issues: List<FieldIssue>): String =
        message("invalid", REQUEST to JsonPrimitive(request), "issues" to JsonArray(issues.map { it.toJson() }))

    fun info(text: String): String = message("info", MESSAGE to JsonPrimitive(text))

    fun templateError(text: String): String = message("templateError", MESSAGE to JsonPrimitive(text))
}

/** The messages the webview sends to the host. */
sealed interface WebviewMessage {
    data object Ready : WebviewMessage

    /** [id] increases with every request, so the webview can tell which request a result answers. */
    data class Render(val id: Int, val data: JsonObject, val dev: Boolean) : WebviewMessage

    data object CancelRender : WebviewMessage

    data object LoadData : WebviewMessage

    data class SaveData(val data: JsonObject) : WebviewMessage

    data object OpenPdf : WebviewMessage

    companion object {
        /** Null for anything that isn't a message the webview sends. */
        fun parse(json: String): WebviewMessage? {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(json) as? JsonObject ?: return null
            val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return when (type) {
                "ready" -> Ready
                "render" -> {
                    val id = (obj["id"] as? JsonPrimitive)?.intOrNull ?: return null
                    val data = obj["data"] as? JsonObject ?: return null
                    Render(id, data, (obj["dev"] as? JsonPrimitive)?.booleanOrNull ?: false)
                }
                "cancelRender" -> CancelRender
                "loadData" -> LoadData
                "saveData" -> SaveData(obj["data"] as? JsonObject ?: return null)
                "openPdf" -> OpenPdf
                else -> null
            }
        }
    }
}
