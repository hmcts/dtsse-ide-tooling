package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.gov.hmcts.notify.tools.NotifyPreview
import uk.gov.hmcts.notify.tools.NotifyProduct
import uk.gov.hmcts.notify.tools.NotifyTemplate
import uk.gov.hmcts.notify.tools.TemplateType
import uk.gov.hmcts.notify.tools.asBoolean
import uk.gov.hmcts.notify.tools.asInt
import uk.gov.hmcts.notify.tools.asObject
import uk.gov.hmcts.notify.tools.asString
import uk.gov.hmcts.notify.tools.parseJson

data class TemplateSummary(val id: String, val name: String, val type: TemplateType)

data class EditorTemplate(val id: String, val name: String, val type: TemplateType, val version: Int, val subject: String, val body: String)

data class Draft(
    val subject: String,
    val body: String,
    /** The Notify version the draft was started from. */
    val baseVersion: Int,
)

data class PreviewContent(val subject: String?, val body: String, val html: String?)

fun editorTemplate(t: NotifyTemplate) = EditorTemplate(t.id, t.name, t.type, t.version, t.subject.orEmpty(), t.body)

fun previewContent(p: NotifyPreview) = PreviewContent(p.subject?.takeIf { it.isNotEmpty() }, p.body, p.html?.takeIf { it.isNotEmpty() })

private fun message(type: String, build: MutableMap<String, JsonElement>.() -> Unit = {}): String {
    val fields = LinkedHashMap<String, JsonElement>()
    fields["type"] = JsonPrimitive(type)
    fields.build()
    return JsonObject(fields).toString()
}

private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

/** The messages the side view's webview understands. */
object PickerMessages {
    fun init(products: List<NotifyProduct>, selected: String?) =
        message("init") {
            this["products"] =
                JsonArray(
                    products.map { p ->
                        JsonObject(
                            buildMap {
                                put("id", JsonPrimitive(p.id))
                                put("label", JsonPrimitive(p.label))
                                put("vault", JsonPrimitive(p.vault))
                                put("secret", JsonPrimitive(p.secret))
                                p.note?.takeIf { it.isNotEmpty() }?.let { put("note", JsonPrimitive(it)) }
                            },
                        )
                    },
                )
            if (selected != null) this["selected"] = JsonPrimitive(selected)
        }

    fun loading(product: String, message: String) =
        message("loading") {
            this["product"] = JsonPrimitive(product)
            this["message"] = JsonPrimitive(message)
        }

    fun templates(product: String, templates: List<TemplateSummary>, status: String) =
        message("templates") {
            this["product"] = JsonPrimitive(product)
            this["templates"] =
                JsonArray(
                    templates.map {
                        JsonObject(mapOf("id" to JsonPrimitive(it.id), "name" to JsonPrimitive(it.name), "type" to JsonPrimitive(it.type.wire)))
                    },
                )
            this["status"] = JsonPrimitive(status)
        }

    fun error(product: String, message: String) =
        message("error") {
            this["product"] = JsonPrimitive(product)
            this["message"] = JsonPrimitive(message)
        }

    fun status(message: String) = message("status") { this["message"] = JsonPrimitive(message) }
}

/** The messages the editor's webview understands. */
object EditorMessages {
    fun init(
        product: NotifyProduct,
        template: EditorTemplate,
        data: JsonObject,
        dataPath: String,
        draft: Draft?,
        staleDraft: Boolean,
    ) = message("init") {
        this["product"] = JsonObject(mapOf("id" to JsonPrimitive(product.id), "label" to JsonPrimitive(product.label)))
        this["template"] =
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive(template.id),
                    "name" to JsonPrimitive(template.name),
                    "type" to JsonPrimitive(template.type.wire),
                    "version" to JsonPrimitive(template.version),
                    "subject" to JsonPrimitive(template.subject),
                    "body" to JsonPrimitive(template.body),
                ),
            )
        this["data"] = data
        this["dataPath"] = JsonPrimitive(dataPath)
        if (draft != null) {
            this["draft"] =
                JsonObject(
                    mapOf(
                        "subject" to JsonPrimitive(draft.subject),
                        "body" to JsonPrimitive(draft.body),
                        "baseVersion" to JsonPrimitive(draft.baseVersion),
                    ),
                )
        }
        this["staleDraft"] = JsonPrimitive(staleDraft)
    }

    fun loading() = message("loading")

    fun loadError(message: String) = message("loadError") { this["message"] = JsonPrimitive(message) }

    fun data(data: JsonObject) = message("data") { this["data"] = data }

    fun previewing(seq: Int) = message("previewing") { this["seq"] = JsonPrimitive(seq) }

    fun preview(seq: Int, request: Int, preview: PreviewContent, missing: List<String>) =
        message("preview") {
            this["seq"] = JsonPrimitive(seq)
            this["request"] = JsonPrimitive(request)
            this["preview"] =
                JsonObject(
                    buildMap {
                        preview.subject?.let { put("subject", JsonPrimitive(it)) }
                        put("body", JsonPrimitive(preview.body))
                        preview.html?.let { put("html", JsonPrimitive(it)) }
                    },
                )
            this["missing"] = strings(missing)
        }

    fun previewError(seq: Int, request: Int, message: String) =
        message("previewError") {
            this["seq"] = JsonPrimitive(seq)
            this["request"] = JsonPrimitive(request)
            this["message"] = JsonPrimitive(message)
        }

    fun info(message: String) = message("info") { this["message"] = JsonPrimitive(message) }
}

