package uk.gov.hmcts.templatepreview.core

import uk.gov.hmcts.docmosis.InstructionRefs
import uk.gov.hmcts.docmosis.ObjectSchema
import uk.gov.hmcts.docmosis.normaliseQuotes
import uk.gov.hmcts.docmosis.schemaPaths

data class RenderFailureLine(
    /** What dtsse-doc-render said was wrong with the instruction. */
    val reason: String,
    /** The text between `<<` and `>>`. */
    val instruction: String,
    /** The package part the instruction is in, such as `word/document.xml`. */
    val part: String,
    /** Where in the part, such as `paragraph 2`. */
    val where: String,
)

private val ERROR_LINE = Regex("^(.*): <<(.*)>> \\((\\S+?), (.*)\\)$")

/** Reads each `<reason>: <<instruction>> (part, where)` line of the render error text; lines in another shape are skipped. */
fun parseRenderFailures(text: String): List<RenderFailureLine> =
    text.split('\n').mapNotNull { line ->
        ERROR_LINE.matchEntire(jsTrim(line))?.let { RenderFailureLine(it.groupValues[1], it.groupValues[2], it.groupValues[3], it.groupValues[4]) }
    }

// JavaScript's \s and trim() cover these Unicode spaces.
private const val JS_SPACE = "\\t\\n\\u000B\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"
private val WHITESPACE = Regex("[$JS_SPACE]+")
private val SPACE_CHARS: Set<Char> = "\t\n\u000B\u000C\r \u00a0\u1680\u2028\u2029\u202f\u205f\u3000\ufeff".toSet() + ('\u2000'..'\u200a')

private fun jsTrim(text: String): String = text.trim { it in SPACE_CHARS }

private fun canonical(text: String): String = WHITESPACE.replace(normaliseQuotes(text), "")

/**
 * The schema paths read by the instruction a failure names, comparing with quote style and spacing ignored.
 * The form marks inputs, which exist only for leaf values, so with the schema an object or list path (read
 * by `cs_address`, say) becomes the leaf paths under it.
 */
fun fieldsForFailure(failure: RenderFailureLine, index: List<InstructionRefs>, schema: ObjectSchema? = null): List<String> {
    val instruction = canonical(failure.instruction)
    val leaves = schema?.let { s -> schemaPaths(s).filter { it.kind != "array" } } ?: emptyList()
    val found = LinkedHashSet<String>()
    val add = { path: String ->
        val under = leaves.filter { it.path.startsWith("$path.") || it.path.startsWith("$path[]") }
        if (under.isNotEmpty()) under.forEach { found.add(it.path) } else found.add(path)
    }
    for (entry in index) if (canonical(entry.text) == instruction) entry.paths.forEach { add(it) }
    return found.toList()
}
