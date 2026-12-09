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

/** Merges [incoming] over [base]: objects merge key by key, everything else (arrays included) is replaced. */
fun mergeData(base: JsonObject, incoming: JsonObject): JsonObject {
    val out = LinkedHashMap<String, JsonElement>(base)
    for ((name, value) in incoming) {
        val existing = out[name]
        out[name] = if (existing is JsonObject && value is JsonObject) mergeData(existing, value) else value
    }
    return JsonObject(out)
}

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

/**
 * Returns a copy of [data] with [path] set to [value]. A null value removes the key, and objects left empty by
 * the removal are removed too, so the data holds only what was supplied.
 */
fun setAt(data: JsonObject, path: List<PathSegment>, value: JsonElement?): JsonObject {
    val head = path.firstOrNull() ?: return data
    return setIn(data, head, path.drop(1), value) as? JsonObject ?: JsonObject(emptyMap())
}

private fun setIn(node: JsonElement?, head: PathSegment, rest: List<PathSegment>, value: JsonElement?): JsonElement? {
    if (head is PathSegment.Index) {
        val array = ArrayList<JsonElement>((node as? JsonArray) ?: emptyList())
        while (array.size <= head.position) array.add(JsonObject(emptyMap()))
        val next = if (rest.isEmpty()) value else setIn(array[head.position], rest[0], rest.drop(1), value)
        array[head.position] = next ?: JsonObject(emptyMap())
        return JsonArray(array)
    }
    val name = (head as PathSegment.Key).name
    val map = LinkedHashMap<String, JsonElement>((node as? JsonObject) ?: emptyMap())
    val next = if (rest.isEmpty()) value else setIn(map[name], rest[0], rest.drop(1), value)
    if (next == null || (next is JsonObject && next.isEmpty() && rest.isNotEmpty())) map.remove(name) else map[name] = next
    return JsonObject(map)
}

/** True for a value the form treats as absent: missing, null or an empty string. */
fun isEmptyValue(value: JsonElement?): Boolean =
    value == null || value is JsonNull || (value is JsonPrimitive && value.isString && value.content.isEmpty())
