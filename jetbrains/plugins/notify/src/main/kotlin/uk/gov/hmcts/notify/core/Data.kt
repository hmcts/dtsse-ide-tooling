package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

sealed interface PathSegment {
    data class Key(val name: String) : PathSegment

    data class Index(val position: Int) : PathSegment
}

/** Merges [incoming] over [base]: objects merge key by key, everything else (arrays included) is replaced. */
fun mergeData(base: JsonObject, incoming: JsonObject): JsonObject {
    val out = LinkedHashMap(base)
    for ((key, value) in incoming) {
        val existing = out[key]
        out[key] = if (existing is JsonObject && value is JsonObject) mergeData(existing, value) else value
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
 * Returns a copy of [data] with [path] set to [value]. A null value removes the key, and objects left empty by the
 * removal are removed too, so the data holds only what was supplied.
 */
fun setAt(data: JsonObject, path: List<PathSegment>, value: JsonElement?): JsonObject {
    val head = path.firstOrNull() ?: return data
    return setIn(data, head, path.drop(1), value) as? JsonObject ?: JsonObject(emptyMap())
}

private fun setIn(node: JsonElement?, head: PathSegment, rest: List<PathSegment>, value: JsonElement?): JsonElement? {
    if (head is PathSegment.Index) {
        val array = ArrayList<JsonElement>((node as? JsonArray).orEmpty())
        while (array.size < head.position) array.add(JsonObject(emptyMap()))
        val next = if (rest.isEmpty()) value else setIn(array.getOrNull(head.position), rest[0], rest.drop(1), value)
        val element = next ?: JsonObject(emptyMap())
        if (head.position < array.size) array[head.position] = element else array.add(element)
        return JsonArray(array)
    }
    val key = (head as PathSegment.Key).name
    val map = LinkedHashMap((node as? JsonObject).orEmpty())
    val next = if (rest.isEmpty()) value else setIn(map[key], rest[0], rest.drop(1), value)
    if (next == null || (next is JsonObject && next.isEmpty() && rest.isNotEmpty())) map.remove(key) else map[key] = next
    return JsonObject(map)
}

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()