sealed interface PickerToHost {
    data object Ready : PickerToHost

    data class SelectProduct(val product: String) : PickerToHost

    data object Refresh : PickerToHost

    data class OpenTemplate(val template: String) : PickerToHost
}

sealed interface EditorToHost {
    val type: String

    data object Ready : EditorToHost {
        override val type = "ready"
    }

    /** Load the template again after it failed to load. */
    data object Retry : EditorToHost {
        override val type = "retry"
    }

    /** [id] increases with every request, so the webview can tell which request a result answers. */
    data class Preview(val id: Int, val data: JsonObject) : EditorToHost {
        override val type = "preview"
    }

    data object CancelPreview : EditorToHost {
        override val type = "cancelPreview"
    }

    data class DataChanged(val data: JsonObject) : EditorToHost {
        override val type = "dataChanged"
    }

    data object LoadData : EditorToHost {
        override val type = "loadData"
    }

    data class SaveData(val data: JsonObject) : EditorToHost {
        override val type = "saveData"
    }

    data class SaveDraft(val subject: String, val body: String) : EditorToHost {
        override val type = "saveDraft"
    }

    data object DiscardDraft : EditorToHost {
        override val type = "discardDraft"
    }

    data class Copy(val what: String, val text: String) : EditorToHost {
        override val type = "copy"
    }

    data class ShowDiff(val subject: String, val body: String) : EditorToHost {
        override val type = "showDiff"
    }

    data object OpenInNotify : EditorToHost {
        override val type = "openInNotify"
    }
}

/** Null for a message that isn't one the side view sends. */
fun parsePickerMessage(json: String): PickerToHost? {
    val msg = parseJson(json).asObject() ?: return null
    return when (msg["type"].asString()) {
        "ready" -> PickerToHost.Ready
        "selectProduct" -> PickerToHost.SelectProduct(msg["product"].asString() ?: return null)
        "refresh" -> PickerToHost.Refresh
        "openTemplate" -> PickerToHost.OpenTemplate(msg["template"].asString() ?: return null)
        else -> null
    }
}

/** Null for a message that isn't one the editor sends. */
fun parseEditorMessage(json: String): EditorToHost? {
    val msg = parseJson(json).asObject() ?: return null
    return when (msg["type"].asString()) {
        "ready" -> EditorToHost.Ready
        "retry" -> EditorToHost.Retry
        "preview" -> EditorToHost.Preview(msg["id"].asInt() ?: return null, msg["data"].asObject() ?: return null)
        "cancelPreview" -> EditorToHost.CancelPreview
        "dataChanged" -> EditorToHost.DataChanged(msg["data"].asObject() ?: return null)
        "loadData" -> EditorToHost.LoadData
        "saveData" -> EditorToHost.SaveData(msg["data"].asObject() ?: return null)
        "saveDraft" -> EditorToHost.SaveDraft(msg["subject"].asString() ?: return null, msg["body"].asString() ?: return null)
        "discardDraft" -> EditorToHost.DiscardDraft
        "copy" -> EditorToHost.Copy(msg["what"].asString() ?: return null, msg["text"].asString() ?: return null)
        "showDiff" -> EditorToHost.ShowDiff(msg["subject"].asString() ?: return null, msg["body"].asString() ?: return null)
        "openInNotify" -> EditorToHost.OpenInNotify
        else -> null
    }
}

internal fun JsonElement?.flag(): Boolean = asBoolean() == true
