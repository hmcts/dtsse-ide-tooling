package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import uk.gov.hmcts.docmosis.ArraySchema
import uk.gov.hmcts.docmosis.ObjectSchema

data class Coverage(
    /** Paths the template reads that the data doesn't supply; repeat fields appear as `rows[].field`. */
    val missing: List<String>,
    /** Paths in the data that the template never reads. */
    val unused: List<String>,
)

private class Collector {
    val missing = ArrayList<String>()
    val unused = ArrayList<String>()

    fun addMissing(path: String) {
        if (path !in missing) missing.add(path)
    }

    fun addUnused(path: String) {
        if (path !in unused) unused.add(path)
    }
}

/** Compares the data against the schema: what the template needs and lacks, and what the data carries for nothing. */
fun coverage(schema: ObjectSchema, data: JsonObject): Coverage {
    val out = Collector()
    compare(schema, data, "", out)
    return Coverage(out.missing, out.unused)
}

private fun join(prefix: String, key: String) = if (prefix.isEmpty()) key else "$prefix.$key"

private fun compare(schema: ObjectSchema, data: JsonObject, prefix: String, out: Collector) {
    for ((name, child) in schema.properties) {
        val path = join(prefix, name)
        val value = data[name]
        if (isEmptyValue(value)) {
            out.addMissing(path)
        } else if (child is ObjectSchema) {
            if (value is JsonObject) compare(child, value, path, out)
        } else if (child is ArraySchema) {
            val rows = (value as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
            val perRow = rows.map { row -> Collector().also { compare(child.item, row, "$path[]", it) } }
            perRow.forEach { row -> row.unused.forEach(out::addUnused) }
            if (perRow.isNotEmpty()) {
                for (p in perRow[0].missing) if (perRow.all { p in it.missing }) out.addMissing(p)
            }
        }
    }
    for (name in data.keys) if (name !in schema.properties) out.addUnused(join(prefix, name))
}
