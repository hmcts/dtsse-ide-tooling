package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.gov.hmcts.docmosis.ArraySchema
import uk.gov.hmcts.docmosis.ObjectSchema
import uk.gov.hmcts.docmosis.ScalarKind
import uk.gov.hmcts.docmosis.ScalarSchema
import uk.gov.hmcts.docmosis.Schema

data class FieldIssue(val path: List<PathSegment>, val message: String) {
    fun toJson(): JsonObject =
        JsonObject(linkedMapOf("path" to JsonArray(path.map { it.toJson() }), "message" to JsonPrimitive(message)))
}

/** A stable key for a data path, used to look an input up by the path it edits. */
fun pathKey(path: List<PathSegment>): String = JsonArray(path.map { it.toJson() }).toString()

/** A data path in the form `schemaPaths` uses: row indexes become `[]`, as in `items[].name`. */
fun schemaPathOf(path: List<PathSegment>): String {
    val out = StringBuilder()
    for (segment in path) {
        when (segment) {
            is PathSegment.Index -> out.append("[]")
            is PathSegment.Key -> if (out.isEmpty()) out.append(segment.name) else out.append('.').append(segment.name)
        }
    }
    return out.toString()
}

/**
 * The problem with one value, or null when it is fine or can't be checked with certainty.
 * A date with no input format in the template isn't checked: the format Docmosis expects isn't known.
 */
fun validateValue(schema: Schema, value: JsonElement?): String? {
    if (schema !is ScalarSchema || schema.scalar != ScalarKind.DATE || isEmptyValue(value)) return null
    val format = schema.inputFormat
    if (format.isNullOrEmpty()) return null
    if (value !is JsonPrimitive || !value.isString) return "Expected a date written as $format."
    if (matchesDateFormat(value.content, format) != false) return null
    return "\"${value.content}\" isn't a date written as $format."
}

/** Every value in [data] that Docmosis is certain to reject. Empty values are fine: they render blank. */
fun validateData(schema: ObjectSchema, data: JsonObject): List<FieldIssue> {
    val issues = ArrayList<FieldIssue>()
    collect(schema, data, emptyList(), issues)
    return issues
}

private fun collect(schema: ObjectSchema, data: JsonObject, prefix: List<PathSegment>, issues: MutableList<FieldIssue>) {
    for ((name, child) in schema.properties) {
        val path = prefix + key(name)
        when (child) {
            is ObjectSchema -> collect(child, data, path, issues)
            is ArraySchema -> {
                val rows = getAt(data, path) as? JsonArray ?: continue
                rows.forEachIndexed { i, row -> if (row is JsonObject) collect(child.item, data, path + index(i), issues) }
            }
            is ScalarSchema -> validateValue(child, getAt(data, path))?.let { issues.add(FieldIssue(path, it)) }
        }
    }
}

/** The issues that stop a render: none in dev mode, where Docmosis writes errors into the document. */
fun renderBlockers(schema: ObjectSchema, data: JsonObject, dev: Boolean): List<FieldIssue> = if (dev) emptyList() else validateData(schema, data)
