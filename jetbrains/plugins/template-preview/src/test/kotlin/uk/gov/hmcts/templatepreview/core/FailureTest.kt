package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.docmosis.InstructionNode
import uk.gov.hmcts.docmosis.inferSchema
import uk.gov.hmcts.docmosis.nodePaths

private const val CASEREF = "caseRef"
private const val CS_ADDRESS = "cs_address"
private const val ITEMS = "items"
private const val PARTIES = "parties"
private const val WORD_DOCUMENT_XML = "word/document.xml"
private const val NAME = "{name}"

private const val BAD_EXPRESSION =
    "render failed (HTTP 400):\nUnable to evaluate field expression [status +]:Unexpected end in expression: status +: <<{status +}>> (word/document.xml, paragraph 2)\nTemplate merge failed\n"

private const val TWO_ERRORS =
    "render failed (HTTP 400):\nTemplate merge failed\nUnmatched ending tag \"es_\": <<es_>> (word/header1.xml, paragraph 2)\nError in expression:Expression is invalid.: <<status = \"A\">> (word/document.xml, word/document.xml, paragraph 2)\n"

class FailureTest {
    private fun failure(instruction: String) = RenderFailureLine("r", instruction, WORD_DOCUMENT_XML, "paragraph 1")

    @Test
    fun `reads the reason, instruction, part and place from a dtsse-doc-render merge error`() {
        assertEquals(
            listOf(
                RenderFailureLine(
                    "Unable to evaluate field expression [status +]:Unexpected end in expression: status +",
                    "{status +}",
                    WORD_DOCUMENT_XML,
                    "paragraph 2",
                ),
            ),
            parseRenderFailures(BAD_EXPRESSION),
        )
    }

    @Test
    fun `reads every error`() {
        assertEquals(
            listOf(
                RenderFailureLine("Unmatched ending tag \"es_\"", "es_", "word/header1.xml", "paragraph 2"),
                RenderFailureLine("Error in expression:Expression is invalid.", "status = \"A\"", WORD_DOCUMENT_XML, "word/document.xml, paragraph 2"),
            ),
            parseRenderFailures(TWO_ERRORS),
        )
    }

    @Test
    fun `returns nothing for errors that name no instruction`() {
        assertEquals(
            emptyList<RenderFailureLine>(),
            parseRenderFailures(
                "render failed (HTTP 400):\nMismatched sections.  Expecting section end for section \"flag\" but end is for section \"other\" (word/document.xml, paragraph 2)\nTemplate merge failed\n",
            ),
        )
        assertEquals(emptyList<RenderFailureLine>(), parseRenderFailures("render failed (HTTP 502):\nbad gateway"))
        assertEquals(emptyList<RenderFailureLine>(), parseRenderFailures(""))
    }

    private val tree =
        listOf(
            field("{status +}", listOf("status")),
            field("name"),
            cond("cs_{ready}", listOf("ready")),
            rep(ITEMS, listOf(field("{dateFormat(due,'d MMMM yyyy','yyyy-MM-dd')}", listOf("due")))),
            field("{dateFormat(issueDate,‘d MMMM yyyy’,‘dd-MM-yyyy’)}", listOf("issueDate")),
        )
    private val index = inferSchema(tree).refs

    @Test
    fun `finds the field behind the failing instruction`() {
        assertEquals(listOf("status"), fieldsForFailure(parseRenderFailures(BAD_EXPRESSION)[0], index))
    }

    @Test
    fun `ignores curly versus straight quotes and spacing`() {
        assertEquals(listOf("issueDate"), fieldsForFailure(failure("{dateFormat(issueDate, 'd MMMM yyyy', 'dd-MM-yyyy')}"), index))
    }

    @Test
    fun `scopes fields inside a repeat to the row path`() {
        assertEquals(listOf("items[].due"), fieldsForFailure(failure("{dateFormat(due,'d MMMM yyyy','yyyy-MM-dd')}"), index))
    }

    @Test
    fun `returns nothing when no instruction matches`() {
        assertEquals(emptyList<String>(), fieldsForFailure(failure("{somethingElse}"), index))
    }

    private val scoped =
        inferSchema(
            listOf(
                field("{caseRef}", listOf(CASEREF)),
                rep(
                    PARTIES,
                    listOf(
                        field("{\$root.caseRef}", listOf("\$root.caseRef")),
                        field("{\$this.role}", listOf("\$this.role")),
                        field(NAME, listOf("name")),
                        rep(
                            "addresses",
                            listOf(
                                field("{\$parent.role}", listOf("\$parent.role")),
                                field("{\$root.court.name}", listOf("\$root.court.name")),
                                field("{\$this.line}", listOf("\$this.line")),
                            ),
                        ),
                    ),
                ),
                field("{court.name}", listOf("court.name")),
                rep("\$root.agents", listOf(field("{\$this.id}", listOf("\$this.id")), field("{\$parent.caseRef}", listOf("\$parent.caseRef")))),
            ),
        ).refs

