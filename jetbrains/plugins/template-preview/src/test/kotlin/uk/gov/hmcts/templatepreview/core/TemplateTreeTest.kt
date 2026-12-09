package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import uk.gov.hmcts.docmosis.InstructionNode
import uk.gov.hmcts.docmosis.inferSchema
import uk.gov.hmcts.docmosis.schemaPaths
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val STRING = "string"

class TemplateTreeTest {
    @TempDir lateinit var tmp: Path

    private fun docx(paragraphs: List<String>): Path {
        val body = paragraphs.joinToString("") { "<w:p><w:r><w:t>${it.replace("&", "&amp;").replace("<", "&lt;")}</w:t></w:r></w:p>" }
        val file = tmp.resolve("Synthetic.docx")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("<Types/>".toByteArray())
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write("""<w:document xmlns:w="w"><w:body>$body</w:body></w:document>""".toByteArray())
        }
        return file
    }

    @Test
    fun `reads a synthetic template into a tree the schema module understands`() {
        val file =
            docx(
                listOf(
                    "Ref <<referenceNumber>>",
                    "<<cs_isEngland>>England<<es_>>",
                    "<<{dateFormat(issued,'d MMMM yyyy','yyyy-MM-dd')}>>",
                    "<<rs_defendants>><<name>> <<address.line1>><<es_>>",
                ),
            )
        val (root, warnings) = inferSchema(readInstructionTree(file))
        assertEquals(emptyList<String>(), warnings)
        assertEquals(
            mapOf(
                "referenceNumber" to STRING,
                "isEngland" to "boolean",
                "issued" to "date",
                "defendants" to "array",
                "defendants[].name" to STRING,
                "defendants[].address.line1" to STRING,
            ),
            schemaPaths(root).associate { it.path to it.kind },
        )
    }

    private class Counting(val file: Path) {
        var reads = 0
        var fail = false
        val reader =
            CachedTemplateReader(file) {
                reads++
                check(!fail) { "bad zip" }
                ArrayList<InstructionNode>()
            }
    }

    private fun counting(): Counting {
        val file = tmp.resolve("T.docx")
        Files.writeString(file, "one")
        return Counting(file)
    }

    @Test
    fun `CachedTemplateReader reads once while the file is unchanged, and returns the same tree`() {
        val c = counting()
        val a = c.reader.read()
        val b = c.reader.read()
        assertEquals(1, c.reads)
        assertSame(a, b)
    }

    @Test
    fun `CachedTemplateReader reads again when the file changes`() {
        val c = counting()
        val first = c.reader.read()
        Files.writeString(c.file, "longer content")
        Files.setLastModifiedTime(c.file, FileTime.from(Instant.now().plusSeconds(5)))
        val second = c.reader.read()
        assertNotSame(first, second)
        assertEquals(2, c.reads)
    }

    @Test
    fun `CachedTemplateReader doesn't cache a failed read`() {
        val c = counting()
        c.fail = true
        assertThrows(IllegalStateException::class.java) { c.reader.read() }
        c.fail = false
        assertEquals(emptyList<InstructionNode>(), c.reader.read())
    }
}
