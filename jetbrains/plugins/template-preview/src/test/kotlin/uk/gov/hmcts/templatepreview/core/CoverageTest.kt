package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import uk.gov.hmcts.docmosis.inferSchema

class CoverageTest {
    private val root =
        inferSchema(
            listOf(
                field("ref"),
                field("claimant.name"),
                cond("cs_isEngland", listOf("isEngland")),
                rep("defendants", listOf(field("name"), field("age"))),
            ),
        ).root

    @Test
    fun `reports template values the data lacks`() {
        val c = coverage(root, obj("""{"ref":"A","claimant":{}}"""))
        assertEquals(listOf("claimant.name", "isEngland", "defendants"), c.missing)
    }

    @Test
    fun `treats empty strings as missing but false as supplied`() {
        val c = coverage(root, obj("""{"ref":"","isEngland":false,"claimant":{"name":"x"},"defendants":[{"name":"a","age":"3"}]}"""))
        assertEquals(listOf("ref"), c.missing)
    }

    @Test
    fun `reports data keys the template never reads, at the shallowest unknown path`() {
        val c = coverage(root, obj("""{"ref":"A","extra":{"deep":1},"claimant":{"name":"x","nickname":"y"}}"""))
        assertEquals(listOf("claimant.nickname", "extra"), c.unused)
    }

    @Test
    fun `reports repeat fields missing from every row, and unknown row keys`() {
        val c = coverage(root, obj("""{"ref":"A","isEngland":true,"claimant":{"name":"x"},"defendants":[{"name":"a","other":1},{"name":"b"}]}"""))
        assertEquals(listOf("defendants[].age"), c.missing)
        assertEquals(listOf("defendants[].other"), c.unused)
    }

    @Test
    fun `doesn't report repeat fields supplied by at least one row`() {
        val c = coverage(root, obj("""{"defendants":[{"name":"a"},{"age":"1"}]}"""))
        assertFalse("defendants[].age" in c.missing)
        assertFalse("defendants[].name" in c.missing)
    }

    @Test
    fun `has nothing to report for complete data`() {
        val c = coverage(root, obj("""{"ref":"A","isEngland":true,"claimant":{"name":"x"},"defendants":[{"name":"a","age":"1"}]}"""))
        assertEquals(Coverage(emptyList(), emptyList()), c)
    }
}
