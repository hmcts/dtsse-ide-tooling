package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonTest {
    @Test
    fun `parses strict JSON and nothing looser`() {
        assertNotNull(parseJson("""{"a":1}"""))
        assertNotNull(parseJson("[1, 2]"))
        assertNotNull(parseJson("\"text\""))
        assertNotNull(parseJson("12.5e3"))
        assertNotNull(parseJson("null"))
        assertNull(parseJson("<html>Bad gateway</html>"))
        assertNull(parseJson("html"))
        assertNull(parseJson("Infinity"))
        assertNull(parseJson("{"))
        assertNull(parseJson(""))
    }

    @Test
    fun `writes values as text the way JavaScript does`() {
        assertEquals("Ann", asText(JsonPrimitive("Ann")))
        assertEquals("123", asText(JsonPrimitive(123)))
        assertEquals("1.5", asText(parseJson("1.50")!!))
        assertEquals("100", asText(parseJson("1e2")!!))
        assertEquals("1e+21", asText(parseJson("1e21")!!))
        assertEquals("1e-7", asText(parseJson("0.0000001")!!))
        assertEquals("0.000001", asText(parseJson("0.000001")!!))
        assertEquals("-0.5", asText(parseJson("-0.5")!!))
        assertEquals("0", asText(parseJson("-0")!!))
        assertEquals("true", asText(JsonPrimitive(true)))
        assertEquals("null", asText(JsonNull))
        assertEquals("{\"a\":[1,\"b\"]}", asText(parseJson("""{ "a": [1, "b"] }""")!!))
    }

    @Test
    fun `reads null, empty and missing values as blank`() {
        assertTrue(listOf(null, JsonNull, JsonPrimitive(""), parseJson("[]")).all(::isBlank))
        assertFalse(listOf(JsonPrimitive(" "), JsonPrimitive(0), JsonPrimitive(false), parseJson("{}"), parseJson("[1]")).any(::isBlank))
    }

    @Test
    fun `trims what JavaScript trims`() {
        assertEquals("a", jsTrim("\uFEFF a\u00a0\n"))
    }
}