    private fun pathsFor(text: String) = scoped.firstOrNull { it.text == text }?.paths

    @Test
    fun `the error index resolves root from inside a repeat`() {
        assertEquals(listOf(CASEREF), pathsFor("{\$root.caseRef}"))
        assertEquals(listOf("court.name"), pathsFor("{\$root.court.name}"))
    }

    @Test
    fun `the error index resolves this and bare names to the current scope`() {
        assertEquals(listOf("parties[].role"), pathsFor("{\$this.role}"))
        assertEquals(listOf("parties[].name"), pathsFor(NAME))
        assertEquals(listOf("parties[].addresses[].line"), pathsFor("{\$this.line}"))
    }

    @Test
    fun `the error index resolves parent to the enclosing scope, and to the root at the top level`() {
        assertEquals(listOf("parties[].role"), pathsFor("{\$parent.role}"))
        assertEquals(listOf(CASEREF), pathsFor("{\$parent.caseRef}"))
    }

    @Test
    fun `the error index resolves a root repeat target`() {
        assertEquals(listOf("agents[].id"), pathsFor("{\$this.id}"))
    }

    private val agreement: Map<String, List<InstructionNode>> =
        linkedMapOf(
            "a filtered repeat" to
                listOf(
                    TestNode(
                        "repeat",
                        "rs_items.?[active]",
                        listOf(ITEMS, "active"),
                        listOf(field("{\$parent.caseRef}", listOf("\$parent.caseRef")), field(NAME, listOf("name"))),
                    ),
                ),
            "an index on the current item" to listOf(rep(PARTIES, listOf(field("{\$this[0].x}", listOf("\$this[0].x"))))),
            "spaced prefixes" to
                listOf(
                    cond("cs_\$root . flag2", listOf("\$root . flag2")),
                    rep("\$root . agents", listOf(field("{\$this . id}", listOf("\$this . id")))),
                ),
            "nested repeats" to
                listOf(
                    rep(
                        "cases",
                        listOf(rep(PARTIES, listOf(field("{\$parent.ref}", listOf("\$parent.ref")), field("{\$root.top}", listOf("\$root.top"))))),
                    ),
                ),
            "an indexed name" to listOf(field("{items[0].name}", listOf("items[0].name")), field("{tags[1]}", listOf("tags[1]"))),
        )

    @Test
    fun `the error index and the schema agree - only schema paths are reported`() {
        for ((name, nodes) in agreement) {
            val (root, _, refs) = inferSchema(nodes)
            val known = nodePaths(root).toSet()
            for (entry in refs) for (path in entry.paths) assertTrue(path in known, "$name: $path")
        }
    }

    @Test
    fun `reads parent in a filtered repeat as the enclosing scope`() {
        val refs = inferSchema(agreement.getValue("a filtered repeat")).refs
        assertEquals(listOf(CASEREF), refs.first { it.text == "{\$parent.caseRef}" }.paths)
        assertEquals(listOf("items[].name"), refs.first { it.text == NAME }.paths)
    }

    @Test
    fun `maps an index on a name to an item of the list`() {
        val refs = inferSchema(agreement.getValue("an indexed name")).refs
        assertEquals(listOf(listOf("items[].name"), listOf("tags")), refs.map { it.paths })
    }

    @Test
    fun `keeps the control of a condition on an indexed name`() {
        val root = inferSchema(listOf(cond("cs_items[0]", listOf("items[0]")))).root
        assertEquals(listOf("cs_items[0]"), root.properties[ITEMS]?.controls)
    }

    private val withSchema =
        inferSchema(
            listOf(
                cond(CS_ADDRESS, listOf("address")),
                field("{address.line1}", listOf("address.line1")),
                cond("cs_rows", listOf("rows"), listOf(rep("rows", listOf(field("{a}", listOf("a")))))),
            ),
        )

    @Test
    fun `marks the leaf fields under an object that an instruction reads`() {
        assertEquals(listOf("address.line1"), fieldsForFailure(failure(CS_ADDRESS), withSchema.refs, withSchema.root))
    }

    @Test
    fun `marks the leaf fields under a list`() {
        assertEquals(listOf("rows[].a"), fieldsForFailure(failure("cs_rows"), withSchema.refs, withSchema.root))
    }

    @Test
    fun `keeps an object path as it is without the schema`() {
        assertEquals(listOf("address"), fieldsForFailure(failure(CS_ADDRESS), withSchema.refs))
    }
}
