package uk.gov.hmcts.templatepreview.core

import java.time.DateTimeException
import java.time.LocalDate

data class DateParts(val year: Int, val month: Int, val day: Int)

private val TOKEN = Regex("yyyy|yy|MM|M|dd|d")
private val NOT_DATE_ONLY = Regex("M{3,}|d{3,}|(?<!y)y{3}(?!y)|y{5,}")
private val SPECIAL = Regex("[.*+?^\${}()|\\[\\]\\\\]")

private fun escape(text: String): String = SPECIAL.replace(text) { "\\" + it.value }

private fun pad(n: Int, width: Int): String = n.toString().padStart(width, '0')

/** True when a format uses only year, month and day tokens, so a native date input can represent it. */
fun isDateOnlyFormat(format: String): Boolean {
    if (NOT_DATE_ONLY.containsMatchIn(format)) return false
    val rest = TOKEN.replace(format, "")
    return Regex("[^A-Za-z']*").matches(rest) && Regex("yyyy|yy").containsMatchIn(format) && 'M' in format && 'd' in format
}

fun formatDate(parts: DateParts, format: String): String =
    TOKEN.replace(format) {
        when (it.value) {
            "yyyy" -> pad(parts.year, 4)
            "yy" -> pad(parts.year % 100, 2)
            "MM" -> pad(parts.month, 2)
            "M" -> parts.month.toString()
            "dd" -> pad(parts.day, 2)
            else -> parts.day.toString()
        }
    }

/** Parses a value written in [format], or returns null when it doesn't match. */
fun parseDate(value: String, format: String): DateParts? {
    val order = ArrayList<String>()
    val pattern = StringBuilder()
    var last = 0
    for (m in TOKEN.findAll(format)) {
        pattern.append(escape(format.substring(last, m.range.first)))
        last = m.range.last + 1
        order.add(m.value)
        pattern.append(
            when {
                m.value == "yyyy" -> "(\\d{4})"
                m.value == "yy" -> "(\\d{2})"
                m.value.length == 2 -> "(\\d{2})"
                else -> "(\\d{1,2})"
            },
        )
    }
    pattern.append(escape(format.substring(last)))
    val match = Regex(pattern.toString()).matchEntire(value.trim()) ?: return null
    var year: Int? = null
    var month: Int? = null
    var day: Int? = null
    order.forEachIndexed { i, token ->
        val n = match.groupValues[i + 1].toInt()
        when {
            token.startsWith("y") -> year = if (token == "yy") 2000 + n else n
            token.startsWith("M") -> month = n
            else -> day = n
        }
    }
    val y = year ?: return null
    val m = month ?: return null
    val d = day ?: return null
    // JavaScript's Date.UTC reads years 0 to 99 as 1900 to 1999, so such a date never round-trips there.
    if (y in 0..99) return null
    return try {
        LocalDate.of(y, m, d)
        DateParts(y, m, d)
    } catch (_: DateTimeException) {
        null
    }
}

/** The stored value (in the template's input format) as the yyyy-MM-dd a date input shows. */
fun storedToInput(stored: String, format: String): String = parseDate(stored, format)?.let { formatDate(it, "yyyy-MM-dd") } ?: ""

/** A date input's yyyy-MM-dd as the value stored in the data, in the template's input format. */
fun inputToStored(input: String, format: String): String = parseDate(input, "yyyy-MM-dd")?.let { formatDate(it, format) } ?: ""

private val CHECK_TOKENS = Regex("d{1,2}|M{1,4}|y{4}|y{2}")

/**
 * Whether [value] has the shape [format] describes, or null when the format can't be checked (time tokens,
 * quoted text or tokens outside d, M and y). Docmosis parses leniently, so only the structure is checked,
 * not whether the day or month is in range.
 */
fun matchesDateFormat(value: String, format: String): Boolean? {
    val literals = CHECK_TOKENS.replace(format, "")
    if (Regex("[A-Za-z']").containsMatchIn(literals) || 'd' !in format || 'M' !in format || 'y' !in format) return null
    val pattern = StringBuilder()
    var last = 0
    for (m in CHECK_TOKENS.findAll(format)) {
        pattern.append(escape(format.substring(last, m.range.first)))
        last = m.range.last + 1
        pattern.append(if (m.value.startsWith("M") && m.value.length >= 3) "[\\p{L}.]+" else "\\d+")
    }
    pattern.append(escape(format.substring(last)))
    return Regex(pattern.toString()).matches(value.trim())
}
