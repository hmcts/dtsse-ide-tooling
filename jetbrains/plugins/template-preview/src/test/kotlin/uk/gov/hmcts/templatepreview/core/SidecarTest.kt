package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val T_DOCX = "T.docx"

class SidecarTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun `lives under hmcts-template-preview workspace-relative path default json`() {
        assertEquals(
            Path.of("/ws/.hmcts-template-preview/Templates/CV-Claim/default.json"),
            sidecarPath(Path.of("/ws"), Path.of("/ws/Templates/CV-Claim.docx")),
        )
    }

    @Test
    fun `keeps templates with the same file name in different folders apart`() {
        assertEquals(Path.of("/ws/.hmcts-template-preview/a/X/default.json"), sidecarPath(Path.of("/ws"), Path.of("/ws/a/X.docx")))
        assertEquals(Path.of("/ws/.hmcts-template-preview/b/X/default.json"), sidecarPath(Path.of("/ws"), Path.of("/ws/b/X.docx")))
    }

    @Test
    fun `keys a template outside the workspace by its name and a hash of its path`() {
        val a = sidecarPath(Path.of("/ws"), Path.of("/elsewhere/a/X.docx"))
        val b = sidecarPath(Path.of("/ws"), Path.of("/elsewhere/b/X.docx"))
        assertTrue(Regex("/ws/\\.hmcts-template-preview/_external/X-[0-9a-f]{8}/default\\.json").matches(a.toString()), a.toString())
        assertNotEquals(a, b)
    }

    @Test
    fun `writes the data and a gitignore that ignores everything`() {
        val file = sidecarPath(tmp, tmp.resolve(T_DOCX))
        writeSidecar(tmp, file, obj("""{"a":"x"}"""))
        assertEquals(obj("""{"a":"x"}"""), readSidecar(file))
        assertEquals("*\n", Files.readString(tmp.resolve(".hmcts-template-preview/.gitignore")))
    }

    @Test
    fun `writes data as VS Code does, indented by two spaces with a final newline`() {
        val file = sidecarPath(tmp, tmp.resolve(T_DOCX))
        writeSidecar(tmp, file, obj("""{"a":"x","rows":[{"n":1}],"empty":{}}"""))
        assertEquals("{\n  \"a\": \"x\",\n  \"rows\": [\n    {\n      \"n\": 1\n    }\n  ],\n  \"empty\": {}\n}\n", Files.readString(file))
    }

    @Test
    fun `doesn't overwrite an existing gitignore`() {
        val file = sidecarPath(tmp, tmp.resolve(T_DOCX))
        writeSidecar(tmp, file, obj("{}"))
        writeSidecar(tmp, file, obj("""{"b":1}"""))
        assertEquals("*\n", Files.readString(tmp.resolve(".hmcts-template-preview/.gitignore")))
    }

    @Test
    fun `returns null for a missing file and throws for invalid JSON`() {
        assertNull(readSidecar(tmp.resolve("nope.json")))
        val bad = tmp.resolve("bad.json")
        Files.writeString(bad, "{")
        assertThrows(Exception::class.java) { readSidecar(bad) }
    }

    @Test
    fun `falls back to the file-name-keyed sidecar earlier versions wrote`() {
        val docx = tmp.resolve("Templates/Base/X.docx")
        val legacy = legacySidecarPath(tmp, docx)
        assertEquals(tmp.resolve(".hmcts-template-preview/X/default.json"), legacy)
        Files.createDirectories(legacy.parent)
        Files.writeString(legacy, """{"old":true}""")
        assertEquals(SavedData(obj("""{"old":true}"""), legacy), readTemplateSidecar(tmp, docx))
    }

    @Test
    fun `prefers the path-keyed sidecar once it exists`() {
        val docx = tmp.resolve("Templates/Base/X.docx")
        writeSidecar(tmp, legacySidecarPath(tmp, docx), obj("""{"old":true}"""))
        writeSidecar(tmp, sidecarPath(tmp, docx), obj("""{"current":true}"""))
        assertEquals(SavedData(obj("""{"current":true}"""), sidecarPath(tmp, docx)), readTemplateSidecar(tmp, docx))
    }

    @Test
    fun `returns null when neither exists`() {
        assertNull(readTemplateSidecar(tmp, tmp.resolve("X.docx")))
        assertNull(readTemplateSidecar(tmp, tmp.resolve("a/X.docx")))
    }
}
