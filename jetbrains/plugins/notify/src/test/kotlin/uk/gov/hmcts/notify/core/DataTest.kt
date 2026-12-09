package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private fun key(name: String) = PathSegment.Key(name)

private fun index(position: Int) = PathSegment.Index(position)

class DataTest {
    @Test
    fun `merges objects key by key and replaces everything else`() {
        assertEquals(
            obj("""{"a":{"b":9,"c":2},"l":[2],"n":"new"}"""),
            mergeData(obj("""{"a":{"b":1,"c":2},"l":[1,3]}"""), obj("""{"a":{"b":9},"l":[2],"n":"new"}""")),
        )
        assertEquals(obj("""{"a":"x"}"""), mergeData(obj("""{"a":{"b":1}}"""), obj("""{"a":"x"}""")))
    }

    @Test
    fun `reads a value at a path`() {
        val data = obj("""{"a":{"b":[{"c":"x"}]}}""")
        assertEquals(JsonPrimitive("x"), getAt(data, listOf(key("a"), key("b"), index(0), key("c"))))
        assertEquals(null, getAt(data, listOf(key("a"), key("z"), key("c"))))
        assertEquals(null, getAt(data, listOf(key("a"), index(0))))
        assertEquals(data, getAt(data, emptyList()))
    }

    @Test
    fun `sets a value at a path, building what is missing`() {
        assertEquals(obj("""{"a":{"b":"x"}}"""), setAt(obj("{}"), listOf(key("a"), key("b")), JsonPrimitive("x")))
        assertEquals(obj("""{"a":1,"b":2}"""), setAt(obj("""{"a":1}"""), listOf(key("b")), JsonPrimitive(2)))
        assertEquals(obj("""{"items":[{},{},{"n":"v"}]}"""), setAt(obj("{}"), listOf(key("items"), index(2), key("n")), JsonPrimitive("v")))
    }

    @Test
    fun `removes a key set to nothing, and the objects that leaves empty`() {
        assertEquals(obj("{}"), setAt(obj("""{"a":"x"}"""), listOf(key("a")), null))
        assertEquals(obj("{}"), setAt(obj("""{"a":{"b":"x"}}"""), listOf(key("a"), key("b")), null))
        assertEquals(obj("""{"a":{"c":1}}"""), setAt(obj("""{"a":{"b":"x","c":1}}"""), listOf(key("a"), key("b")), null))
    }

    @Test
    fun `leaves the data alone for an empty path, and never changes its argument`() {
        val data = obj("""{"a":1}""")
        assertEquals(data, setAt(data, emptyList(), JsonPrimitive(2)))
        setAt(data, listOf(key("a")), JsonPrimitive(3))
        assertEquals(obj("""{"a":1}"""), data)
    }
}
