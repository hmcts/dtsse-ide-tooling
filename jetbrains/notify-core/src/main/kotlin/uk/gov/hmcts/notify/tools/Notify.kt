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

data class FieldSchema(val kind: String, val controls: List<String>, val notes: List<String>)

/** A form schema: a string per placeholder and a boolean per conditional, with the text each conditional shows in `notes`. */
data class PersonalisationSchema(
    val properties: Map<String, FieldSchema>,
    val kind: String = "object",
    val controls: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
)

data class SmsCount(
    val characters: Int,
    val fragments: Int,
    /** True when a character outside the GSM alphabet makes the message Unicode, with shorter fragments. */
    val unicode: Boolean,
)

data class LocalPreview(
    val subject: String? = null,
    /** Email and letter bodies. */
    val html: String? = null,
    /** Text message bodies. */
    val text: String? = null,
    val sms: SmsCount? = null,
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

private fun clip(text: String): String = if (text.length > 60) text.take(57) + "…" else text

fun personalisationSchema(placeholders: List<Placeholder>): PersonalisationSchema {
    val properties = LinkedHashMap<String, FieldSchema>()
    for (p in placeholders) {
        val notes = p.shows.map { "${if (p.conditional) "Shows" else "Also shows, when yes"}: \"${clip(jsTrim(it))}\"" }
        properties[p.name] = FieldSchema(if (p.conditional) "boolean" else "string", emptyList(), notes)
    }
    return PersonalisationSchema(properties)
}

/** The key in [data] matching the placeholder the way Notify matches it, or the name when no key does. */
fun dataKey(data: JsonObject, name: String): String {
    if (data.containsKey(name)) return name
    val key = placeholderKey(name)
    return data.keys.firstOrNull { placeholderKey(it) == key } ?: name
}

/** Looks a value up the way Notify does, so `First name` finds data saved as `first_name`. */
fun lookup(data: JsonObject, name: String): JsonElement? = data[dataKey(data, name)]

/** The values a personalisation form shows, keyed by placeholder name: text as a string, conditionals as booleans. */
fun formValues(placeholders: List<Placeholder>, data: JsonObject): JsonObject {
    val values = LinkedHashMap<String, JsonElement>()
    for (p in placeholders) {
        val value = lookup(data, p.name)
        if (p.conditional) values[p.name] = JsonPrimitive(isYes(value))
        else if (!isBlank(value)) values[p.name] = JsonPrimitive(asText(value!!))
    }
    return JsonObject(values)
}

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

enum class ListStyle { BULLETS, INLINE }

/**
 * Fills the personalisation in, leaving unfilled placeholders as `((name))`. Lists become markdown bullets where
 * the text is formatted, and `a, b and c` elsewhere, as Notify does.
 */
fun fill(text: String, data: JsonObject, lists: ListStyle): String =
    PLACEHOLDER.replace(text) { match ->
        val (name, conditional) = parsePlaceholder(match.groupValues[1])
        val value = lookup(data, name)
        when {
            conditional != null -> if (isYes(value)) conditional else ""
            isBlank(value) -> match.value
            value !is JsonArray -> asText(value!!)
            else -> {
                val items = value.map(::asText)
                if (lists == ListStyle.BULLETS) {
                    "\n\n" + items.joinToString("\n") { "* $it" } + "\n\n"
                } else if (items.size <= 1) {
                    items.firstOrNull() ?: ""
                } else {
                    items.dropLast(1).joinToString(", ") + " and " + items.last()
                }
            }
        }
    }

private fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

private const val HOLE = """\(\([^()]+\)\)"""
private const val MARKDOWN_LINK = """\[([^\]]+)\]\((https?://(?:$HOLE|[^\s()])+)\)"""

// A bare URL ends at a space, a quote or an angle bracket, and not on trailing punctuation.
private const val BARE_URL = """(https?://(?:$HOLE|(?!\(\()[^\s<>"'])*(?:$HOLE|(?!\(\()[^\s<>"'.,;:!?)]))"""
private val TOKEN = Regex("$MARKDOWN_LINK|$BARE_URL|($HOLE)")
private val HOLE_PATTERN = Regex(HOLE)

private fun withPlaceholders(text: String): String {
    val out = StringBuilder()
    var last = 0
    for (match in HOLE_PATTERN.findAll(text)) {
        out.append(escapeHtml(text.substring(last, match.range.first)))
        out.append("<span class=\"placeholder\">").append(escapeHtml(match.value)).append("</span>")
        last = match.range.last + 1
    }
    return out.append(escapeHtml(text.substring(last))).toString()
}

// Links and placeholders are found in the raw text, then each piece is escaped on its own.
private fun inline(text: String): String {
    val html = StringBuilder()
    var last = 0
    for (match in TOKEN.findAll(text)) {
        val label = match.groups[1]?.value
        val href = match.groups[2]?.value
        val bare = match.groups[3]?.value
        html.append(escapeHtml(text.substring(last, match.range.first)))
        when {
            label != null && href != null -> html.append("<a href=\"${escapeHtml(href)}\">${withPlaceholders(label)}</a>")
            bare != null -> html.append("<a href=\"${escapeHtml(bare)}\">${withPlaceholders(bare)}</a>")
            else -> html.append(withPlaceholders(match.value))
        }
        last = match.range.last + 1
    }
    return html.append(escapeHtml(text.substring(last))).toString()
}

private val RULE = Regex("-{3,}|\\*{3,}|_{3,}")
private val HEADING = Regex("(#{1,2})\\s+(.*)")
private val BULLET = Regex("[*\\-•]\\s+(.*)")
private val NUMBERED = Regex("\\d+[.)]\\s+(.*)")
private val INSET = Regex("\\^\\s?(.*)")

/**
 * Notify's markdown as HTML: `#` headings, bullets, numbered lists, `^` inset text, `---` rules, links, paragraphs
 * and line breaks. Everything else is escaped.
 */
fun notifyMarkdown(text: String): String {
    val out = ArrayList<String>()
    var paragraph = ArrayList<String>()
    var inset = ArrayList<String>()
    var listTag: String? = null
    var items = ArrayList<String>()

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) out.add("<p>${paragraph.joinToString("<br>", transform = ::inline)}</p>")
        paragraph = ArrayList()
    }

    fun flushInset() {
        if (inset.isNotEmpty()) out.add("<blockquote class=\"inset\">${inset.joinToString("<br>", transform = ::inline)}</blockquote>")
        inset = ArrayList()
    }

    fun flushList() {
        listTag?.let { tag -> out.add("<$tag>${items.joinToString("") { "<li>${inline(it)}</li>" }}</$tag>") }
        listTag = null
        items = ArrayList()
    }

    fun flush() {
        flushParagraph()
        flushInset()
        flushList()
    }

    fun addItem(tag: String, item: String) {
        flushParagraph()
        flushInset()
        if (listTag != tag) flushList()
        listTag = tag
        items.add(item)
    }

    for (line in text.replace(Regex("\r\n?"), "\n").split('\n')) {
        val trimmed = jsTrim(line)
        val heading = HEADING.matchEntire(trimmed)
        val bullet = BULLET.matchEntire(trimmed)
        val numbered = NUMBERED.matchEntire(trimmed)
        val insetLine = INSET.matchEntire(trimmed)
        when {
            trimmed.isEmpty() -> flush()
            RULE.matches(trimmed) -> {
                flush()
                out.add("<hr>")
            }
            heading != null -> {
                flush()
                val tag = if (heading.groupValues[1] == "#") "h2" else "h3"
                out.add("<$tag>${inline(heading.groupValues[2])}</$tag>")
            }
            bullet != null -> addItem("ul", bullet.groupValues[1])
            numbered != null -> addItem("ol", numbered.groupValues[1])
            insetLine != null -> {
                flushParagraph()
                flushList()
                inset.add(insetLine.groupValues[1])
            }
            inset.isNotEmpty() -> inset.add(trimmed)
            else -> {
                flushList()
                paragraph.add(trimmed)
            }
        }
    }
    flush()
    return out.joinToString("\n")
}

