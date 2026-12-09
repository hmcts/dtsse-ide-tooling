package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.docmosis.ScalarKind
import uk.gov.hmcts.docmosis.ScalarSchema
import uk.gov.hmcts.docmosis.inferSchema

class ValidateTest {
    private val root =
        inferSchema(
            listOf(
                field("{dateFormat(issueDate,‘d MMMM yyyy’,‘dd-MM-yyyy’)}", listOf("issueDate")),
                field("{dateFormat(sealed,'d MMMM yyyy','yyyy-MM-dd HH:mm')}", listOf("sealed")),
                field("name"),
                field("{dateFormat(served,'d MMMM yyyy')}", listOf("served")),
                rep("items", listOf(field("{dateFormat(due,'d MMMM yyyy','yyyy-MM-dd')}", listOf("due")))),
            ),
        ).root

    @Test
    fun `flags a date that does not match the input format of the curly-quoted template`() {
        assertEquals(
            listOf(FieldIssue(listOf(key("issueDate")), "\"234\" isn't a date written as dd-MM-yyyy.")),
            validateData(root, obj("""{"issueDate":"234"}""")),
        )
    }

    @Test
    fun `accepts a matching date, and a missing or empty one, which render blank`() {
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"issueDate":"01-02-2020"}""")))
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("{}")))
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"issueDate":""}""")))
    }

    @Test
    fun `flags a non-string date`() {
        assertTrue(validateData(root, obj("""{"issueDate":5}"""))[0].message.contains("dd-MM-yyyy"))
    }

    @Test
    fun `leaves dates with time tokens and plain strings unchecked`() {
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"sealed":"whenever","name":"x"}""")))
    }

    @Test
    fun `leaves a date with no input format unchecked, whatever its shape or type`() {
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"served":"2024-05-01T10:00:00"}""")))
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"served":"soon"}""")))
        assertEquals(emptyList<FieldIssue>(), validateData(root, obj("""{"served":5}""")))
    }

    @Test
    fun `reports dates inside repeat rows with their row index`() {
        val issues = validateData(root, obj("""{"items":[{"due":"2020-01-01"},{"due":"soon"}]}"""))
        assertEquals(listOf(listOf(key("items"), index(1), key("due"))), issues.map { it.path })
    }

    @Test
    fun `renderBlockers blocks a render with invalid fields, except in dev mode`() {
        assertEquals(1, renderBlockers(root, obj("""{"issueDate":"234"}"""), false).size)
        assertEquals(emptyList<FieldIssue>(), renderBlockers(root, obj("""{"issueDate":"234"}"""), true))
    }

    @Test
    fun `turns a data path into a key and a schema path`() {
        assertEquals("""["items",1,"due"]""", pathKey(listOf(key("items"), index(1), key("due"))))
        assertEquals("items[].due", schemaPathOf(listOf(key("items"), index(1), key("due"))))
        assertEquals("a.b", schemaPathOf(listOf(key("a"), key("b"))))
    }

    @Test
    fun `validates a single value`() {
        assertNull(validateValue(ScalarSchema(ScalarKind.STRING), JsonPrimitive("x")))
    }
}
