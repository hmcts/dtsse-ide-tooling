package uk.gov.hmcts.docmosis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The schema tests that start from a .docx; they belong with SchemaTest in schema.test.mjs. */
class SchemaDocxTest {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun p(t: String) = """<w:p><w:r><w:t xml:space="preserve">${esc(t)}</w:t></w:r></w:p>"""

    private fun docxOf(dir: Path, body: List<String>): Path {
        val file = dir.resolve("fixture.docx")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("""<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"></Types>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                """<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>${body.joinToString("") { p(it) }}</w:body></w:document>""".toByteArray(),
            )
            zip.closeEntry()
        }
        return file
    }

    @Test
    fun `templateSchema infers from a template and matches the schema of its instructions`(@TempDir dir: Path) {
        val file = docxOf(dir, listOf("<<cs_isEngland>>", "<<name>>", "<<es_>>"))
        val template = Docx.readTemplate(file)
        val result = Docx.templateSchema(template)
        assertEquals("boolean", result.root.properties.getValue("isEngland").kind)
        assertEquals("string", result.root.properties.getValue("name").kind)
        assertEquals(inferSchema(Docx.templateInstructions(template)).toJson(), result.toJson())
    }

    @Test
    fun `scope prefixes in dataRefs keep their prefix`() {
        assertEquals(listOf("\$root.caseRef"), Docx.dataRefs("\$root.caseRef"))
        assertEquals(listOf("\$parent.court.issued"), Docx.dataRefs("{dateFormat(\$parent.court.issued,'yyyy','yyyy-MM-dd')}"))
        assertEquals(listOf("\$this.role", "name"), Docx.dataRefs("{\$this.role + name}"))
        assertEquals(listOf("\$parent.items"), Docx.dataRefs("rs_\$parent.items"))
        assertEquals(listOf("a"), Docx.dataRefs("\$total = a"))
    }

    @Test
    fun `scope prefixes work end to end from a docx`(@TempDir dir: Path) {
        val file = docxOf(dir, listOf("<<rs_parties>>", "<<name>> <<\$root.caseRef>> <<\$parent.court.name>> <<\$this.role>>", "<<es_>>"))
        val properties = Docx.templateSchema(Docx.readTemplate(file)).root.properties
        assertEquals(listOf("caseRef", "court", "parties"), properties.keys.sorted())
        assertEquals(listOf("name", "role"), (properties.getValue("parties") as ArraySchema).item.properties.keys.sorted())
    }

    @Test
    fun `prefixes stay in dataRefs, and a user variable path is not a data name`() {
        assertEquals(emptyList<String>(), Docx.dataRefs("{\$myVar.name}"))
        assertEquals(listOf("x"), Docx.dataRefs("{\$myVar[0].name + x}"))
        assertEquals(listOf("n"), Docx.dataRefs("{\$myVar.size() > n}"))
        assertEquals(emptyList<String>(), Docx.dataRefs("{\$thisIsMine.x}"))
        assertEquals(listOf("\$root.a", "\$this.b", "\$parent.c"), Docx.dataRefs("{\$root.a + \$this.b + \$parent.c}"))
    }

    @Test
    fun `refs false skips the instruction index, and templateInstructions flattens every part`(@TempDir dir: Path) {
        val file = docxOf(dir, listOf("<<a>>", "<<rs_rows>>", "<<b>>", "<<es_>>"))
        val nodes = Docx.templateInstructions(Docx.readTemplate(file))
        assertEquals(listOf("a", "rs_rows"), nodes.map { it.text })
    }
}
