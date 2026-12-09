package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Collections
import java.util.IdentityHashMap

private const val ARRAY = "array"
private const val CONTROLS = "controls"
private const val NOTES = "notes"
private const val PARENT = "parent"

// Infers the data a Docmosis template expects from its instruction tree: which names are text,
// booleans, dates or repeats, and which blocks read them. The JSON shape of `toJson` is a contract
// the webview consumes.

enum class ScalarKind(val json: String) { STRING("string"), BOOLEAN("boolean"), DATE("date") }

sealed class Schema {
    /** One of `string`, `boolean`, `date`, `object` and `array`, as in the schema JSON. */
    abstract val kind: String

    /** Template blocks (for example `cs_isEngland`) whose condition reads this value. */
    abstract val controls: MutableList<String>
    abstract val notes: MutableList<String>

    abstract fun toJson(): JsonObject
}

class ScalarSchema(
    val scalar: ScalarKind,
    override val controls: MutableList<String> = ArrayList(),
    override val notes: MutableList<String> = ArrayList(),
    /** For dates: the format the template parses the stored value with, when it names one. */
    var inputFormat: String? = null,
) : Schema() {
    override val kind: String get() = scalar.json

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "kind" to JsonPrimitive(kind),
            CONTROLS to stringArray(controls),
            NOTES to stringArray(notes),
        )
        inputFormat?.let { fields["inputFormat"] = JsonPrimitive(it) }
        return JsonObject(fields)
    }
}

class ObjectSchema(
    override val controls: MutableList<String> = ArrayList(),
    override val notes: MutableList<String> = ArrayList(),
    val properties: LinkedHashMap<String, Schema> = LinkedHashMap(),
) : Schema() {
    override val kind: String get() = "object"

    override fun toJson(): JsonObject =
        JsonObject(
            linkedMapOf(
                "kind" to JsonPrimitive(kind),
                CONTROLS to stringArray(controls),
                NOTES to stringArray(notes),
                "properties" to JsonObject(properties.mapValuesTo(LinkedHashMap()) { it.value.toJson() }),
            ),
        )
}

class ArraySchema(
    override val controls: MutableList<String> = ArrayList(),
    override val notes: MutableList<String> = ArrayList(),
    val item: ObjectSchema = ObjectSchema(),
) : Schema() {
    override val kind: String get() = ARRAY

    override fun toJson(): JsonObject =
        JsonObject(
            linkedMapOf(
                "kind" to JsonPrimitive(kind),
                CONTROLS to stringArray(controls),
                NOTES to stringArray(notes),
                "item" to item.toJson(),
            ),
        )
}

