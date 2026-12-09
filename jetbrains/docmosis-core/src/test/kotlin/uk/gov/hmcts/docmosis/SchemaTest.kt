package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
        val (root, warnings) = inferSchema(listOf(field("caseRef")))
        assertEquals(json("""{"kind":"string","controls":[],"notes":[]}"""), root.prop("caseRef").toJson())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a bare condition makes a boolean and records the block that reads it`() {
        val (root) = inferSchema(listOf(cond("cs_isEngland", listOf("isEngland"), listOf(field("court"))), cond("cs_{!isWales}", listOf("isWales"))))
        assertEquals(json("""{"kind":"boolean","controls":["cs_isEngland"],"notes":[]}"""), root.prop("isEngland").toJson())
        assertEquals("boolean", root.prop("isWales").kind)
        assertEquals("string", root.prop("court").kind)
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
        assertEquals("dd/MM/yyyy", (root.prop("d") as ScalarSchema).inputFormat)
    }

    @Test
    fun `dotted names nest into objects`() {
        val (root) = inferSchema(listOf(field("claimant.address.line1"), field("claimant.name")))
        assertEquals("object", root.prop("claimant").kind)
        assertEquals(mapOf("claimant.address.line1" to "string", "claimant.name" to "string"), kinds(root))
    }

    @Test
    fun `a repeat is an array whose item holds what is read inside it`() {
        val (root) = inferSchema(listOf(rep("parties", listOf(field("name"), cond("cs_isLead", listOf("isLead"))))))
        val parties = root.arr("parties")
        assertEquals(listOf("name", "isLead"), parties.item.properties.keys.toList())
        assertEquals("boolean", parties.item.prop("isLead").kind)
        assertEquals(mapOf("parties" to "array", "parties[].name" to "string", "parties[].isLead" to "boolean"), kinds(root))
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
        assertEquals("string", root.prop("x").kind)
        assertEquals(listOf(BLANK), inferSchema(listOf(cond("cs_{!isBlank(y)}", listOf("y")))).root.prop("y").notes)
    }

    @Test
    fun `conflicting uses give warnings and a widened or kept kind`() {
        val widened = inferSchema(listOf(field("{dateFormat(d,'yyyy')}", listOf("d")), cond("cs_d", listOf("d"))))
        assertEquals("string", widened.root.prop("d").kind)
        assertEquals(listOf("\"d\" is used as both date and boolean; widened to string."), widened.warnings)

        val kept = inferSchema(listOf(field("claimant.name"), field("claimant")))
        assertEquals("object", kept.root.prop("claimant").kind)
        assertEquals(listOf("\"claimant\" is used as both string and object; kept as object."), kept.warnings)

        val repeated = inferSchema(listOf(field("items"), rep("items")))
        assertEquals("array", repeated.root.prop("items").kind)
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
        val (root, warnings) = inferSchema(listOf(cond("cs_{!isBlank(items)}", listOf("items"), listOf(rep("items", listOf(field("label")))))))
        assertEquals("array", root.prop("items").kind)
        assertEquals(emptyList<String>(), root.prop("items").notes)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `the blank note stays only while blank tests are the sole use`() {
        assertEquals(listOf(BLANK), inferSchema(listOf(blankTest("a"))).root.prop("a").notes)
        assertEquals(listOf(BLANK), inferSchema(listOf(blankTest("a"), blankTest("a"))).root.prop("a").notes)
    }

    @Test
    fun `a stronger use drops the blank note, whichever comes first`() {
        val dateUse = field("{dateFormat(d,'d MMMM yyyy')}", listOf("d"))
        val afterDate = inferSchema(listOf(blankTest("d"), dateUse)).root.prop("d")
        assertEquals("date", afterDate.kind)
        assertEquals(emptyList<String>(), afterDate.notes)
        assertEquals(emptyList<String>(), inferSchema(listOf(field("f"), blankTest("f"))).root.prop("f").notes)
        assertEquals(emptyList<String>(), inferSchema(listOf(blankTest("f"), field("f"))).root.prop("f").notes)
        val nested = inferSchema(listOf(blankTest("p"), field("p.name")))
        assertEquals("object", nested.root.prop("p").kind)
        assertEquals(emptyList<String>(), nested.root.prop("p").notes)
        assertEquals(emptyList<String>(), nested.warnings)
        val repeated = inferSchema(listOf(blankTest("items"), rep("items", listOf(field("x")))))
        assertEquals(emptyList<String>(), repeated.root.prop("items").notes)
        val reversed = inferSchema(listOf(rep("items", listOf(field("x"))), blankTest("items")))
        assertEquals(emptyList<String>(), reversed.root.prop("items").notes)
    }

    @Test
    fun `$root, $parent and $this resolve against the scope stack`() {
        val (root, warnings) = inferSchema(
            listOf(
                rep(
                    "parties",
                    listOf(field("name"), field("\$root.caseRef", listOf("\$root.caseRef")), field("\$parent.court.name", listOf("\$parent.court.name")), field("\$this.role", listOf("\$this.role"))),
                ),
            ),
        )
        assertEquals(listOf("caseRef", "court", "parties"), root.properties.keys.sorted())
        assertEquals("string", root.obj("court").prop("name").kind)
        assertEquals(listOf("name", "role"), root.arr("parties").item.properties.keys.sorted())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `$parent in a nested repeat is the next repeat out, and repeat targets take prefixes`() {
        val (root, warnings) = inferSchema(
            listOf(
                rep(
                    "cases",
                    listOf(
                        field("ref"),
                        rep("parties", listOf(field("\$parent.ref", listOf("\$parent.ref")), field("\$parent.note", listOf("\$parent.note")), field("\$root.top", listOf("\$root.top")))),
                        repeat("rs_\$root.extras", listOf("\$root.extras"), listOf(field("x"))),
                    ),
                ),
            ),
        )
        val cases = root.arr("cases").item
        assertEquals(listOf("note", "parties", "ref"), cases.properties.keys.sorted())
        assertEquals(emptyList<String>(), cases.arr("parties").item.properties.keys.toList())
        assertEquals("string", root.prop("top").kind)
        assertEquals("array", root.prop("extras").kind)
        assertEquals("string", root.arr("extras").item.prop("x").kind)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a filtered repeat opens a scope, so $parent in it is the enclosing scope and the rest of the filter is read per item`() {
        val tree = listOf(repeat("rs_items.?[active]", listOf("items", "active"), listOf(field("\$parent.caseRef"), field("name"))))
        val (root, warnings, refs) = inferSchema(tree)
        assertEquals(listOf("caseRef", "items"), root.properties.keys.sorted())
        assertEquals(listOf("active", "name"), root.arr("items").item.properties.keys.sorted())
        assertEquals(listOf(listOf("items", "items[].active"), listOf("caseRef"), listOf("items[].name")), paths(refs))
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
        assertEquals("array", root.prop("items").kind)
        assertEquals("string", root.arr("items").item.prop("x").kind)
        assertEquals("array", root.prop("tags").kind)
        assertEquals(listOf("y"), root.arr("rows").item.properties.keys.toList())
        assertEquals(listOf("\"\$this[0].x\" in \"rs_rows\" indexes something that is not a list; ignored."), warnings)
        assertEquals(listOf(listOf("items[].x"), listOf("tags"), listOf("rows"), listOf("rows[].y")), paths(refs))
    }

    @Test
    fun `a repeat over $this index 0 names the instruction and the repeat it sits in, and lists what it holds`() {
        val (root, warnings) = inferSchema(
            listOf(rep("items", listOf(repeat("rs_\$this[0]", listOf("\$this[0]"), listOf(field("label")))))),
        )
        assertEquals(emptyList<String>(), root.arr("items").item.properties.keys.toList())
        assertEquals(
            listOf("\"\$this[0]\" in \"rs_items\" indexes something that is not a list; ignored.", unplacedWarning("rs_\$this[0]", "label")),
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
            listOf(repeat("rs_items[0]", listOf("items[0]"), listOf(repeat("rs_sub", listOf("sub"), listOf(field("y")))))),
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
        assertEquals("boolean", root.prop("flag2").kind)
        assertEquals("boolean", root.prop("flag3").kind)
        assertEquals("date", root.prop("d").kind)
        assertEquals("yyyy-MM-dd", (root.prop("d") as ScalarSchema).inputFormat)
        assertEquals("string", root.prop("b").kind)
        assertEquals("array", root.prop("extras").kind)
        assertEquals("string", root.arr("extras").item.prop("id").kind)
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
            rep("cases", listOf(rep("\$this.parties", listOf(field("\$parent.ref"), field("\$root.top"), field("\$this.n"))))),
            repeat("rs_cases.?[x]", listOf("cases", "x"), listOf(field("\$parent.y"))),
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
                    "cs_isEngland",
                    listOf("isEngland"),
                    listOf(elseIf("else_isWales", listOf("isWales"), listOf(field("w"))), elseIf("else_{n = 1}", listOf("n")), elseIf("else_", emptyList())),
                ),
            ),
        )
        assertEquals("boolean", root.prop("isWales").kind)
        assertEquals(listOf("else_isWales"), root.prop("isWales").controls)
        assertEquals("string", root.prop("n").kind)
        assertEquals(listOf(listOf("isEngland"), listOf("isWales"), listOf("w"), listOf("n")), paths(refs))
    }

    @Test
    fun `refs hold only schema paths`() {
        val (root, _, refs) = inferSchema(
            listOf(
                cond("cs_address", listOf("address")),
                field("{address.line1}", listOf("address.line1")),
                rep("items", listOf(field("{items.x}", listOf("items.x")))),
                repeat("rs_items", listOf("items")),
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
        val sub = inferSchema(listOf(repeat("rs_{items.subList(0, maxRows)}", listOf("items", "maxRows"))))
        assertEquals(mapOf("items" to "array", "maxRows" to "string"), kinds(sub.root))
        val mixed = inferSchema(listOf(repeat("rs_{items.?[kind == \$root.want].subList(0, max)}", listOf("items", "kind", "\$root.want", "max"))))
        assertEquals(mapOf("items" to "array", "items[].kind" to "string", "want" to "string", "max" to "string"), kinds(mixed.root))
    }

    @Test
    fun `a scalar read as a list warns the same way however it is spelled`() {
        for (second in listOf(field("items[0].name"), rep("items"))) {
            val (root, warnings) = inferSchema(listOf(cond("cs_items", listOf("items")), second))
            assertEquals("array", root.prop("items").kind)
            assertEquals(emptyList<String>(), warnings)
        }
        val (_, warnings) = inferSchema(listOf(field("items"), field("items[0].name")))
        assertEquals(listOf("\"items\" is used as both string and a repeat; treated as a repeat."), warnings)
        assertEquals(emptyList<String>(), inferSchema(listOf(cond("cs_{!isBlank(items)}", listOf("items")), field("items[0].name"))).warnings)
    }

    @Test
    fun `a method call after a name in a filter body leaves the name per item`() {
        val size = inferSchema(listOf(repeat("rs_{cases.?[parties.size() > 0]}", listOf("cases", "parties"))))
        assertEquals(mapOf("cases" to "array", "cases[].parties" to "string"), kinds(size.root))
        val equals = inferSchema(listOf(repeat("rs_{cases.?[type.equals('X')]}", listOf("cases", "type"))))
        assertEquals(mapOf("cases" to "array", "cases[].type" to "string"), kinds(equals.root))
        val outer = inferSchema(listOf(repeat("rs_{cases.subList(0, rows.size())}", listOf("cases", "rows"))))
        assertEquals(mapOf("cases" to "array", "rows" to "string"), kinds(outer.root))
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
            listOf(rep("cases", listOf(repeat("rs_{\$list}", emptyList(), listOf(field("\$parent.ref"), field("a")))))),
        )
        assertEquals(listOf("ref"), root.arr("cases").item.properties.keys.toList())
        assertEquals(1, warnings.size)
        assertTrue(Regex("\\(a\\)").containsMatchIn(warnings[0]))
        val header = inferSchema(listOf(repeat("rs_{\$list.?[flag]}", listOf("flag"))))
        assertEquals(listOf(unplacedWarning("rs_{\$list.?[flag]}", "flag")), header.warnings)
    }

    @Test
    fun `refs keep an object or array path that a name widened`() {
        val (_, _, refs) = inferSchema(listOf(cond("cs_address", listOf("address")), field("{address.line1}", listOf("address.line1"))))
        assertEquals(listOf(listOf("address"), listOf("address.line1")), paths(refs))
    }

    @Test
    fun `a condition on an indexed name records its control on the list`() {
        val (root) = inferSchema(listOf(cond("cs_items[0]", listOf("items[0]"))))
        assertEquals(listOf("cs_items[0]"), root.prop("items").controls)
        val expr = inferSchema(listOf(cond("cs_{items[0] == 1}", listOf("items[0]"))))
        assertEquals(listOf("cs_{items[0] == 1}"), expr.root.prop("items").controls)
    }

    @Test
    fun `a prefix is only a prefix when no name character follows it`() {
        assertNull(resolveRef(listOf("", "a[]"), "\$thisIsMine.x"))
        assertNull(resolveRef(listOf("", "a[]"), "\$parentCase.x"))
        assertEquals("x", resolveRef(listOf("", "a[]"), "\$parent.x"))
        assertEquals("a[].x", resolveRef(listOf("", "a[]"), "\$this.x"))
        val (root) = inferSchema(listOf(rep("a", listOf(field("\$thisIsMine.x"), field("\$parentCase.x")))))
        assertEquals(mapOf("a" to "array"), kinds(root))
    }

    @Test
    fun `a repeat over an indexed element marks the list, warns, and treats the children as unplaceable`() {
        val (root, warnings) = inferSchema(listOf(repeat("rs_items[0]", listOf("items[0]"), listOf(field("x")))))
        assertEquals(mapOf("items" to "array"), kinds(root))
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
        val named = inferSchema(listOf(field("{dateFormat(d,'d MMMM yyyy')}", listOf("d")), field("{dateFormat(d,'d MMM','dd/MM/yyyy')}", listOf("d"))))
        assertEquals("dd/MM/yyyy", (named.root.prop("d") as ScalarSchema).inputFormat)
        assertEquals(emptyList<String>(), named.warnings)
        val kept = inferSchema(listOf(field("{dateFormat(d,'d MMM','dd/MM/yyyy')}", listOf("d")), field("{dateFormat(d,'d MMMM yyyy')}", listOf("d"))))
        assertEquals("dd/MM/yyyy", (kept.root.prop("d") as ScalarSchema).inputFormat)
    }

    @Test
    fun `cr_ rows, repeats named twice, nested and dotted repeats, comments and boolean tests of lists and objects`() {
        assertEquals(
            json("""{"kind":"boolean","controls":["cr_hasRow"],"notes":[]}"""),
            inferSchema(listOf(cond("cr_hasRow", listOf("hasRow")))).root.prop("hasRow").toJson(),
        )
        assertEquals(
            mapOf("rows" to "array", "rows[].a" to "string", "rows[].b" to "string"),
            kinds(inferSchema(listOf(rep("rows", listOf(field("a"))), rep("rows", listOf(field("b"))))).root),
        )
        assertEquals(
            mapOf(
                "claim.parties" to "array",
                "claim.parties[].name" to "string",
                "claim.parties[].docs" to "array",
                "claim.parties[].docs[].title" to "string",
            ),
            kinds(inferSchema(listOf(rep("claim.parties", listOf(field("name"), rep("docs", listOf(field("title"))))))).root),
        )
        assertTrue(inferSchema(listOf(Node("comment", "/* note */", emptyList()))).root.properties.isEmpty())
        val tested = inferSchema(listOf(cond("cs_rows", listOf("rows")), rep("rows", listOf(field("a"))), cond("cs_obj", listOf("obj")), field("obj.x")))
        assertEquals("array", tested.root.prop("rows").kind)
        assertEquals("object", tested.root.prop("obj").kind)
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
        val result = inferSchema(listOf(cond("cs_isEngland", listOf("isEngland")), rep("items", listOf(field("label")))))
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
