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
internal val TEMPLATE = Template("", listOf(TemplatePart("word/document.xml", DOCUMENT), TemplatePart("word/header1.xml", HEADER)))

private fun single(xml: String) = Template("", listOf(TemplatePart("word/document.xml", xml)))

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

private fun entries(file: Path) = String(run(null, "unzip", "-Z1", file.toString())).split("\n").filter { it.isNotEmpty() }

class DocxTest {
    @Test
    fun `instructionTree nests blocks, puts the else branch under its condition and derives dataRefs`() {
        val (body, header) = Docx.instructionTree(TEMPLATE)
        assertEquals("word/document.xml", body.part)
        val expected =
            listOf(
                f("caseRef", "caseRef"),
                f("{dateFormat(issueDate,'d MMMM yyyy','yyyy-MM-dd')}", "issueDate"),
                Sum(
                    "condition", "cs_{!isBlank(notes)}", listOf("notes"), false,
                    listOf(f("notes", "notes"), Sum("else", "else", emptyList(), false, listOf(f("claimant", "claimant")))),
                ),
                Sum("condition", "cr_showAmount", listOf("showAmount"), true, listOf(f("amount", "amount"))),
                Sum(
                    "repeat", "rr_items", listOf("items"), true,
                    listOf(f("label", "label"), f("{items.size() > 1 && ‘x’ != kind}", "items", "kind")),
                ),
                Sum(
                    "repeat", "rs_parties", listOf("parties"), false,
                    listOf(
                        f("name", "name"),
                        Sum("condition", "cs_{address != null}", listOf("address"), false, listOf(f("address.line1", "address.line1"))),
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
        assertEquals(NodeLocation("word/document.xml", 8, "p8 t1.r1.c1", listOf(CellRef(1, 1, 1))), amount.location)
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
        assertEquals(listOf("amount"), Docx.dataRefs("{\$total + amount * 2}"))
        assertEquals(listOf("price"), Docx.dataRefs("\$total = price"))
        assertEquals(listOf("rows[0].value"), Docx.dataRefs("rows[0].value"))
        assertEquals(emptyList<String>(), Docx.dataRefs("es_"))
        assertEquals(listOf("flag"), Docx.dataRefs("else_{flag}"))
    }

    @Test
    fun `check reports unbalanced and crossed blocks without throwing, and the tree still builds`() {
        val broken = single(doc(p("<<cs_a>>"), p("<<cs_b>>"), p("<<es_a>>"), p("<<rs_open>>"), p("<<x")))
        val result = Docx.check(broken)
        assertTrue(result.errors >= 3)
        assertTrue(result.problems.any { Regex("the blocks cross").containsMatchIn(it.msg) })
        assertTrue(result.problems.any { Regex("never closed").containsMatchIn(it.msg) })
        assertTrue(result.problems.any { Regex("no closing \">>\"").containsMatchIn(it.msg) })
        assertEquals(0, Docx.check(TEMPLATE).errors)
        assertEquals("cs_a", Docx.instructionTree(broken)[0].children[0].text)
    }

    @Test
    fun `fields, text and diff return data`() {
        val list = Docx.fields(TEMPLATE)
        assertEquals(1, list.first { it.text == "amount" }.depth)
        val lines = Docx.text(TEMPLATE)[0].lines
        assertEquals(TextLine("para", "p1", "Reference: <<caseRef>>"), lines[0])
        assertTrue(lines.any { it.kind == "row" && it.text == "Amount | <<amount>>" })

        val changed = Template("", listOf(TemplatePart("word/document.xml", DOCUMENT.replace("&lt;&lt;caseRef&gt;&gt;", "&lt;&lt;claimRef&gt;&gt;")), TEMPLATE.parts[1]))
        val d = Docx.diff(TEMPLATE, changed)
        assertEquals(listOf("claimRef"), d.added.map { it.text })
        assertEquals(listOf("caseRef"), d.removed.map { it.text })
        assertEquals(d.oldCount, d.newCount)
    }

    @Test
    fun `readTemplate, unpack and pack round-trip a docx`(@TempDir tmp: Path) {
        val src = tmp.resolve("src")
        write(src.resolve("[Content_Types].xml"), CONTENT_TYPES)
        write(src.resolve("word/document.xml"), DOCUMENT)
        write(src.resolve("word/header1.xml"), HEADER)
        val file = tmp.resolve("fixture.docx")
        Docx.pack(src, file)
        assertEquals(listOf("word/document.xml", "word/header1.xml"), Docx.readTemplate(file).parts.map { it.name })

        val dir = tmp.resolve("unpacked")
        Docx.unpack(file, dir)
        assertTrue(Regex("\n<w:p>").containsMatchIn(Files.readString(dir.resolve("word/document.xml"))))
        assertEquals(summarise(Docx.instructionTree(TEMPLATE)), summarise(Docx.instructionTree(dir)))

        val again = tmp.resolve("again.docx")
        Docx.pack(dir, again)
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(again))

        write(dir.resolve("word/document.xml"), DOCUMENT.replace("</w:body>", ""))
        val e = assertThrows<DocxError> { Docx.pack(dir, tmp.resolve("broken.docx")) }
        assertEquals(1, e.exitCode)
        assertEquals(1, e.details!!.size)
        assertThrows<DocxError> { Docx.readTemplate(tmp.resolve("missing.docx")) }
    }

    @Test
    fun `a run whose rPr holds only lang or noProof counts as unformatted`() {
        fun run(rpr: String, t: String) = "<w:r>$rpr<w:t xml:space=\"preserve\">${esc(t)}</w:t></w:r>"
        val xml = doc("<w:p>${run("", "<<case")}${run("<w:rPr><w:lang w:val=\"en-GB\"/><w:noProof/></w:rPr>", "Ref>>")}</w:p>")
        val result = Docx.check(single(xml))
        assertTrue(result.problems.none { Regex("different formatting").containsMatchIn(it.msg) }, result.problems.toString())
        val bold = doc("<w:p>${run("", "<<case")}${run("<w:rPr><w:b/></w:rPr>", "Ref>>")}</w:p>")
        assertTrue(Docx.check(single(bold)).problems.any { Regex("different formatting").containsMatchIn(it.msg) })
    }

    @Test
    fun `a named end that crosses a block closes the innermost block of that name`() {
        val xml = doc(p("<<cs_a>>"), p("<<cs_a>>"), p("<<cs_b>>"), p("<<es_a>>"), p("<<es_a>>"))
        val result = Docx.check(single(xml))
        assertEquals(1, result.errors, result.problems.toString())
        assertTrue(Regex("<<es_a>> closes <<cs_a>> \\(p2\\) while <<cs_b>> \\(p3\\) is still open").containsMatchIn(result.problems[0].msg))
        assertTrue(result.problems.none { Regex("closes nothing").containsMatchIn(it.msg) })
    }

    @Test
    fun `xmlProblem flags unescaped ampersand and less-than, and accepts entities, comments, CDATA and PIs`() {
        assertNull(Docx.xmlProblem("<?xml version=\"1.0\"?><a b=\"&quot;x&amp;y&apos;\"><!-- < & --><![CDATA[ < & ]]>&lt;&gt;&#38;&#x26;</a>"))
        fun matches(xml: String, pattern: String) = assertTrue(Regex(pattern).containsMatchIn(Docx.xmlProblem(xml)!!), "$xml: ${Docx.xmlProblem(xml)}")
        matches("<a>Smith & Jones</a>", "\"&\" at offset 9 isn't an entity")
        matches("<a>&nbsp;</a>", "\"&\" at offset 3")
        matches("<a b=\"x&y\"/>", "\"&\" at offset 7")
        matches("<a>1 < 2</a>", "\"<\" at offset 5 doesn't start a tag")
        matches("<a>x<1</a>", "\"<\" at offset 4")
        matches("<a><b></a>", "</a> at offset 6 doesn't close")
        matches("<a><b/>", "<a> is never closed")
    }

    private fun fixture(tmp: Path): Pair<Path, Path> {
        val src = tmp.resolve("src")
        write(src.resolve("[Content_Types].xml"), CONTENT_TYPES)
        write(src.resolve("word/document.xml"), DOCUMENT)
        val file = tmp.resolve("fixture.docx")
        Docx.pack(src, file)
        val dir = tmp.resolve("unpacked")
        Docx.unpack(file, dir)
        return file to dir
    }

    @Test
    fun `pack leaves the target untouched when the XML is broken`(@TempDir tmp: Path) {
        val (file, dir) = fixture(tmp)
        val before = Files.readAllBytes(file)
        val xml = dir.resolve("word/document.xml")
        for (broken in listOf(DOCUMENT.replace("</w:body>", ""), DOCUMENT.replace("Reference:", "Smith & Jones, Reference:"))) {
            Files.writeString(xml, broken)
            val e = assertThrows<DocxError> { Docx.pack(dir, file) }
            assertEquals(1, e.exitCode)
            assertTrue(Regex("was not written").containsMatchIn(e.message!!))
            assertArrayEquals(before, Files.readAllBytes(file))
            assertEquals(listOf("fixture.docx", "src", "unpacked"), Files.list(tmp).use { s -> s.map { it.fileName.toString() }.sorted().toList() })
        }
    }

    @Test
    fun `pack zips the recorded entries and new parts, and skips editor and OS junk`(@TempDir tmp: Path) {
        assumeTrue(hasTool("unzip"))
        val (_, dir) = fixture(tmp)
        fun add(name: String, body: String = "<x/>") = write(dir.resolve(name), body)
        add("word/media/image9.png", "png")
        add("customXml/item9.xml")
        for (junk in listOf("word/document.xml~", "word/.document.xml.swp", "word/.DS_Store", ".DS_Store", "notes.txt", "word/Thumbs.db", "scratch/edit.js")) add(junk)
        val out = tmp.resolve("out.docx")
        val skipped = Docx.pack(dir, out).skipped
        assertEquals(
            listOf(".DS_Store", "notes.txt", "scratch/edit.js", "word/.DS_Store", "word/.document.xml.swp", "word/Thumbs.db", "word/document.xml~"),
            skipped.sorted(),
        )
        assertEquals(listOf("[Content_Types].xml", "word/document.xml", "customXml/item9.xml", "word/media/image9.png"), entries(out))
    }

    // Docmosis Tornado rejects a row holding two of rr_, cr_ and er_, and a cs_ or rs_ whose ends are in different cells
    // of one row; a row block from one row to a later one renders.
    @Test
    fun `row blocks span rows, a row with two rr_, cr_ or er_, or a cs_ across one row's cells, is an error`() {
        fun one(vararg rows: String) = Docx.check(single(doc("<w:tbl>${rows.joinToString("")}</w:tbl>")))
        assertEquals(
            emptyList<Problem>(),
            one(row("<<rr_items>><<name>>", ""), row("<<er_>>", ""), row("<<cr_flag>>", "<<a>>"), row("", "<<er_>>")).problems,
        )

        for (rows in listOf(
            listOf(row("<<rr_items>><<name>>", "<<price>><<er_>>")),
            listOf(row("<<rr_items>><<name>><<er_>>", "")),
            listOf(row("<<cr_flag>><<a>>", "<<er_>>")),
        )) {
            val result = one(*rows.toTypedArray())
            assertEquals(1, result.errors, result.problems.toString())
            assertTrue(
                Regex("^<<er_>> is in the same table row as <<(rr_items|cr_flag)>> .* one rr_, cr_ or er_ per row\\. A (rr|cr)_ block needs at least two rows").containsMatchIn(result.problems[0].msg),
                result.problems[0].msg,
            )
        }
        val crossed = one(row("<<cr_a>>", "<<cr_b>>"), row("<<er_>>", ""), row("<<er_>>", ""))
        assertTrue(
            crossed.problems.any { it.level == "error" && Regex("^<<cr_b>> is in the same table row as <<cr_a>>").containsMatchIn(it.msg) && !Regex("two rows").containsMatchIn(it.msg) },
            crossed.problems.toString(),
        )

        val sections = one(row("<<cs_flag>><<a>>", "<<es_>>"), row("<<rs_items>>", "<<es_>>"), row("<<cs_x>><<b>><<es_>>", ""))
        assertEquals(
            listOf("error" to "start and end in different cells of the same row", "error" to "start and end in different cells of the same row"),
            sections.problems.map { it.level to it.msg.replace(Regex("^.* start and end"), "start and end").replace(Regex(", which.*"), "") },
        )
    }

    @Test
    fun `a paragraph in a text box inside a run leaves the outer run reading text`() {
        fun t(s: String) = "<w:t xml:space=\"preserve\">${esc(s)}</w:t>"
        val box =
            "<w:drawing><wp:inline><a:graphic><a:graphicData><wps:wsp><wps:txbx><w:txbxContent><w:p><w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"720\"/></w:tabs></w:pPr><w:r>${t("<<x>>")}</w:r></w:p></w:txbxContent></wps:txbx></wps:wsp></a:graphicData></a:graphic></wp:inline></w:drawing>"
        val tpl = single(doc("<w:p><w:r>${t("A")}$box${t("<<y>>")}</w:r></w:p>"))
        assertEquals(listOf("x", "y"), Docx.fields(tpl).map { it.text })
        assertEquals(listOf("A<<y>>"), Docx.text(tpl)[0].lines.map { it.text })
        assertEquals(0, Docx.check(tpl).errors)
    }

    @Test
    fun `a w tab in a paragraph's tab stops is not text, and one in a run is`() {
        val xml = doc("<w:p><w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"720\"/><w:tab w:val=\"right\" w:pos=\"9000\"/></w:tabs></w:pPr><w:r><w:t>a</w:t><w:tab/><w:t>b</w:t></w:r></w:p>")
        assertEquals(listOf(TextLine("para", "p1", "a\tb")), Docx.text(single(xml))[0].lines)
    }

    private val names =
        listOf("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels", "word/document.xml", "word/header1.xml", "word/media/image1.png")

    private fun writeSource(src: Path) {
        write(src.resolve("[Content_Types].xml"), CONTENT_TYPES)
        write(src.resolve("_rels/.rels"), RELS)
        write(src.resolve("word/_rels/document.xml.rels"), RELS)
        write(src.resolve("word/document.xml"), DOCUMENT)
        write(src.resolve("word/header1.xml"), HEADER)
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
    fun `pack takes a folder made by plain unzip, _rels rels included, and writes a zip unzip accepts`(@TempDir tmp: Path) {
        assumeTrue(hasTool("zip") && hasTool("unzip"))
        val src = tmp.resolve("src")
        writeSource(src)
        val original = tmp.resolve("original.docx")
        run(src, "zip", "-q", "-X", original.toString(), *names.toTypedArray())
        val plain = tmp.resolve("plain")
        run(null, "unzip", "-q", original.toString(), "-d", plain.toString())
        val out = tmp.resolve("out.docx")
        assertEquals(emptyList<String>(), Docx.pack(plain, out).skipped)
        assertEquals(names, entries(out))
        run(null, "unzip", "-tq", out.toString())
        for (name in names) {
            assertArrayEquals(Files.readAllBytes(src.resolve(name)), run(null, "unzip", "-p", out.toString(), name.replace(Regex("[\\[\\]]")) { "\\" + it.value }), name)
        }

        val dir = tmp.resolve("unpacked")
        Docx.unpack(out, dir)
        assertArrayEquals(Files.readAllBytes(src.resolve("_rels/.rels")), Files.readAllBytes(dir.resolve("_rels/.rels")))
        assertArrayEquals(Files.readAllBytes(src.resolve("word/media/image1.png")), Files.readAllBytes(dir.resolve("word/media/image1.png")))
        val again = tmp.resolve("again.docx")
        Docx.pack(dir, again)
        assertArrayEquals(Files.readAllBytes(out), Files.readAllBytes(again))
    }
}