private fun stringArray(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

data class InstructionRefs(
    /** The instruction's text. */
    val text: String,
    /** The schema paths it reads, as [schemaPaths] writes them. */
    val paths: List<String>,
)

data class InferResult(
    val root: ObjectSchema,
    val warnings: List<String>,
    /** For each instruction that reads data, the schema paths it reads. */
    val refs: List<InstructionRefs>,
) {
    /** `{root, warnings}`, the shape `docmosis schema` prints. */
    fun toJson(): JsonObject =
        JsonObject(linkedMapOf("root" to root.toJson(), "warnings" to stringArray(warnings)))
}

data class SchemaPath(val path: String, val kind: String)

data class Summary(val fields: Int, val booleans: Int, val dates: Int, val repeats: Int, val strings: Int)

/** Rewrites typographic quotes, which Word inserts and Docmosis accepts, as straight ones. */
fun normaliseQuotes(text: String): String =
    text.replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')

private const val BLANK_NOTE = "The template only tests whether this is blank or null."

private fun withoutBlankNote(notes: List<String>): MutableList<String> = notes.filterTo(ArrayList()) { it != BLANK_NOTE }

// JavaScript's \s also matches these Unicode spaces, which Word templates contain.
private const val WS = "[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]"

private const val SEGMENT = "[A-Za-z_]\\w*"

/** Regex source for one step of a path: `.name` or `[n]`, with whitespace allowed around the dot and inside the index. */
const val STEP_SOURCE = "(?:$WS*\\.$WS*$SEGMENT|$WS*\\[$WS*\\d+$WS*\\])"

/**
 * Regex source for one data name: `a.b`, `a[0].b`, or the same behind a `$root`, `$parent` or `$this` prefix.
 * Every pattern that reads a name composes this one; it has no capturing groups.
 */
const val NAME_SOURCE = "(?:\\$(?:root|parent|this)$STEP_SOURCE+|$SEGMENT$STEP_SOURCE*)"

private const val PREFIX_END = "(?![\\w$])"

private val SCOPE_PREFIX_ONLY = Regex("^\\$(?:root|parent|this)$")
private val PREFIX = Regex("^\\$(root|parent|this)$PREFIX_END")
private val WHITESPACE = Regex("$WS+")
private val INDEX = Regex("\\[\\d+\\]")
private val CONDITION_PREFIX = Regex("^(?:cs|cr|rs|rr|else)_")
private val REPEAT_PREFIX = Regex("^(?:rs|rr)_")

private fun compact(text: String) = text.replace(WHITESPACE, "")

/**
 * Resolves a data reference to a schema path, in the form [schemaPaths] emits: dotted names, with `[]` for the
 * item of a repeat. `$root`, `$parent` and `$this` pick the base scope; a bare name is read from the current item.
 * [scopes] holds the schema path of each scope, outermost first: `""` for the root, then one per enclosing repeat;
 * null for a repeat over something no schema path names.
 *
 * @return null when the base scope has no schema path, including `$parent` outside any repeat, or the name is a
 *   `$` variable other than the three prefixes
 */
fun resolveRef(scopes: List<String?>, ref: String): String? {
    val text = compact(ref)
    val m = PREFIX.find(text)
    if (m == null && text.startsWith("$")) return null
    val base =
        when (m?.groupValues?.get(1)) {
            "root" -> scopeAt(scopes, 0)
            PARENT -> if (scopes.size < 2) null else scopeAt(scopes, scopes.size - 2)
            else -> scopeAt(scopes, scopes.size - 1)
        } ?: return null
    val rest = (if (m != null) text.substring(m.value.length) else text).replace(INDEX, "[]").removePrefix(".")
    if (rest.isEmpty()) return base
    if (base.isEmpty()) return rest
    return if (rest.startsWith("[")) "$base$rest" else "$base.$rest"
}

private fun scopeAt(scopes: List<String?>, i: Int): String? = if (i in scopes.indices) scopes[i] else ""

/** Infers the data a template expects from its instruction tree. `refs = false` skips building `refs`. */
fun inferSchema(tree: List<InstructionNode>, refs: Boolean = true): InferResult = Inferrer(refs).run(tree)

private fun dateSchema(inputFormat: String?) = ScalarSchema(ScalarKind.DATE, inputFormat = inputFormat?.takeIf { it.isNotEmpty() })

private val BARE_CONDITION = Regex("^(?:cs|cr|else)_\\{?$WS*!?$WS*($NAME_SOURCE)$WS*\\}?$")
private val NAMED_REPEAT = Regex("^(?:rs|rr)_$WS*($NAME_SOURCE)$")
private val DATE_FORMAT =
    Regex("\\bdateFormat\\($WS*($NAME_SOURCE)$WS*,$WS*(?:'[^']*'|\"[^\"]*\")$WS*(?:,$WS*(?:'([^']*)'|\"([^\"]*)\"))?$WS*\\)")
private val BLANK_TEST =
    Regex("\\bisBlank\\($WS*($NAME_SOURCE)$WS*\\)|(?<![\\w.])($NAME_SOURCE)$WS*[!=]=$WS*null\\b|\\bnull$WS*[!=]=$WS*($NAME_SOURCE)")
private val REPEAT_TOKEN =
    Regex("'(?:[^'\\\\]|\\\\.)*'|\"(?:[^\"\\\\]|\\\\.)*\"|($NAME_SOURCE)|\\$[A-Za-z_]\\w*$STEP_SOURCE*|[\\[\\](){}]")
private val OPENS_CALL = Regex("^$WS*\\(")

/** The data name a token stands for, as dataRefs reads it: a method call keeps its target, so `parties.size` before `(` is `parties`. */
private fun callTarget(name: String, after: String): String? {
    if (!OPENS_CALL.containsMatchIn(after)) return name
    val dot = name.lastIndexOf('.')
    if (dot < 0) return null
    val target = name.substring(0, dot)
    return if (SCOPE_PREFIX_ONLY.matches(target)) null else target
}

private class RepeatRefs(val target: String?, val inItem: List<String>, val outer: List<String>)

/**
 * Finds the list an unnamed repeat's expression starts from, and splits the other names by the scope they
 * are read in. Only the bodies of `.?[...]` and `.![...]` are read per item; everything else, method
 * arguments included, is read in the enclosing scope.
 */
private fun splitRepeatRefs(text: String, refs: List<String>): RepeatRefs {
    val body = normaliseQuotes(text.replace(REPEAT_PREFIX, ""))
    val scan = RepeatScan()
    for (m in REPEAT_TOKEN.findAll(body)) {
        val nameGroup = m.groups[1]
        if (nameGroup != null) {
            scan.name(callTarget(compact(nameGroup.value), body.substring(m.range.last + 1)))
        } else {
            scan.punctuation(m.value)
        }
    }
    val target = scan.target
    val rest = refs.filter { it != target }
    return RepeatRefs(
        target = if (target != null && target in refs) target else null,
        inItem = rest.filter { it in scan.perItem },
        outer = rest.filter { it in scan.enclosing || it !in scan.perItem },
    )
}

/** The state of one pass over an unnamed repeat's tokens: the first token names the target list, and bracket depth says which scope later names are read in. */
private class RepeatScan {
    private val depth = ArrayList<Char>()
    private var targetSet = false
    val perItem = HashSet<String>()
    val enclosing = HashSet<String>()
    var target: String? = null
        private set

    fun name(name: String?) {
        claimTarget(name)
        if (name != null) (if ('[' in depth) perItem else enclosing).add(name)
    }

    fun punctuation(token: String) {
        if (token == "{" || token == "(") {
            depth.add(token[0])
            return
        }
        claimTarget(null)
        if (token == "[") {
            depth.add('[')
        } else if (token.length == 1 && token[0] in "])}" && depth.isNotEmpty()) {
            depth.removeAt(depth.size - 1)
        }
    }

    private fun claimTarget(name: String?) {
        if (!targetSet) {
            target = name
            targetSet = true
        }
    }
}

private enum class Use { STRING, BOOLEAN, DATE, UNKNOWN }

private class Place(val parent: ObjectSchema, val key: String, val path: String, val trailing: Boolean)

/** What a repeat with no schema path holds: its instruction and the names read inside it. */
private class Unplaced(val text: String, val names: MutableSet<String> = LinkedHashSet())

private sealed interface ArrayResult {
    data object NoPlace : ArrayResult
    data object Reported : ArrayResult
    data class At(val path: String) : ArrayResult
}

private class Inferrer(private val wantRefs: Boolean) {
    private val warnings = ArrayList<String>()
    private val refs = ArrayList<InstructionRefs>()

    /** Scalars seen only in blank/null tests, so any stronger later use can replace them. */
    private val weak: MutableSet<Schema> = Collections.newSetFromMap(IdentityHashMap())
    private val root = ObjectSchema()
    private val scopes = arrayListOf<String?>("")
    private val unplacedScopes = arrayListOf<Unplaced?>(null)
    private val repeatTexts = arrayListOf<String?>(null)
    private var seen = LinkedHashSet<String>()

    fun run(tree: List<InstructionNode>): InferResult {
        walk(tree)
        if (!wantRefs) return InferResult(root, warnings, emptyList())
        val known = nodePaths(root).toHashSet()
        val kept = refs
            .map { InstructionRefs(it.text, it.paths.filter(known::contains)) }
            .filter { it.paths.isNotEmpty() }
        return InferResult(root, warnings, kept)
    }

    private fun warn(message: String) {
        if (message !in warnings) warnings.add(message)
    }

    private fun walk(nodes: List<InstructionNode>) {
        for (node in nodes) {
            if (node.type == "comment") continue
            seen = LinkedHashSet()
            if (node.type == "repeat") {
                val (scope, unplaced) = repeat(node)
                enter(scope, unplaced, node.text)
                walk(node.children)
                leave()
                if (unplaced !== unplacedScopes[unplacedScopes.size - 1]) warnUnplaced(unplaced)
                continue
            }
            if (node.type == "field") expression(node, node.dataRefs, null)
            else if (node.type == "condition" || node.type == "else") condition(node)
            record(node)
            walk(node.children)
        }
    }

    private fun enter(scope: String?, unplaced: Unplaced?, text: String?) {
        scopes.add(scope)
        unplacedScopes.add(unplaced)
        repeatTexts.add(text)
    }

    private fun leave() {
        scopes.removeAt(scopes.size - 1)
        unplacedScopes.removeAt(unplacedScopes.size - 1)
        repeatTexts.removeAt(repeatTexts.size - 1)
    }

    private fun warnUnplaced(unplaced: Unplaced?) {
        if (unplaced != null && unplaced.names.isNotEmpty()) {
            warn("\"${unplaced.text}\" repeats over something the schema can't place, so the names inside it (${unplaced.names.joinToString(", ")}) are not in the form")
        }
    }

    private fun record(node: InstructionNode) {
        if (!wantRefs) return
        if (seen.isNotEmpty()) refs.add(InstructionRefs(node.text, seen.toList()))
    }

    /** Resolves a name in the scopes in force; `$parent` outside any repeat reads nothing. */
    private fun resolve(ref: String): String? {
        val text = compact(ref)
        val prefix = PREFIX.find(text)?.groupValues?.get(1)
        if (prefix == PARENT && scopes.size < 2) {
            warn("`$text` is outside any repeat, so it is always empty.")
            return null
        }
        val last = scopes.size - 1
        val index = when (prefix) {
            "root" -> 0
            PARENT -> last - 1
            else -> last
        }
        if (scopes[index] == null) {
            unplacedScopes[index]?.names?.add(text)
            return null
        }
        return resolveRef(scopes, ref)
    }

    /** Finds the property a path names, creating what is missing on the way; null when the path has no place in a schema. */
    private fun locate(path: String?, ref: String): Place? {
        if (path == null) return null
        val tokens = Regex("[^.\\[\\]]+|\\[\\]").findAll(path).map { it.value }.toMutableList()
        val trailing = tokens.lastOrNull() == "[]"
        if (trailing) tokens.removeAt(tokens.size - 1)
        if (tokens.isEmpty()) {
            val problem = if (trailing) "indexes something that is not a list" else "names a whole scope, not a field"
            warn("\"${compact(ref)}\"${inRepeat()} $problem; ignored.")
            return null
        }
        val cursor = Cursor(root)
        var i = 0
        while (i < tokens.size - 1) {
            val name = tokens[i]
            if (name == "[]") return unplaced(ref)
            i += step(cursor, name, tokens[i + 1] == "[]")
        }
        val key = tokens[tokens.size - 1]
        if (key == "[]") return unplaced(ref)
        return Place(cursor.current, key, cursor.join(key), trailing)
    }

    private class Cursor(var current: ObjectSchema, var canonical: String = "") {
        fun join(name: String) = if (canonical.isNotEmpty()) "$canonical.$name" else name
    }

    /** Moves [cursor] into the property [name], creating it when missing; returns how many tokens were used, 2 when the name is followed by `[]` that was consumed with it. */
    private fun step(cursor: Cursor, name: String, followedByIndex: Boolean): Int {
        val at = cursor.join(name)
        val current = cursor.current
        val next = current.properties[name]
        if (followedByIndex && (next == null || (next !is ObjectSchema && next !is ArraySchema))) {
            indexed(current, name, at)
            cursor.current = (current.properties[name] as ArraySchema).item
            cursor.canonical = "$at[]"
            return 2
        }
        when (next) {
            null -> {
                val child = ObjectSchema()
                current.properties[name] = child
                cursor.current = child
                cursor.canonical = at
            }
            is ObjectSchema -> {
                cursor.current = next
                cursor.canonical = at
            }
            is ArraySchema -> {
                cursor.current = next.item
                cursor.canonical = "$at[]"
            }
            is ScalarSchema -> {
                if (next.scalar != ScalarKind.BOOLEAN && next !in weak) {
                    warn("\"$at\" is used as both a value and an object; treated as an object.")
                }
                val child = ObjectSchema(next.controls, withoutBlankNote(next.notes))
                weak.remove(next)
                current.properties[name] = child
                cursor.current = child
                cursor.canonical = at
            }
        }
        return if (followedByIndex && next is ArraySchema) 2 else 1
    }

    private fun unplaced(ref: String): Place? {
        warn("\"${compact(ref)}\"${inRepeat()} indexes something that is not a list; ignored.")
        return null
    }

    private fun inRepeat(): String = repeatTexts[repeatTexts.size - 1]?.let { " in \"$it\"" } ?: ""

    private fun condition(node: InstructionNode) {
        val bare = BARE_CONDITION.find(node.text)
        if (bare != null) {
            use(bare.groupValues[1], Use.BOOLEAN, control = node.text)
            return
        }
        expression(node, node.dataRefs, node.text)
    }

    /** Handles a repeat and returns the schema path of the scope it opens, or null with a record of what is read inside when the schema cannot place the list. */
    private fun repeat(node: InstructionNode): Pair<String?, Unplaced?> {
        val named = NAMED_REPEAT.find(node.text)
        val split = if (named != null) null else splitRepeatRefs(node.text, node.dataRefs)
        val array = array(if (named != null) named.groupValues[1] else split?.target, node.text)
        val scope = (array as? ArrayResult.At)?.let { "${it.path}[]" }
        val last = scopes.size - 1
        var unplaced: Unplaced? = null
        if (scope == null && array !== ArrayResult.Reported) {
            unplaced = if (scopes[last] == null) unplacedScopes[last] else Unplaced(node.text)
        }
        if (split != null) {
            expression(node, split.outer, null)
            enter(scope, unplaced, node.text)
            expression(node, split.inItem, null)
            leave()
        }
        record(node)
        return scope to unplaced
    }

    /** Makes the name a repeat target: an array in the schema. */
    private fun array(ref: String?, text: String): ArrayResult {
        if (ref == null) return ArrayResult.NoPlace
        val place = locate(resolve(ref), ref) ?: return ArrayResult.NoPlace
        val (parent, key, path) = Triple(place.parent, place.key, place.path)
        val existing = parent.properties[key]
        seen.add(path)
        if (place.trailing) {
            indexed(parent, key, path)
            warn("\"$text\" repeats over an item of the list \"$path\", and the schema doesn't model a list inside a list.")
            return ArrayResult.Reported
        }
        when (existing) {
            null -> parent.properties[key] = ArraySchema()
            is ObjectSchema -> {
                warn("\"$path\" is used as both an object and a repeat; its repeat rows are ignored.")
                return ArrayResult.NoPlace
            }
            is ScalarSchema -> toArray(parent, key, existing, path)
            is ArraySchema -> Unit
        }
        return ArrayResult.At(path)
    }

    private fun expression(node: InstructionNode, refs: List<String>, control: String?) {
        val body = normaliseQuotes(node.text.replace(CONDITION_PREFIX, ""))
        val dates = HashMap<String, String?>()
        for (m in DATE_FORMAT.findAll(body)) {
            dates[compact(m.groupValues[1])] = m.groups[2]?.value ?: m.groups[3]?.value
        }
        val blankTested = HashSet<String>()
        for (m in BLANK_TEST.findAll(body)) {
            blankTested.add(compact(m.groups[1]?.value ?: m.groups[2]?.value ?: m.groups[3]!!.value))
        }
        for (ref in refs) {
            if (dates.containsKey(ref)) use(ref, Use.DATE, control = control, inputFormat = dates[ref])
            else if (ref in blankTested) use(ref, Use.UNKNOWN, control = control, note = BLANK_NOTE)
            else use(ref, Use.STRING, control = control)
        }
    }

    private fun use(ref: String, use: Use, control: String? = null, inputFormat: String? = null, note: String? = null) {
        val place = locate(resolve(ref), ref) ?: return
        val (parent, key, path) = Triple(place.parent, place.key, place.path)
        seen.add(path)
        if (place.trailing) {
            indexed(parent, key, path)
            addControl(parent.properties[key], control)
            return
        }
        var node: Schema? = parent.properties[key]
        if (node == null) {
            node = newScalar(use, inputFormat)
            if (use == Use.UNKNOWN) weak.add(node)
            parent.properties[key] = node
        } else if (node is ObjectSchema || node is ArraySchema) {
            if (use == Use.STRING || use == Use.DATE) {
                warn("\"$path\" is used as both ${use.name.lowercase()} and ${node.kind}; kept as ${node.kind}.")
            }
        } else {
            node = merge(parent, key, node as ScalarSchema, use, inputFormat, path)
        }
        addControl(node, control)
        if (note != null && node in weak && note !in node.notes) node.notes.add(note)
    }

    private fun newScalar(use: Use, inputFormat: String?): ScalarSchema =
        when (use) {
            Use.DATE -> dateSchema(inputFormat)
            Use.BOOLEAN -> ScalarSchema(ScalarKind.BOOLEAN)
            else -> ScalarSchema(ScalarKind.STRING)
        }

    private fun addControl(node: Schema?, control: String?) {
        if (node != null && control != null && control !in node.controls) node.controls.add(control)
    }

    /** A name ending in an index, such as `items[0]`, reads an item of the list `items`. */
    private fun indexed(parent: ObjectSchema, key: String, path: String) {
        when (val existing = parent.properties[key]) {
            null -> parent.properties[key] = ArraySchema()
            is ScalarSchema -> toArray(parent, key, existing, path)
            else -> Unit
        }
    }

    /** Replaces a scalar with an array. Boolean and blank-tested scalars are not worth a warning. */
    private fun toArray(parent: ObjectSchema, key: String, existing: ScalarSchema, path: String) {
        if (existing.scalar != ScalarKind.BOOLEAN && existing !in weak) {
            warn("\"$path\" is used as both ${existing.kind} and a repeat; treated as a repeat.")
        }
        weak.remove(existing)
        parent.properties[key] = ArraySchema(existing.controls, withoutBlankNote(existing.notes))
    }

    private fun merge(parent: ObjectSchema, key: String, existing: ScalarSchema, use: Use, inputFormat: String?, path: String): ScalarSchema {
        if (use == Use.UNKNOWN) return existing
        fun replace(next: ScalarSchema): ScalarSchema {
            val merged = ScalarSchema(next.scalar, existing.controls, withoutBlankNote(existing.notes), next.inputFormat)
            parent.properties[key] = merged
            weak.remove(existing)
            return merged
        }
        if (existing in weak) {
            return replace(
                when (use) {
                    Use.DATE -> dateSchema(inputFormat)
                    Use.BOOLEAN -> ScalarSchema(ScalarKind.BOOLEAN)
                    else -> ScalarSchema(ScalarKind.STRING)
                },
            )
        }
        if (existing.kind == use.name.lowercase()) {
            if (use == Use.DATE && !inputFormat.isNullOrEmpty() && existing.inputFormat.isNullOrEmpty()) {
                existing.inputFormat = inputFormat
            } else if (use == Use.DATE && !inputFormat.isNullOrEmpty() && existing.inputFormat != inputFormat) {
                warn("\"$path\" is read as a date in more than one input format (${existing.inputFormat}, $inputFormat); using ${existing.inputFormat}.")
            }
            return existing
        }
        warn("\"$path\" is used as both ${existing.kind} and ${use.name.lowercase()}; widened to string.")
        return replace(ScalarSchema(ScalarKind.STRING))
    }
}

/** The data paths a schema describes, with array items as `name[].field`. */
fun schemaPaths(schema: ObjectSchema, prefix: String = ""): List<SchemaPath> {
    val out = ArrayList<SchemaPath>()
    for ((key, child) in schema.properties) {
        val path = if (prefix.isNotEmpty()) "$prefix.$key" else key
        when (child) {
            is ObjectSchema -> out.addAll(schemaPaths(child, path))
            is ArraySchema -> {
                out.add(SchemaPath(path, ARRAY))
                out.addAll(schemaPaths(child.item, "$path[]"))
            }
            is ScalarSchema -> out.add(SchemaPath(path, child.kind))
        }
    }
    return out
}

/** Every path a schema names, objects and arrays as well as leaves, in the form [schemaPaths] writes them. */
fun nodePaths(schema: ObjectSchema, prefix: String = ""): List<String> =
    schema.properties.flatMap { (key, child) ->
        val path = if (prefix.isNotEmpty()) "$prefix.$key" else key
        when (child) {
            is ObjectSchema -> listOf(path) + nodePaths(child, path)
            is ArraySchema -> listOf(path) + nodePaths(child.item, "$path[]")
            is ScalarSchema -> listOf(path)
        }
    }

fun summarise(schema: ObjectSchema): Summary {
    var fields = 0
    var booleans = 0
    var dates = 0
    var repeats = 0
    var strings = 0
    for ((_, kind) in schemaPaths(schema)) {
        if (kind == ARRAY) {
            repeats++
        } else {
            fields++
            when (kind) {
                "boolean" -> booleans++
                "date" -> dates++
                else -> strings++
            }
        }
    }
    return Summary(fields, booleans, dates, repeats, strings)
}
