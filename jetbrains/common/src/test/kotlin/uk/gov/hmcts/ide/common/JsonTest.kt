package uk.gov.hmcts.ide.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JsonTest {
    private val doc = JsonTree.parse("""{"a":{"b":[1,{"c":"x"}],"n":null,"t":true,"s":"7","l":9007199254740993}}""")

    @Test
    fun readsNestedMembers() {
        assertEquals("x", doc["a"]["b"].items()[1]["c"].string())
        assertEquals(1, doc["a"]["b"].items()[0].int())
        assertEquals(true, doc["a"]["t"].bool())
        assertEquals(9007199254740993L, doc["a"]["l"].long())
    }

    @Test
    fun readsMissingOrMistypedMembersAsNull() {
        assertNull(doc["a"]["n"].string())
        assertNull(doc["missing"]["deeper"].string())
        assertNull(doc["a"]["s"].int())
        assertNull(doc["a"]["t"].string())
        assertEquals(emptyList<Any>(), doc["a"]["s"].items())
    }

    @Test
    fun rejectsInvalidJson() {
        assertNull(JsonTree.parse("<html>"))
        assertNull(JsonTree.parse(""))
        assertNull(JsonTree.parse("login"))
        assertNull(JsonTree.parse("{\"a\": }"))
    }

    @Test
    fun acceptsStrictScalars() {
        for (text in listOf("5", "-1.5e3", "true", "null", "\"x\"", " [] ")) assertNotNull(JsonTree.parse(text), text)
    }

    @Test
    fun quotesStrings() = assertEquals("\"a\\\"b\"", jsonString("a\"b"))
}
