package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ADDRESS = "address"
private const val ADDRESS_LINE1 = "address.line1"
private const val ARRAY = "array"
private const val BOOLEAN = "boolean"
private const val CASEREF = "caseRef"
private const val CASES = "cases"
private const val CLAIMANT = "claimant"
private const val CLAIMANT_NAME = "claimant.name"
private const val COURT = "court"
private const val CS_ISENGLAND = "cs_isEngland"
private const val DD_MM_YYYY = "dd/MM/yyyy"
private const val EXTRAS = "extras"
private const val ISENGLAND = "isEngland"
private const val ISLEAD = "isLead"
private const val ISWALES = "isWales"
private const val ITEMS = "items"
private const val ITEMS_0 = "items[0]"
private const val ITEMS_0_NAME = "items[0].name"
private const val LABEL = "label"
private const val OBJECT = "object"
private const val PARTIES = "parties"
private const val STRING = "string"
private const val DATEFORMAT_D_D_MMMM_YYYY = "{dateFormat(d,'d MMMM yyyy')}"

private class Node(
    override val type: String,
    override val text: String,
    override val dataRefs: List<String>,
    override val children: List<InstructionNode> = emptyList(),
) : InstructionNode {
    override val row: Boolean? = null
    override val location: NodeLocation? = null
}

private fun field(text: String, dataRefs: List<String> = listOf(text)): InstructionNode = Node("field", text, dataRefs)

private fun cond(text: String, dataRefs: List<String>, children: List<InstructionNode> = emptyList()): InstructionNode =
    Node("condition", text, dataRefs, children)

private fun rep(name: String, children: List<InstructionNode> = emptyList()): InstructionNode =
    Node("repeat", "rs_$name", listOf(name), children)

private fun repeat(text: String, dataRefs: List<String>, children: List<InstructionNode> = emptyList()): InstructionNode =
    Node("repeat", text, dataRefs, children)

private fun otherwise(children: List<InstructionNode>): InstructionNode = Node("else", "else", emptyList(), children)

private fun kinds(root: ObjectSchema): Map<String, String> = schemaPaths(root).associate { it.path to it.kind }

private fun json(text: String) = Json.parseToJsonElement(text)

private fun ObjectSchema.prop(name: String): Schema = properties.getValue(name)

private fun ObjectSchema.obj(name: String): ObjectSchema = prop(name) as ObjectSchema

private fun ObjectSchema.arr(name: String): ArraySchema = prop(name) as ArraySchema

private fun unplacedWarning(text: String, names: String) =
    "\"$text\" repeats over something the schema can't place, so the names inside it ($names) are not in the form"

private const val BLANK = "The template only tests whether this is blank or null."

private fun blankTest(name: String) = cond("cs_{!isBlank($name)}", listOf(name))

private fun paths(refs: List<InstructionRefs>) = refs.map { it.paths }

