package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val NOTIFY_API_URL = "https://api.notifications.service.gov.uk"
const val NOTIFY_ADMIN_URL = "https://www.notifications.service.gov.uk"

/** The template's page in the Notify web app. */
fun templateAdminUrl(serviceId: String, templateId: String): String = "$NOTIFY_ADMIN_URL/services/$serviceId/templates/$templateId"

enum class TemplateType(val wire: String) {
    EMAIL("email"),
    SMS("sms"),
    LETTER("letter"),
    ;

    companion object {
        fun fromWire(value: String?): TemplateType? = entries.firstOrNull { it.wire == value }
    }
}

data class Placeholder(
    /** The name as first written in the template. */
    val name: String,
    /** The name as Notify compares it. */
    val key: String,
    /** True when every use is a `((name??text))` conditional, so the value is yes or no. */
    val conditional: Boolean,
    /** The text shown by each conditional use. */
    val shows: List<String>,
)

/** What [apiPersonalisation] sends: each value a string, or an array of strings. */
data class ApiPersonalisation(val personalisation: JsonObject, val missing: List<String>)

private val PLACEHOLDER = Regex("""\(\(([^()]+)\)\)""")
private val KEY_NOISE = Regex("[\\t\\n\\u000B\\u000C\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\uFEFF_-]")

/** Notify matches personalisation to placeholders ignoring case, spaces, underscores and hyphens. */
fun placeholderKey(name: String): String = KEY_NOISE.replace(name, "").lowercase()

/** The name and the text a `((name??text))` conditional shows, given the text between `((` and `))`. */
fun parsePlaceholder(inner: String): Pair<String, String?> {
    val split = inner.indexOf("??")
    return if (split < 0) jsTrim(inner) to null else jsTrim(inner.substring(0, split)) to inner.substring(split + 2)
}

/** The placeholders in the texts, in order of first use. */
fun findPlaceholders(vararg texts: String?): List<Placeholder> {
    class Found(val name: String, val key: String, var conditional: Boolean, val shows: MutableList<String> = ArrayList())

    val byKey = LinkedHashMap<String, Found>()
    for (text in texts) {
        for (match in PLACEHOLDER.findAll(text ?: "")) {
            val (name, conditional) = parsePlaceholder(match.groupValues[1])
            val key = placeholderKey(name)
            if (key.isEmpty()) continue
            val found = byKey.getOrPut(key) { Found(name, key, conditional != null) }
            if (conditional == null) found.conditional = false else found.shows.add(conditional)
        }
    }
    return byKey.values.map { Placeholder(it.name, it.key, it.conditional, it.shows.toList()) }
}

/** The key in [data] matching the placeholder the way Notify matches it, or the name when no key does. */
fun dataKey(data: JsonObject, name: String): String {
    if (data.containsKey(name)) return name
    val key = placeholderKey(name)
    return data.keys.firstOrNull { placeholderKey(it) == key } ?: name
}

/** Looks a value up the way Notify does, so `First name` finds data saved as `first_name`. */
fun lookup(data: JsonObject, name: String): JsonElement? = data[dataKey(data, name)]

/**
 * The personalisation to send to Notify's preview. Notify refuses a preview with any placeholder
 * missing, so an empty one is sent as `((name))`, which Notify shows as written.
 */
fun apiPersonalisation(placeholders: List<Placeholder>, data: JsonObject): ApiPersonalisation {
    val personalisation = LinkedHashMap<String, JsonElement>()
    val missing = ArrayList<String>()
    for (p in placeholders) {
        val value = lookup(data, p.name)
        if (p.conditional) {
            personalisation[p.name] = JsonPrimitive(if (isYes(value)) "yes" else "no")
        } else if (isBlank(value)) {
            personalisation[p.name] = JsonPrimitive("((${p.name}))")
            missing.add(p.name)
        } else {
            personalisation[p.name] =
                if (value is JsonArray) JsonArray(value.map { JsonPrimitive(asText(it)) }) else JsonPrimitive(asText(value!!))
        }
    }
    return ApiPersonalisation(JsonObject(personalisation), missing)
}
