package uk.gov.hmcts.docmosis

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val AMOUNT = "amount"
private const val CONDITION = "condition"
private const val NOTES = "notes"
private const val WORD_DOCUMENT_XML = "word/document.xml"
private const val WORD_HEADER1_XML = "word/header1.xml"

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun p(vararg runs: String) = "<w:p>${runs.joinToString("") { "<w:r><w:t xml:space=\"preserve\">${esc(it)}</w:t></w:r>" }}</w:p>"

private fun row(vararg cells: String) = "<w:tr>${cells.joinToString("") { "<w:tc>${p(it)}</w:tc>" }}</w:tr>"

private fun doc(vararg body: String) =
    "<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>${body.joinToString("")}</w:body></w:document>"

internal val DOCUMENT =
    doc(
        p("Reference: <<caseRef>>"),
        p("Issued <<{dateFormat(issueDate,'d MMMM yyyy','yyyy-MM-dd')}>>"),
        p("<<cs_{!isBlank(notes)}>>"),
        p("Notes: <<notes>>"),
        p("<<else>>"),
        p("No notes for <<claimant>>"),
        p("<<es_>>"),
        "<w:tbl>",
        row("<<cr_showAmount>>", ""),
        row("Amount", "<<amount>>"),
        row("<<er_>>", ""),
        row("<<rr_items>>", ""),
        row("<<label>>", "<<{items.size() > 1 && ‘x’ != kind}>>"),
        row("<<er_>>", ""),
        "</w:tbl>",
        p("<<rs_parties>>"),
        p("<<name>> <<cs_{address != null}>><<address.line1>><<es_>>"),
        p("<<es_>>"),
        p("<</* reviewer note */>>"),
    )
internal val HEADER = doc(p("<<op:headerTitle>>"))
internal val TEMPLATE = Template("", listOf(TemplatePart(WORD_DOCUMENT_XML, DOCUMENT), TemplatePart(WORD_HEADER1_XML, HEADER)))

private fun single(xml: String) = Template("", listOf(TemplatePart(WORD_DOCUMENT_XML, xml)))

private data class Sum(val type: String, val text: String, val dataRefs: List<String>, val row: Boolean, val children: List<Sum>)

private fun summarise(n: TreeNode): Sum = Sum(n.type, n.text, n.dataRefs, n.row == true, n.children.map(::summarise))

private fun summarise(parts: List<PartTree>) = parts.map { it.part to it.children.map(::summarise) }

private fun f(text: String, vararg refs: String) = Sum("field", text, refs.toList(), false, emptyList())

private const val CONTENT_TYPES = "<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"></Types>"
private const val RELS = "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"></Relationships>"

private fun write(file: Path, body: String) {
    Files.createDirectories(file.parent)
    Files.writeString(file, body)
}

private fun run(cwd: Path?, vararg cmd: String): ByteArray {
    val builder = ProcessBuilder(*cmd).redirectError(ProcessBuilder.Redirect.DISCARD)
    if (cwd != null) builder.directory(cwd.toFile())
    val process = builder.start()
    val out = process.inputStream.readAllBytes()
    check(process.waitFor() == 0) { "${cmd.toList()} failed" }
    return out
}

private fun hasTool(name: String) = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator).any { Files.isExecutable(Path.of(it, name)) }

class DocxTest {
    @Test
    fun `instructionTree nests blocks, puts the else branch under its condition and derives dataRefs`() {
        val (body, header) = Docx.instructionTree(TEMPLATE)
        assertEquals(WORD_DOCUMENT_XML, body.part)
        val expected =
            listOf(
                f("caseRef", "caseRef"),
                f("{dateFormat(issueDate,'d MMMM yyyy','yyyy-MM-dd')}", "issueDate"),
                Sum(
                    CONDITION, "cs_{!isBlank(notes)}", listOf(NOTES), false,
                    listOf(f(NOTES, NOTES), Sum("else", "else", emptyList(), false, listOf(f("claimant", "claimant")))),
                ),
                Sum(CONDITION, "cr_showAmount", listOf("showAmount"), true, listOf(f(AMOUNT, AMOUNT))),
                Sum(
                    "repeat", "rr_items", listOf("items"), true,
                    listOf(f("label", "label"), f("{items.size() > 1 && ‘x’ != kind}", "items", "kind")),
                ),
                Sum(
                    "repeat", "rs_parties", listOf("parties"), false,
                    listOf(
                        f("name", "name"),
                        Sum(CONDITION, "cs_{address != null}", listOf("address"), false, listOf(f("address.line1", "address.line1"))),
                    ),
                ),
                Sum("comment", "/* reviewer note */", emptyList(), false, emptyList()),
            )
        assertEquals(expected, body.children.map(::summarise))
        assertEquals(listOf(f("op:headerTitle", "headerTitle")), header.children.map(::summarise))
    }