class SchemaTest {
    @Test
    fun `plain fields are strings`() {
        val (root, warnings) = inferSchema(listOf(field(CASEREF)))
        assertEquals(json("""{"kind":"string","controls":[],"notes":[]}"""), root.prop("caseRef").toJson())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a bare condition makes a boolean and records the block that reads it`() {
        val (root) = inferSchema(listOf(cond(CS_ISENGLAND, listOf(ISENGLAND), listOf(field(COURT))), cond("cs_{!isWales}", listOf(ISWALES))))
        assertEquals(json("""{"kind":"boolean","controls":["cs_isEngland"],"notes":[]}"""), root.prop("isEngland").toJson())
        assertEquals(BOOLEAN, root.prop(ISWALES).kind)
        assertEquals(STRING, root.prop(COURT).kind)
    }

    @Test
    fun `dateFormat makes a date and keeps the input format`() {
        val (root) = inferSchema(
            listOf(field("{dateFormat(issueDate,'d MMMM yyyy','yyyy-MM-dd')}", listOf("issueDate")), field("{dateFormat(other,'d MMMM yyyy')}", listOf("other"))),
        )
        assertEquals(json("""{"kind":"date","controls":[],"notes":[],"inputFormat":"yyyy-MM-dd"}"""), root.prop("issueDate").toJson())
        assertEquals(json("""{"kind":"date","controls":[],"notes":[]}"""), root.prop("other").toJson())
    }

    @Test
    fun `typographic quotes are read as straight ones`() {
        assertEquals("'a' \"b\"", normaliseQuotes("‘a’ “b”"))
        val (root) = inferSchema(listOf(field("{dateFormat(d,‘d MMMM yyyy’,‘dd/MM/yyyy’)}", listOf("d"))))
        assertEquals(DD_MM_YYYY, (root.prop("d") as ScalarSchema).inputFormat)
    }

    @Test
    fun `dotted names nest into objects`() {
        val (root) = inferSchema(listOf(field("claimant.address.line1"), field(CLAIMANT_NAME)))
        assertEquals(OBJECT, root.prop(CLAIMANT).kind)
        assertEquals(mapOf("claimant.address.line1" to STRING, CLAIMANT_NAME to STRING), kinds(root))
    }

    @Test
    fun `a repeat is an array whose item holds what is read inside it`() {
        val (root) = inferSchema(listOf(rep(PARTIES, listOf(field("name"), cond("cs_isLead", listOf(ISLEAD))))))
        val parties = root.arr(PARTIES)
        assertEquals(listOf("name", ISLEAD), parties.item.properties.keys.toList())
        assertEquals(BOOLEAN, parties.item.prop(ISLEAD).kind)
        assertEquals(mapOf(PARTIES to ARRAY, "parties[].name" to STRING, "parties[].isLead" to BOOLEAN), kinds(root))
        assertEquals(Summary(fields = 2, booleans = 1, dates = 0, repeats = 1, strings = 1), summarise(root))
    }

    @Test
    fun `else branches are read in the enclosing scope`() {
        val (root) = inferSchema(listOf(cond("cs_hasNotes", listOf("hasNotes"), listOf(field("notes"), otherwise(listOf(field("fallback")))))))
        assertEquals(listOf("hasNotes", "notes", "fallback"), root.properties.keys.toList())
    }

    @Test
    fun `a name only tested for blank is weak, a later use decides its kind`() {
        val (root) = inferSchema(listOf(cond("cs_{!isBlank(x)}", listOf("x")), field("x")))
        assertEquals(STRING, root.prop("x").kind)
        assertEquals(listOf(BLANK), inferSchema(listOf(cond("cs_{!isBlank(y)}", listOf("y")))).root.prop("y").notes)
    }

    @Test
    fun `conflicting uses give warnings and a widened or kept kind`() {
        val widened = inferSchema(listOf(field("{dateFormat(d,'yyyy')}", listOf("d")), cond("cs_d", listOf("d"))))
        assertEquals(STRING, widened.root.prop("d").kind)
        assertEquals(listOf("\"d\" is used as both date and boolean; widened to string."), widened.warnings)

        val kept = inferSchema(listOf(field(CLAIMANT_NAME), field(CLAIMANT)))
        assertEquals(OBJECT, kept.root.prop(CLAIMANT).kind)
        assertEquals(listOf("\"claimant\" is used as both string and object; kept as object."), kept.warnings)

        val repeated = inferSchema(listOf(field(ITEMS), rep(ITEMS)))
        assertEquals(ARRAY, repeated.root.prop(ITEMS).kind)
        assertEquals(listOf("\"items\" is used as both string and a repeat; treated as a repeat."), repeated.warnings)
    }

    @Test
    fun `differing date input formats warn and keep the first`() {
        val (root, warnings) = inferSchema(
            listOf(field("{dateFormat(d,'yyyy','yyyy-MM-dd')}", listOf("d")), field("{dateFormat(d,'yyyy','dd/MM/yyyy')}", listOf("d"))),
        )
        assertEquals("yyyy-MM-dd", (root.prop("d") as ScalarSchema).inputFormat)
        assertEquals(1, warnings.size)
    }

    @Test
    fun `a repeat over a name that was only blank-tested replaces it without a warning`() {
        val (root, warnings) = inferSchema(listOf(cond("cs_{!isBlank(items)}", listOf(ITEMS), listOf(rep(ITEMS, listOf(field(LABEL)))))))
        assertEquals(ARRAY, root.prop(ITEMS).kind)
        assertEquals(emptyList<String>(), root.prop(ITEMS).notes)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `the blank note stays only while blank tests are the sole use`() {
        assertEquals(listOf(BLANK), inferSchema(listOf(blankTest("a"))).root.prop("a").notes)
        assertEquals(listOf(BLANK), inferSchema(listOf(blankTest("a"), blankTest("a"))).root.prop("a").notes)
    }

    @Test
    fun `a stronger use drops the blank note, whichever comes first`() {
        val dateUse = field(DATEFORMAT_D_D_MMMM_YYYY, listOf("d"))
        val afterDate = inferSchema(listOf(blankTest("d"), dateUse)).root.prop("d")
        assertEquals("date", afterDate.kind)
        assertEquals(emptyList<String>(), afterDate.notes)
        assertEquals(emptyList<String>(), inferSchema(listOf(field("f"), blankTest("f"))).root.prop("f").notes)
        assertEquals(emptyList<String>(), inferSchema(listOf(blankTest("f"), field("f"))).root.prop("f").notes)
        val nested = inferSchema(listOf(blankTest("p"), field("p.name")))
        assertEquals(OBJECT, nested.root.prop("p").kind)
        assertEquals(emptyList<String>(), nested.root.prop("p").notes)
        assertEquals(emptyList<String>(), nested.warnings)
        val repeated = inferSchema(listOf(blankTest(ITEMS), rep(ITEMS, listOf(field("x")))))
        assertEquals(emptyList<String>(), repeated.root.prop(ITEMS).notes)
        val reversed = inferSchema(listOf(rep(ITEMS, listOf(field("x"))), blankTest(ITEMS)))
        assertEquals(emptyList<String>(), reversed.root.prop(ITEMS).notes)
    }

    @Test
    fun `$root, $parent and $this resolve against the scope stack`() {
        val (root, warnings) = inferSchema(
            listOf(
                rep(
                    PARTIES,
                    listOf(field("name"), field("\$root.caseRef", listOf("\$root.caseRef")), field("\$parent.court.name", listOf("\$parent.court.name")), field("\$this.role", listOf("\$this.role"))),
                ),
            ),
        )
        assertEquals(listOf(CASEREF, COURT, PARTIES), root.properties.keys.sorted())
        assertEquals(STRING, root.obj(COURT).prop("name").kind)
        assertEquals(listOf("name", "role"), root.arr(PARTIES).item.properties.keys.sorted())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `$parent in a nested repeat is the next repeat out, and repeat targets take prefixes`() {
        val (root, warnings) = inferSchema(
            listOf(
                rep(
                    CASES,
                    listOf(
                        field("ref"),
                        rep(PARTIES, listOf(field("\$parent.ref", listOf("\$parent.ref")), field("\$parent.note", listOf("\$parent.note")), field("\$root.top", listOf("\$root.top")))),
                        repeat("rs_\$root.extras", listOf("\$root.extras"), listOf(field("x"))),
                    ),
                ),
            ),
        )
        val cases = root.arr(CASES).item
        assertEquals(listOf("note", PARTIES, "ref"), cases.properties.keys.sorted())
        assertEquals(emptyList<String>(), cases.arr(PARTIES).item.properties.keys.toList())
        assertEquals(STRING, root.prop("top").kind)
        assertEquals(ARRAY, root.prop(EXTRAS).kind)
        assertEquals(STRING, root.arr(EXTRAS).item.prop("x").kind)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a filtered repeat opens a scope, so $parent in it is the enclosing scope and the rest of the filter is read per item`() {
        val tree = listOf(repeat("rs_items.?[active]", listOf(ITEMS, "active"), listOf(field("\$parent.caseRef"), field("name"))))
        val (root, warnings, refs) = inferSchema(tree)
        assertEquals(listOf(CASEREF, ITEMS), root.properties.keys.sorted())
        assertEquals(listOf("active", "name"), root.arr(ITEMS).item.properties.keys.sorted())
        assertEquals(listOf(listOf(ITEMS, "items[].active"), listOf(CASEREF), listOf("items[].name")), paths(refs))
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `an unnamed repeat over no list opens a scope with no schema path, and $root still reaches out`() {
        val (root, warnings, refs) = inferSchema(listOf(repeat("rs_{x}", emptyList(), listOf(field("name"), field("\$root.top")))))
        assertEquals(listOf("top"), root.properties.keys.toList())
        assertEquals(listOf(listOf("top")), paths(refs))
        assertEquals(1, warnings.size)
    }

    @Test
    fun `an index reads an item of the list, and an index on $this is not placed`() {
        val (root, warnings, refs) = inferSchema(
            listOf(field("items[0].x"), field("tags[1]"), rep("rows", listOf(field("\$this[0].x"), field("\$this.y")))),
        )
        assertEquals(ARRAY, root.prop(ITEMS).kind)
        assertEquals(STRING, root.arr(ITEMS).item.prop("x").kind)
        assertEquals(ARRAY, root.prop("tags").kind)
        assertEquals(listOf("y"), root.arr("rows").item.properties.keys.toList())
        assertEquals(listOf("\"\$this[0].x\" in \"rs_rows\" indexes something that is not a list; ignored."), warnings)
        assertEquals(listOf(listOf("items[].x"), listOf("tags"), listOf("rows"), listOf("rows[].y")), paths(refs))
    }

    @Test
    fun `a repeat over $this index 0 names the instruction and the repeat it sits in, and lists what it holds`() {
        val (root, warnings) = inferSchema(
            listOf(rep(ITEMS, listOf(repeat("rs_\$this[0]", listOf("\$this[0]"), listOf(field(LABEL)))))),
        )
        assertEquals(emptyList<String>(), root.arr(ITEMS).item.properties.keys.toList())
        assertEquals(
            listOf("\"\$this[0]\" in \"rs_items\" indexes something that is not a list; ignored.", unplacedWarning("rs_\$this[0]", LABEL)),
            warnings,
        )
    }

    @Test
    fun `the same $this index 0 in two repeats gives one warning for each`() {
        val (_, warnings) = inferSchema(listOf(rep("a", listOf(field("\$this[0].x"))), rep("b", listOf(field("\$this[0].x")))))
        assertEquals(
            listOf(
                "\"\$this[0].x\" in \"rs_a\" indexes something that is not a list; ignored.",
                "\"\$this[0].x\" in \"rs_b\" indexes something that is not a list; ignored.",
            ),
            warnings,
        )
    }

    @Test
    fun `a bare $this at the top level is a whole scope, not an index`() {
        val (_, warnings) = inferSchema(listOf(field("\$this")))
        assertEquals(listOf("\"\$this\" names a whole scope, not a field; ignored."), warnings)
    }

    @Test
    fun `an index on a scope is an index, not a whole scope`() {
        val (_, warnings) = inferSchema(listOf(rep("tags", listOf(field("\$parent[0]"))), field("\$root")))
        assertEquals(
            listOf("\"\$parent[0]\" in \"rs_tags\" indexes something that is not a list; ignored.", "\"\$root\" names a whole scope, not a field; ignored."),
            warnings,
        )
    }

    @Test
    fun `a repeat over $parent at the top level still lists the names inside it`() {
        val (_, warnings) = inferSchema(listOf(repeat("rs_\$parent.list", listOf("\$parent.list"), listOf(field("x")))))
        assertEquals(listOf("`\$parent.list` is outside any repeat, so it is always empty.", unplacedWarning("rs_\$parent.list", "x")), warnings)
    }

    @Test
    fun `a repeat over a name already used as an object still lists the names inside it`() {
        val (_, warnings) = inferSchema(listOf(field("a.b"), repeat("rs_a", listOf("a"), listOf(field("x")))))
        assertEquals(listOf("\"a\" is used as both an object and a repeat; its repeat rows are ignored.", unplacedWarning("rs_a", "x")), warnings)
    }

    @Test
    fun `a repeat nested in a repeat over rs_items index 0 adds no warning of its own`() {
        val (_, warnings) = inferSchema(
            listOf(repeat("rs_items[0]", listOf(ITEMS_0), listOf(repeat("rs_sub", listOf("sub"), listOf(field("y")))))),
        )
        assertEquals(listOf("\"rs_items[0]\" repeats over an item of the list \"items\", and the schema doesn't model a list inside a list."), warnings)
    }

    @Test
    fun `names written with spaces around the dot are recognised in conditions, dates, blank tests and repeat targets`() {
        val (root) = inferSchema(
            listOf(
                cond("cs_\$root . flag2", listOf("\$root.flag2")),
                cond("cs_{ !\$root . flag3 }", listOf("\$root.flag3")),
                field("{dateFormat(\$root . d, 'd MMMM yyyy', 'yyyy-MM-dd')}", listOf("\$root.d")),
                field("{isBlank(\$root . b)}", listOf("\$root.b")),
                repeat("rs_\$root . extras", listOf("\$root.extras"), listOf(field("\$this . id", listOf("\$this.id")))),
            ),
        )
        assertEquals(BOOLEAN, root.prop("flag2").kind)
        assertEquals(BOOLEAN, root.prop("flag3").kind)
        assertEquals("date", root.prop("d").kind)
        assertEquals("yyyy-MM-dd", (root.prop("d") as ScalarSchema).inputFormat)
        assertEquals(STRING, root.prop("b").kind)
        assertEquals(ARRAY, root.prop(EXTRAS).kind)
        assertEquals(STRING, root.arr(EXTRAS).item.prop("id").kind)
    }

    @Test
    fun `a conflict warns once, by resolved path, across spellings`() {
        val (_, warnings) = inferSchema(
            listOf(
                field("{dateFormat(x, 'd MMMM yyyy', 'yyyy-MM-dd')}", listOf("x")),
                field("{dateFormat(\$root.x, 'd MMMM yyyy', 'dd-MM-yyyy')}", listOf("\$root.x")),
                field("{dateFormat(\$root . x, 'd MMMM yyyy', 'dd-MM-yyyy')}", listOf("\$root.x")),
            ),
        )
        assertEquals(listOf("\"x\" is read as a date in more than one input format (yyyy-MM-dd, dd-MM-yyyy); using yyyy-MM-dd."), warnings)
    }

    @Test
    fun `the error index paths are all schema paths, in every scope`() {
        val tree = listOf(
            field("a.b"),
            rep(CASES, listOf(rep("\$this.parties", listOf(field("\$parent.ref"), field("\$root.top"), field("\$this.n"))))),
            repeat("rs_cases.?[x]", listOf(CASES, "x"), listOf(field("\$parent.y"))),
        )
        val (root, _, refs) = inferSchema(tree)
        val known = nodePaths(root).toSet()
        for (r in refs) for (p in r.paths) assertTrue(p in known, p)
    }

    @Test
    fun `an else_ condition reads its names like a cs_ condition, and a bare else_ reads nothing`() {
        fun elseIf(text: String, dataRefs: List<String>, children: List<InstructionNode> = emptyList()): InstructionNode = Node("else", text, dataRefs, children)
        val (root, _, refs) = inferSchema(
            listOf(
                cond(
                    CS_ISENGLAND,
                    listOf(ISENGLAND),
                    listOf(elseIf("else_isWales", listOf(ISWALES), listOf(field("w"))), elseIf("else_{n = 1}", listOf("n")), elseIf("else_", emptyList())),
                ),
            ),
        )
        assertEquals(BOOLEAN, root.prop(ISWALES).kind)
        assertEquals(listOf("else_isWales"), root.prop(ISWALES).controls)
        assertEquals(STRING, root.prop("n").kind)
        assertEquals(listOf(listOf(ISENGLAND), listOf(ISWALES), listOf("w"), listOf("n")), paths(refs))
    }

    @Test
    fun `refs hold only schema paths`() {
        val (root, _, refs) = inferSchema(
            listOf(
                cond("cs_address", listOf(ADDRESS)),
                field("{address.line1}", listOf(ADDRESS_LINE1)),
                rep(ITEMS, listOf(field("{items.x}", listOf("items.x")))),
                repeat("rs_items", listOf(ITEMS)),
            ),
        )
        val known = nodePaths(root).toSet()
        for (r in refs) for (p in r.paths) assertTrue(p in known, p)
        assertTrue(refs.all { it.paths.isNotEmpty() })
        val objectRepeat = inferSchema(listOf(cond("cs_a", listOf("a")), field("a.b"), repeat("rs_a", listOf("a"))))
        assertEquals(listOf("cs_a", "a.b", "rs_a"), objectRepeat.refs.map { it.text })
    }

    @Test
    fun `$parent outside any repeat reads nothing`() {
        val (root, warnings, refs) = inferSchema(listOf(field("{\$parent.x}", listOf("\$parent.x")), field("y")))
        assertEquals(listOf("y"), root.properties.keys.toList())
        assertEquals(listOf("`\$parent.x` is outside any repeat, so it is always empty."), warnings)
        assertEquals(listOf(listOf("y")), paths(refs))
    }

    @Test
    fun `$parent inside a repeat that has no schema path reads nothing`() {
        val (root, warnings) = inferSchema(
            listOf(
                repeat(
                    "rs_{foo()}",
                    emptyList(),
                    listOf(repeat("rs_\$root.agents", listOf("\$root.agents"), listOf(field("{\$parent.x}", listOf("\$parent.x"))))),
                ),
            ),
        )
        assertEquals(listOf("agents"), root.properties.keys.toList())
        assertEquals(emptyList<String>(), root.arr("agents").item.properties.keys.toList())
        assertEquals(listOf("\"rs_{foo()}\" repeats over something the schema can't place, so the names inside it (\$parent.x) are not in the form"), warnings)
    }

    @Test
    fun `method arguments in an unnamed repeat are read in the enclosing scope, filter bodies per item`() {
        val sub = inferSchema(listOf(repeat("rs_{items.subList(0, maxRows)}", listOf(ITEMS, "maxRows"))))
        assertEquals(mapOf(ITEMS to ARRAY, "maxRows" to STRING), kinds(sub.root))
        val mixed = inferSchema(listOf(repeat("rs_{items.?[kind == \$root.want].subList(0, max)}", listOf(ITEMS, "kind", "\$root.want", "max"))))
        assertEquals(mapOf(ITEMS to ARRAY, "items[].kind" to STRING, "want" to STRING, "max" to STRING), kinds(mixed.root))
    }

    @Test
    fun `a scalar read as a list warns the same way however it is spelled`() {
        for (second in listOf(field(ITEMS_0_NAME), rep(ITEMS))) {
            val (root, warnings) = inferSchema(listOf(cond("cs_items", listOf(ITEMS)), second))
            assertEquals(ARRAY, root.prop(ITEMS).kind)
            assertEquals(emptyList<String>(), warnings)
        }
        val (_, warnings) = inferSchema(listOf(field(ITEMS), field(ITEMS_0_NAME)))
        assertEquals(listOf("\"items\" is used as both string and a repeat; treated as a repeat."), warnings)
        assertEquals(emptyList<String>(), inferSchema(listOf(cond("cs_{!isBlank(items)}", listOf(ITEMS)), field(ITEMS_0_NAME))).warnings)
    }

    @Test
    fun `a method call after a name in a filter body leaves the name per item`() {
        val size = inferSchema(listOf(repeat("rs_{cases.?[parties.size() > 0]}", listOf(CASES, PARTIES))))
        assertEquals(mapOf(CASES to ARRAY, "cases[].parties" to STRING), kinds(size.root))
        val equals = inferSchema(listOf(repeat("rs_{cases.?[type.equals('X')]}", listOf(CASES, "type"))))
        assertEquals(mapOf(CASES to ARRAY, "cases[].type" to STRING), kinds(equals.root))
        val outer = inferSchema(listOf(repeat("rs_{cases.subList(0, rows.size())}", listOf(CASES, "rows"))))
        assertEquals(mapOf(CASES to ARRAY, "rows" to STRING), kinds(outer.root))
    }

    @Test
    fun `names inside an unnamed repeat over an unplaceable list are warned about once, not dropped silently`() {
        val (root, warnings, refs) = inferSchema(
            listOf(repeat("rs_{\$list}", emptyList(), listOf(field("name"), rep("inner", listOf(field("x"))), field("\$root.top"), field("\$this.role")))),
        )
        assertEquals(listOf("top"), root.properties.keys.toList())
        assertEquals(listOf(unplacedWarning("rs_{\$list}", "name, inner, x, \$this.role")), warnings)
        assertEquals(listOf(listOf("top")), paths(refs))
    }

    @Test
    fun `$parent in an unplaceable repeat reads the real enclosing scope, and names in a repeat header count`() {
        val (root, warnings) = inferSchema(
            listOf(rep(CASES, listOf(repeat("rs_{\$list}", emptyList(), listOf(field("\$parent.ref"), field("a")))))),
        )
        assertEquals(listOf("ref"), root.arr(CASES).item.properties.keys.toList())
        assertEquals(1, warnings.size)
        assertTrue(Regex("\\(a\\)").containsMatchIn(warnings[0]))
        val header = inferSchema(listOf(repeat("rs_{\$list.?[flag]}", listOf("flag"))))
        assertEquals(listOf(unplacedWarning("rs_{\$list.?[flag]}", "flag")), header.warnings)
    }

    @Test
    fun `refs keep an object or array path that a name widened`() {
        val (_, _, refs) = inferSchema(listOf(cond("cs_address", listOf(ADDRESS)), field("{address.line1}", listOf(ADDRESS_LINE1))))
        assertEquals(listOf(listOf(ADDRESS), listOf(ADDRESS_LINE1)), paths(refs))
    }

    @Test
    fun `a condition on an indexed name records its control on the list`() {
        val (root) = inferSchema(listOf(cond("cs_items[0]", listOf(ITEMS_0))))
        assertEquals(listOf("cs_items[0]"), root.prop(ITEMS).controls)
        val expr = inferSchema(listOf(cond("cs_{items[0] == 1}", listOf(ITEMS_0))))
        assertEquals(listOf("cs_{items[0] == 1}"), expr.root.prop(ITEMS).controls)
    }

    @Test
    fun `a prefix is only a prefix when no name character follows it`() {
        assertNull(resolveRef(listOf("", "a[]"), "\$thisIsMine.x"))
        assertNull(resolveRef(listOf("", "a[]"), "\$parentCase.x"))
        assertEquals("x", resolveRef(listOf("", "a[]"), "\$parent.x"))
        assertEquals("a[].x", resolveRef(listOf("", "a[]"), "\$this.x"))
        val (root) = inferSchema(listOf(rep("a", listOf(field("\$thisIsMine.x"), field("\$parentCase.x")))))
        assertEquals(mapOf("a" to ARRAY), kinds(root))
    }

    @Test
    fun `a repeat over an indexed element marks the list, warns, and treats the children as unplaceable`() {
        val (root, warnings) = inferSchema(listOf(repeat("rs_items[0]", listOf(ITEMS_0), listOf(field("x")))))
        assertEquals(mapOf(ITEMS to ARRAY), kinds(root))
        assertEquals(listOf("\"rs_items[0]\" repeats over an item of the list \"items\", and the schema doesn't model a list inside a list."), warnings)
    }

    @Test
    fun `refs false skips the instruction index`() {
        val tree = listOf(field("a"), rep("rows", listOf(field("b"))))
        assertEquals(emptyList<InstructionRefs>(), inferSchema(tree, refs = false).refs)
        assertEquals(inferSchema(tree).root.toJson(), inferSchema(tree, refs = false).root.toJson())
    }

    @Test
    fun `a later date use that names an input format fills one the first left out, and never removes one`() {
        val named = inferSchema(listOf(field(DATEFORMAT_D_D_MMMM_YYYY, listOf("d")), field("{dateFormat(d,'d MMM','dd/MM/yyyy')}", listOf("d"))))
        assertEquals(DD_MM_YYYY, (named.root.prop("d") as ScalarSchema).inputFormat)
        assertEquals(emptyList<String>(), named.warnings)
        val kept = inferSchema(listOf(field("{dateFormat(d,'d MMM','dd/MM/yyyy')}", listOf("d")), field(DATEFORMAT_D_D_MMMM_YYYY, listOf("d"))))
        assertEquals(DD_MM_YYYY, (kept.root.prop("d") as ScalarSchema).inputFormat)
    }

    @Test
    fun `cr_ rows, repeats named twice, nested and dotted repeats, comments and boolean tests of lists and objects`() {
        assertEquals(
            json("""{"kind":"boolean","controls":["cr_hasRow"],"notes":[]}"""),
            inferSchema(listOf(cond("cr_hasRow", listOf("hasRow")))).root.prop("hasRow").toJson(),
        )
        assertEquals(
            mapOf("rows" to ARRAY, "rows[].a" to STRING, "rows[].b" to STRING),
            kinds(inferSchema(listOf(rep("rows", listOf(field("a"))), rep("rows", listOf(field("b"))))).root),
        )
        assertEquals(
            mapOf(
                "claim.parties" to ARRAY,
                "claim.parties[].name" to STRING,
                "claim.parties[].docs" to ARRAY,
                "claim.parties[].docs[].title" to STRING,
            ),
            kinds(inferSchema(listOf(rep("claim.parties", listOf(field("name"), rep("docs", listOf(field("title"))))))).root),
        )
        assertTrue(inferSchema(listOf(Node("comment", "/* note */", emptyList()))).root.properties.isEmpty())
        val tested = inferSchema(listOf(cond("cs_rows", listOf("rows")), rep("rows", listOf(field("a"))), cond("cs_obj", listOf("obj")), field("obj.x")))
        assertEquals(ARRAY, tested.root.prop("rows").kind)
        assertEquals(OBJECT, tested.root.prop("obj").kind)
        assertEquals(emptyList<String>(), tested.warnings)
    }

    @Test
    fun `a date used as a string widens without its input format, and a repeated conflict warns once`() {
        val (root, warnings) = inferSchema(listOf(field("{dateFormat(d,'yyyy','yyyy-MM-dd')}", listOf("d")), field("d"), field("d")))
        assertEquals(json("""{"kind":"string","controls":[],"notes":[]}"""), root.prop("d").toJson())
        assertEquals(1, warnings.size)
    }

    @Test
    fun `the schema serialises to the JSON shape the webview reads`() {
        val result = inferSchema(listOf(cond(CS_ISENGLAND, listOf(ISENGLAND)), rep(ITEMS, listOf(field(LABEL)))))
        assertEquals(
            json(
                """{"root":{"kind":"object","controls":[],"notes":[],"properties":{
                "isEngland":{"kind":"boolean","controls":["cs_isEngland"],"notes":[]},
                "items":{"kind":"array","controls":[],"notes":[],"item":{"kind":"object","controls":[],"notes":[],"properties":{
                "label":{"kind":"string","controls":[],"notes":[]}}}}}},"warnings":[]}""",
            ),
            result.toJson(),
        )
        assertEquals(listOf("root", "warnings"), result.toJson().keys.toList())
    }
}
