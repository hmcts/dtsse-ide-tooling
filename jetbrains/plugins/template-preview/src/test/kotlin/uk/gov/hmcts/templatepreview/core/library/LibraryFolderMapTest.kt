package uk.gov.hmcts.templatepreview.core.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryFolderMapTest {
    @Test
    fun `groups templates by folder relative to the library folder, folders before files, in natural order`() {
        val map = FolderMap(listOf(template("forms/b/X.docx"), template("forms/a/deep/Y.docx"), template("forms/Z10.docx"), template("forms/Z9.docx")), "forms")
        assertEquals(FolderContents(listOf("a", "b"), listOf(template("forms/Z9.docx"), template("forms/Z10.docx"))), map.children(""))
        assertEquals(FolderContents(listOf("a/deep"), emptyList()), map.children("a"))
        assertEquals(listOf(template("forms/a/deep/Y.docx")), map.children("a/deep").files)
        assertEquals(FolderContents(emptyList(), emptyList()), map.children("missing"))
    }

    @Test
    fun `builds a large flat folder quickly and returns the same sorted children each time`() {
        val templates = (0 until 5000).map { template("flat/T-${(5000 - it).toString().padStart(4, '0')}.docx") }
        val start = System.nanoTime()
        val map = FolderMap(templates, "")
        val first = map.children("flat")
        assertTrue((System.nanoTime() - start) / 1_000_000 < 500)
        assertEquals(5000, first.files.size)
        assertEquals("flat/T-0001.docx", first.files[0].path)
        assertSame(first, map.children("flat"))
        assertEquals(listOf("flat"), map.children("").folders)
    }

    @Test
    fun `names the folder in search rows, and the library when there are several`() {
        val (letters, orders) = parseLibraries("""[{"repo":"acme/letters","path":"forms","label":"Letters"},{"repo":"acme/orders","label":"Orders"}]""").libraries
        val one = searchItems(listOf(LibraryListing(letters, listOf(template("forms/sub/B.docx"), template("forms/A.docx")))))
        assertEquals(listOf("A.docx" to "", "B.docx" to "sub"), one.map { it.label to it.description })
        val two = searchItems(listOf(LibraryListing(letters, listOf(template("forms/A.docx"))), LibraryListing(orders, listOf(template("x/A.docx")))))
        assertEquals(listOf("Letters", "Orders · x"), two.map { it.description })
    }

    @Test
    fun `formats sizes`() {
        assertEquals("512 B", formatSize(512))
        assertEquals("40 KB", formatSize(40 * 1024))
        assertEquals("3.0 MB", formatSize(3L * 1024 * 1024))
    }
}
