package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import uk.gov.hmcts.docmosis.ScalarKind
import uk.gov.hmcts.docmosis.ScalarSchema
import uk.gov.hmcts.docmosis.SchemaPath
import uk.gov.hmcts.docmosis.inferSchema
import uk.gov.hmcts.docmosis.normaliseQuotes
import uk.gov.hmcts.docmosis.schemaPaths

class SchemaUseTest {
    @Test
    fun `reads curly single quotes, as Word inserts them`() {
        val root = inferSchema(listOf(field("{dateFormat(issueDate,‘d MMMM yyyy’,‘dd-MM-yyyy’)}", listOf("issueDate")))).root
        val date = root.properties["issueDate"] as ScalarSchema
        assertEquals(ScalarKind.DATE, date.scalar)
        assertEquals("dd-MM-yyyy", date.inputFormat)
    }

    @Test
    fun `reads curly double quotes, straight quotes and a mixture`() {
        val root =
            inferSchema(
                listOf(
                    field("{dateFormat(a,“d MMMM yyyy”,“dd/MM/yyyy”)}", listOf("a")),
                    field("{dateFormat(b,\"d MMMM yyyy\",\"yyyy-MM-dd\")}", listOf("b")),
                    field("{dateFormat(c,‘d MMMM yyyy',\"MM-dd-yyyy\")}", listOf("c")),
                ),
            ).root
        assertEquals("dd/MM/yyyy", (root.properties["a"] as ScalarSchema).inputFormat)
        assertEquals("yyyy-MM-dd", (root.properties["b"] as ScalarSchema).inputFormat)
        assertEquals("MM-dd-yyyy", (root.properties["c"] as ScalarSchema).inputFormat)
    }

    @Test
    fun `normalises every quote style to a straight one`() {
        assertEquals("'a' \"b\" 'c' \"d\"", normaliseQuotes("‘a’ “b” 'c' \"d\""))
    }

    @Test
    fun `infers from the plugin's tree shape`() {
        val (root, warnings) = inferSchema(listOf(field("claimant.name")))
        assertEquals(listOf(SchemaPath("claimant.name", "string")), schemaPaths(root))
        assertEquals(emptyList<String>(), warnings)
    }
}
