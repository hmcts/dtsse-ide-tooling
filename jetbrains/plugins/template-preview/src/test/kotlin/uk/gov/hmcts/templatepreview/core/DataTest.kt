package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DataTest {
    @Test
    fun `getAt reads through objects and arrays`() {
        assertEquals(JsonPrimitive("x"), getAt(obj("""{"rows":[{"n":"x"}]}"""), listOf(key("rows"), index(0), key("n"))))
        assertNull(getAt(obj("{}"), listOf(key("a"), key("b"))))
        assertNull(getAt(JsonNull, listOf(key("a"))))
    }
}
