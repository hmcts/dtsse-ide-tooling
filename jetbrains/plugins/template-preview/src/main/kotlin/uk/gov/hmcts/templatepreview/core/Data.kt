package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One step of a path into the form data: an object key or an array index. */
sealed interface PathSegment {
    data class Key(val name: String) : PathSegment

    data class Index(val position: Int) : PathSegment

    fun toJson(): JsonElement =
        when (this) {
            is Key -> JsonPrimitive(name)
            is Index -> JsonPrimitive(position)
        }
}

fun key(name: String): PathSegment = PathSegment.Key(name)

fun index(position: Int): PathSegment = PathSegment.Index(position)

fun getAt(data: JsonElement?, path: List<PathSegment>): JsonElement? {
    var current = data
    for (segment in path) {
        current =
            when (segment) {
                is PathSegment.Index -> (current as? JsonArray)?.getOrNull(segment.position)
                is PathSegment.Key -> (current as? JsonObject)?.get(segment.name)
            }
    }
    return current
}

/** True for a value the form treats as absent: missing, null or an empty string. */
fun isEmptyValue(value: JsonElement?): Boolean =
    value == null || value is JsonNull || (value is JsonPrimitive && value.isString && value.content.isEmpty())
