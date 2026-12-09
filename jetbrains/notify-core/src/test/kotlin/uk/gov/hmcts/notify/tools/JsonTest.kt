package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.JsonTree

class JsonTest {
    @Test
    fun `writes values as text the way JavaScript does`() {
        assertEquals("Ann", asText(JsonPrimitive("Ann")))
        assertEquals("123", asText(JsonPrimitive(123)))
        assertEquals("1.5", asText(JsonTree.parse("1.50")!!))
        assertEquals("100", asText(JsonTree.parse("1e2")!!))
        assertEquals("1e+21", asText(JsonTree.parse("1e21")!!))
        assertEquals("1e-7", asText(JsonTree.parse("0.0000001")!!))
        assertEquals("0.000001", asText(JsonTree.parse("0.000001")!!))
        assertEquals("-0.5", asText(JsonTree.parse("-0.5")!!))
        assertEquals("0", asText(JsonTree.parse("-0")!!))
        assertEquals("true", asText(JsonPrimitive(true)))
        assertEquals("null", asText(JsonNull))
        assertEquals("{\"a\":[1,\"b\"]}", asText(JsonTree.parse("""{ "a": [1, "b"] }""")!!))
    }

    @Test
    fun `reads null, empty and missing values as blank`() {
        assertTrue(listOf(null, JsonNull, JsonPrimitive(""), JsonTree.parse("[]")).all(::isBlank))
        assertFalse(listOf(JsonPrimitive(" "), JsonPrimitive(0), JsonPrimitive(false), JsonTree.parse("{}"), JsonTree.parse("[1]")).any(::isBlank))
    }

    @Test
    fun `trims what JavaScript trims`() {
        assertEquals("a", jsTrim("\uFEFF a\u00a0\n"))
    }
}
