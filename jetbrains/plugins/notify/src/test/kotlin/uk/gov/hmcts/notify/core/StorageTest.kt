package uk.gov.hmcts.notify.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class StorageTest {
    @TempDir lateinit var root: Path

    private fun storage() = NotifyStorage(root, "sptribs", "t1")

    @Test
    fun `prints JSON as JSON stringify does with two spaces`() {
        assertEquals("{}", prettyJson(obj("{}")))
        assertEquals("{\n  \"a\": 1,\n  \"b\": [],\n  \"c\": {},\n  \"d\": [\n    \"x\",\n    {\n      \"e\": null\n    }\n  ]\n}", prettyJson(obj("""{"a":1,"b":[],"c":{},"d":["x",{"e":null}]}""")))
        assertEquals("{\n  \"q\\\"uote\": \"line\\nbreak\"\n}", prettyJson(obj("""{"q\"uote":"line\nbreak"}""")))
    }

    @Test
    fun `puts data and drafts under the sidecar folder`() {
        val s = storage()
        assertEquals(root.resolve(".hmcts-template-preview/notify/sptribs/t1/default.json"), s.dataFile)
        assertEquals(root.resolve(".hmcts-template-preview/notify/sptribs/t1/draft.json"), s.draftFile)
    }

    @Test
    fun `refuses ids that could climb out of the folder`() {
        for ((product, template) in listOf("../x" to "t", "p" to "a/b", "p" to "", "-p" to "t")) {
            assertThrows(IllegalArgumentException::class.java) { NotifyStorage(root, product, template) }
        }
    }

    @Test
    fun `reads nothing where there is no file, and writes data readable again`() {
        val s = storage()
        assertNull(s.readData())
        s.writeData(obj("""{"name":"Ann"}"""))
        assertEquals(obj("""{"name":"Ann"}"""), s.readData())
        assertEquals("{\n  \"name\": \"Ann\"\n}\n", Files.readString(s.dataFile))
    }

    @Test
    fun `ignores everything but a JSON object, and fails on text that isn't JSON`() {
        val s = storage()
        Files.createDirectories(s.dataFile.parent)
        Files.writeString(s.dataFile, "[1]")
        assertNull(s.readData())
        Files.writeString(s.dataFile, "{ nope")
        assertEquals("it isn't valid JSON", assertThrows(IOException::class.java) { s.readData() }.message)
    }

    @Test
    fun `makes the sidecar folder ignore itself, once`() {
        val s = storage()
        s.writeData(obj("{}"))
        val ignore = root.resolve(".hmcts-template-preview/.gitignore")
        assertEquals("*\n", Files.readString(ignore))
        Files.writeString(ignore, "kept\n")
        s.writeData(obj("""{"a":1}"""))
        assertEquals("kept\n", Files.readString(ignore))
    }

    @Test
    fun `saves and reads a draft, and deletes it`() {
        val s = storage()
        assertNull(s.readDraft())
        s.writeDraft(Draft("S", "B", 2))
        assertEquals(Draft("S", "B", 2), s.readDraft())
        s.deleteDraft()
        s.deleteDraft()
        assertFalse(Files.exists(s.draftFile))
    }

    @Test
    fun `treats a draft without a body or a numeric version as none, and a missing subject as empty`() {
        val s = storage()
        Files.createDirectories(s.draftFile.parent)
        Files.writeString(s.draftFile, """{"subject":"s","baseVersion":1}""")
        assertNull(s.readDraft())
        Files.writeString(s.draftFile, """{"subject":"s","body":"b","baseVersion":"1"}""")
        assertNull(s.readDraft())
        Files.writeString(s.draftFile, """{"body":"b","baseVersion":1}""")
        assertEquals(Draft("", "b", 1), s.readDraft())
    }

    @Test
    fun `shows paths relative to the root`() {
        assertEquals(Path.of(".hmcts-template-preview", "notify", "sptribs", "t1", "default.json").toString(), storage().relative(storage().dataFile))
    }
}
