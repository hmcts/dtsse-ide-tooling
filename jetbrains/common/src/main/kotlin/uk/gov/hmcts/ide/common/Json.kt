package uk.gov.hmcts.ide.common

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Lenient tree access to JSON: a missing or mistyped member reads as null instead of throwing. */
object JsonTree {
    /** Null for anything that is not strict JSON. The parser alone reads bare words such as `<html>` as literals. */
    fun parse(text: String): JsonElement? {
        val element =
            try {
                Json.parseToJsonElement(text)
            } catch (_: Exception) {
                return null
            }
        return if (element is JsonPrimitive && !strictPrimitive(element, text)) null else element
    }

    private fun strictPrimitive(primitive: JsonPrimitive, text: String): Boolean =
        if (primitive.isString) {
            text.trimStart().startsWith("\"")
        } else {
            primitive is JsonNull || primitive.content == "true" || primitive.content == "false" || primitive.content.toDoubleOrNull() != null
        }
}

fun JsonElement?.obj(): JsonObject? = this as? JsonObject

fun JsonElement?.array(): JsonArray? = this as? JsonArray

private fun JsonElement?.primitive(): JsonPrimitive? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }

fun JsonElement?.string(): String? = primitive()?.takeIf { it.isString }?.content

fun JsonElement?.int(): Int? = primitive()?.takeIf { !it.isString }?.intOrNull

fun JsonElement?.long(): Long? = primitive()?.takeIf { !it.isString }?.longOrNull

fun JsonElement?.bool(): Boolean? = primitive()?.takeIf { !it.isString }?.booleanOrNull

operator fun JsonElement?.get(key: String): JsonElement? = obj()?.get(key)

fun JsonElement?.items(): List<JsonElement> = array() ?: emptyList()

fun jsonString(value: String): String = JsonPrimitive(value).toString()