    @Test
    fun `tree nodes carry their location and a block its end`() {
        val (body) = Docx.instructionTree(TEMPLATE)
        val amount = body.children[3]
        assertEquals(NodeLocation(WORD_DOCUMENT_XML, 8, "p8 t1.r1.c1", listOf(CellRef(1, 1, 1))), amount.location)
        assertEquals("p12 t1.r3.c1", amount.end!!.label)
        assertEquals("", amount.children[0].fieldKind)
        assertEquals("expression", body.children[1].fieldKind)
    }

    @Test
    fun `dataRefs drops functions, literals, operators and variables`() {
        assertEquals(listOf("issueDateSealed"), Docx.dataRefs("{dateFormat(issueDateSealed,'d MMMM yyyy','yyyy-MM-dd')}"))
        assertEquals(listOf("x"), Docx.dataRefs("cs_{!isBlank(x)}"))
        assertEquals(listOf("x"), Docx.dataRefs("{x != null}"))
        assertEquals(listOf("a", "b", "c", "d"), Docx.dataRefs("{a == ‘Yes’ || b == “No” || c == \"z\" || d == true}"))
        assertEquals(listOf(AMOUNT), Docx.dataRefs("{\$total + amount * 2}"))
        assertEquals(listOf("price"), Docx.dataRefs("\$total = price"))
        assertEquals(listOf("rows[0].value"), Docx.dataRefs("rows[0].value"))
        assertEquals(emptyList<String>(), Docx.dataRefs("es_"))
        assertEquals(listOf("flag"), Docx.dataRefs("else_{flag}"))
    }

    @Test
    fun `the tree still builds for unbalanced and crossed blocks`() {
        val broken = single(doc(p("<<cs_a>>"), p("<<cs_b>>"), p("<<es_a>>"), p("<<rs_open>>"), p("<<x")))
        assertEquals("cs_a", Docx.instructionTree(broken)[0].children[0].text)
    }

    @Test
    fun `a paragraph in a text box inside a run leaves the outer run reading text`() {
        fun t(s: String) = "<w:t xml:space=\"preserve\">${esc(s)}</w:t>"
        val box =
            "<w:drawing><wp:inline><a:graphic><a:graphicData><wps:wsp><wps:txbx><w:txbxContent><w:p><w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"720\"/></w:tabs></w:pPr><w:r>${t("<<x>>")}</w:r></w:p></w:txbxContent></wps:txbx></wps:wsp></a:graphicData></a:graphic></wp:inline></w:drawing>"
        val tpl = single(doc("<w:p><w:r>${t("A")}$box${t("<<y>>")}</w:r></w:p>"))
        assertEquals(listOf("x", "y"), Docx.templateInstructions(tpl).map { it.text })
    }

    private val names =
        listOf("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels", WORD_DOCUMENT_XML, WORD_HEADER1_XML, "word/media/image1.png")

    private fun writeSource(src: Path) {
        write(src.resolve("[Content_Types].xml"), CONTENT_TYPES)
        write(src.resolve("_rels/.rels"), RELS)
        write(src.resolve("word/_rels/document.xml.rels"), RELS)
        write(src.resolve(WORD_DOCUMENT_XML), DOCUMENT)
        write(src.resolve(WORD_HEADER1_XML), HEADER)
        Files.createDirectories(src.resolve("word/media"))
        Files.write(src.resolve("word/media/image1.png"), byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0, 1, 2, 3))
    }

    @Test
    fun `readTemplate reads stored and deflated entries of a zip made by zip`(@TempDir tmp: Path) {
        assumeTrue(hasTool("zip"))
        val src = tmp.resolve("src")
        writeSource(src)
        for (level in listOf("-0", "-9")) {
            val file = tmp.resolve("fixture$level.docx")
            run(src, "zip", "-q", "-X", level, file.toString(), *names.toTypedArray())
            assertEquals(summarise(Docx.instructionTree(TEMPLATE)), summarise(Docx.instructionTree(Docx.readTemplate(file))))
        }
        Files.writeString(tmp.resolve("not.docx"), "not a zip")
        val e = assertThrows<DocxError> { Docx.readTemplate(tmp.resolve("not.docx")) }
        assertTrue(Regex("isn't a readable zip").containsMatchIn(e.message!!))
    }

    @Test
    fun `an entry that inflates past its declared size is refused`(@TempDir tmp: Path) {
        val file = tmp.resolve("bomb.docx")
        java.util.zip.ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry(WORD_DOCUMENT_XML))
            zip.write(ByteArray(1_000_000) { ' '.code.toByte() })
            zip.closeEntry()
        }
        val bytes = Files.readAllBytes(file)
        var at = bytes.size - 22
        while (!(bytes[at] == 0x50.toByte() && bytes[at + 1] == 0x4b.toByte() && bytes[at + 2] == 5.toByte() && bytes[at + 3] == 6.toByte())) at--
        val central = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(at + 16)
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(central + 24, 100)
        Files.write(file, bytes)
        val e = assertThrows<DocxError> { Docx.readTemplate(file) }
        assertTrue(Regex("is corrupt").containsMatchIn(e.message!!), e.message)
    }
}
