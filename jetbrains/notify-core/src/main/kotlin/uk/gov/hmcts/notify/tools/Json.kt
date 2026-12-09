package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import kotlin.math.abs

private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

/**
 * Null for anything that is not strict JSON. The parser alone reads bare words such as `<html>` as literals.
 */
fun parseJson(text: String): JsonElement? {
    val element =
        try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
    if (element !is JsonPrimitive || element is JsonNull) return element
    if (element.isString) return element.takeIf { text.trimStart().startsWith("\"") }
    val content = element.content
    return element.takeIf { content == "true" || content == "false" || NUMBER.matches(content) }
}

/** Whitespace as JavaScript's `trim` understands it. */
fun jsTrim(text: String): String = text.trim { it.isWhitespace() || it == '\uFEFF' }

fun JsonElement?.asObject(): JsonObject? = this as? JsonObject

fun JsonElement?.asArray(): JsonArray? = this as? JsonArray

fun JsonElement?.asString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull()?.toInt()

fun JsonElement?.asBoolean(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.let { if (it == "true") true else if (it == "false") false else null }

/** Notify shows conditional text for these values. */
fun isYes(value: JsonElement?): Boolean {
    if (value !is JsonPrimitive || value is JsonNull) return false
    if (!value.isString) return value.content == "true"
    return jsTrim(value.content).lowercase() in setOf("yes", "y", "true", "t", "1")
}

/** Objects and arrays as JSON, anything else as JavaScript's `String()` writes it. */
fun asText(value: JsonElement): String =
    when (value) {
        is JsonObject, is JsonArray -> value.toString()
        is JsonNull -> "null"
        is JsonPrimitive -> if (value.isString || value.content == "true" || value.content == "false") value.content else numberText(value.content)
    }

/** Null, an empty string or an empty array, or no value at all. */
fun isBlank(value: JsonElement?): Boolean =
    value == null || value is JsonNull || (value is JsonPrimitive && value.isString && value.content.isEmpty()) ||
        (value is JsonArray && value.isEmpty())

/** A JSON number as JavaScript prints the number it parses to. */
internal fun numberText(literal: String): String {
    val number = literal.toDoubleOrNull() ?: return literal
    if (number.isInfinite()) return if (number > 0) "Infinity" else "-Infinity"
    if (number == 0.0) return "0"
    val decimal = BigDecimal(abs(number).toString()).stripTrailingZeros()
    val digits = decimal.unscaledValue().toString()
    val k = digits.length
    val n = k - decimal.scale()
    val body =
        when {
            n in k..21 -> digits + "0".repeat(n - k)
            n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
            n in -5..0 -> "0." + "0".repeat(-n) + digits
            else -> {
                val exponent = n - 1
                val mantissa = if (k == 1) digits else digits[0] + "." + digits.substring(1)
                mantissa + "e" + (if (exponent < 0) "-" else "+") + abs(exponent)
            }
        }
    return if (number < 0) "-$body" else body
}
