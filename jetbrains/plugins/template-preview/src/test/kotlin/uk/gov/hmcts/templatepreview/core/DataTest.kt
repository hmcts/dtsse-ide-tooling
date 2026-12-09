package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DataTest {
    @Test
    fun `mergeData merges objects deeply and replaces arrays and scalars`() {
        assertEquals(
            obj("""{"a":{"b":9,"c":2},"rows":[3],"s":"y"}"""),
            mergeData(obj("""{"a":{"b":1,"c":2},"rows":[1,2],"s":"x"}"""), obj("""{"a":{"b":9},"rows":[3],"s":"y"}""")),
        )
    }

    @Test
    fun `mergeData doesn't mutate its inputs`() {
        val base = obj("""{"a":{"b":1}}""")
        mergeData(base, obj("""{"a":{"b":2}}"""))
        assertEquals(obj("""{"a":{"b":1}}"""), base)
    }

    @Test
    fun `setAt sets nested values, creating objects and arrays on the way`() {
        assertEquals(obj("""{"a":{"b":"x"}}"""), setAt(obj("{}"), listOf(key("a"), key("b")), JsonPrimitive("x")))
        assertEquals(obj("""{"rows":[{},{"name":"x"}]}"""), setAt(obj("{}"), listOf(key("rows"), index(1), key("name")), JsonPrimitive("x")))
    }

    @Test
    fun `setAt removes a key and objects emptied by it`() {
        assertEquals(obj("""{"c":1}"""), setAt(obj("""{"a":{"b":"x"},"c":1}"""), listOf(key("a"), key("b")), null))
    }

    @Test
    fun `setAt keeps array rows when a field in them is removed`() {
        assertEquals(obj("""{"rows":[{}]}"""), setAt(obj("""{"rows":[{"n":"x"}]}"""), listOf(key("rows"), index(0), key("n")), null))
    }

    @Test
    fun `setAt doesn't mutate its input`() {
        val data = obj("""{"a":{"b":"x"}}""")
        setAt(data, listOf(key("a"), key("b")), JsonPrimitive("y"))
        assertEquals(obj("""{"a":{"b":"x"}}"""), data)
    }

    @Test
    fun `setAt can add an empty row to a missing array`() {
        assertEquals(obj("""{"rows":[{}]}"""), setAt(obj("{}"), listOf(key("rows"), index(0)), obj("{}")))
    }

    @Test
    fun `getAt reads through objects and arrays`() {
        assertEquals(JsonPrimitive("x"), getAt(obj("""{"rows":[{"n":"x"}]}"""), listOf(key("rows"), index(0), key("n"))))
        assertNull(getAt(obj("{}"), listOf(key("a"), key("b"))))
        assertNull(getAt(JsonNull, listOf(key("a"))))
    }
}