private val GSM: Set<Int> =
    ("@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà")
        .codePoints().toArray().toSet()
private val GSM_EXTENDED: Set<Int> = "^{}\\[~]|€\u000C".codePoints().toArray().toSet()

// Characters Notify replaces with GSM ones, or removes, before sending a text message (SanitiseText in notifications-utils).
private val SMS_REPLACEMENTS: Map<Char, String> =
    mapOf(
        '\u2011' to "-",
        '\u2013' to "-",
        '\u2014' to "-",
        '\u2212' to "-",
        '\u2026' to "...",
        '\u2018' to "'",
        '\u2019' to "'",
        '\u201A' to "'",
        '\u201C' to "\"",
        '\u201D' to "\"",
        '\u201E' to "\"",
        '\u180E' to "",
        '\u200B' to "",
        '\u200C' to "",
        '\u2060' to "",
        '\uFEFF' to "",
        '\u2028' to "",
        '\u2029' to "",
        '\u00A0' to " ",
        '\u202F' to " ",
        '\t' to " ",
    )

/** Characters and fragments as Notify counts them, after the replacements Notify makes before sending. */
fun smsCount(raw: String): SmsCount {
    val text = StringBuilder().also { out -> raw.forEach { out.append(SMS_REPLACEMENTS[it] ?: it.toString()) } }.toString()
    val chars = text.codePoints().toArray()
    val unicode = chars.any { it !in GSM && it !in GSM_EXTENDED }
    val characters = if (unicode) chars.size else chars.fold(0) { count, c -> count + if (c in GSM_EXTENDED) 2 else 1 }
    val single = if (unicode) 70 else 160
    val part = if (unicode) 67 else 153
    val fragments = if (characters == 0) 0 else if (characters <= single) 1 else Math.ceilDiv(characters, part)
    return SmsCount(characters, fragments, unicode)
}

/** An approximate preview of a template: Notify's own preview is authoritative. */
fun renderLocal(type: TemplateType, subject: String?, body: String, data: JsonObject): LocalPreview {
    if (type == TemplateType.SMS) {
        val text = jsTrim(fill(body, data, ListStyle.INLINE))
        return LocalPreview(text = text, sms = smsCount(text))
    }
    return LocalPreview(
        subject = if (subject.isNullOrEmpty()) null else fill(subject, data, ListStyle.INLINE),
        html = notifyMarkdown(fill(body, data, ListStyle.BULLETS)),
    )
}
