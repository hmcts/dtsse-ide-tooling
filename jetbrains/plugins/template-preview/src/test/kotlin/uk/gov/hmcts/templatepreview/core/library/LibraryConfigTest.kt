package uk.gov.hmcts.templatepreview.core.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryConfigTest {
    @Test
    fun `defaults to the Templates folder of hmcts rdo-docmosis`() {
        assertEquals(
            ParsedLibraries(
                listOf(LibraryConfig("hmcts/rdo-docmosis@:Templates", "hmcts", "rdo-docmosis", null, "Templates", "hmcts/rdo-docmosis/Templates")),
                emptyList(),
                emptyList(),
            ),
            parseLibraries(DEFAULT_LIBRARIES_JSON),
        )
    }

    @Test
    fun `reads a missing or empty value as no libraries`() {
        assertEquals(ParsedLibraries(emptyList(), emptyList(), emptyList()), parseLibraries(null as kotlinx.serialization.json.JsonElement?))
        assertEquals(ParsedLibraries(emptyList(), emptyList(), emptyList()), parseLibraries("[]"))
    }

    @Test
    fun `reads repo, ref, path and label`() {
        val (libraries, errors) = parseLibraries("""[{"repo":"acme/letters","ref":"release","path":"/forms/claims/","label":"Claims"}]""")
        assertEquals(emptyList<String>(), errors)
        assertEquals(listOf(LibraryConfig("acme/letters@release:forms/claims", "acme", "letters", "release", "forms/claims", "Claims")), libraries)
    }

    @Test
    fun `leaves ref unset for the default branch and labels the library by repo and folder`() {
        val library = parseLibraries("""[{"repo":"acme/letters","path":"forms"}]""").libraries[0]
        assertNull(library.ref)
        assertEquals("acme/letters/forms", library.label)
    }

    @Test
    fun `reports entries it cannot use and keeps the rest`() {
        val (libraries, errors) =
            parseLibraries(
                """["acme/letters",{"repo":"acme"},{"repo":"acme/letters/extra"},{"repo":"acme/letters","path":"a/../../b"},{"repo":"acme/letters","ref":3},{"repo":"acme/orders"}]""",
            )
        assertEquals(listOf("orders"), libraries.map { it.repo })
        assertEquals(5, errors.size)
        assertTrue(errors[0].startsWith("entry 1:"))
    }

    @Test
    fun `drops a repeated library and says so`() {
        val (libraries, errors, warnings) = parseLibraries("""[{"repo":"acme/letters","path":"forms"},{"repo":"Acme/Letters","path":"/forms/"}]""")
        assertEquals(1, libraries.size)
        assertEquals(emptyList<String>(), errors)
        assertEquals(listOf("entry 2 repeats entry 1 (same repo, ref and path), so it is ignored"), warnings)
    }

    @Test
    fun `treats refs and paths as case-sensitive, unlike owner and repo`() {
        val (libraries, _, warnings) =
            parseLibraries(
                """[{"repo":"acme/letters","ref":"Release","path":"Forms"},{"repo":"acme/letters","ref":"release","path":"Forms"},{"repo":"acme/letters","ref":"Release","path":"forms"}]""",
            )
        assertEquals(emptyList<String>(), warnings)
        assertEquals(listOf("acme/letters@Release:Forms", "acme/letters@release:Forms", "acme/letters@Release:forms"), libraries.map { it.id })
    }

    @Test
    fun `rejects a setting that is not an array`() {
        assertEquals(listOf("expected an array of libraries"), parseLibraries("""{"repo":"acme/letters"}""").errors)
    }

    @Test
    fun `normalises folder paths`() {
        assertEquals("a/b/c", normalisePath("/a//b/./c/"))
        assertEquals("", normalisePath(""))
    }
}
