package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

class TemplateAdminUrlTest {
    @Test
    fun `links to the template in the Notify web app`() {
        assertEquals("https://www.notifications.service.gov.uk/services/$SERVICE/templates/t1", templateAdminUrl(SERVICE, "t1"))
    }
}

class FindPlaceholdersTest {
    @Test
    fun `finds plain and conditional placeholders in the subject and body, in order`() {
        val found = findPlaceholders("Your case ((case number))", "Dear ((name)),\n((has_hearing??Your hearing is listed.))\n((date))")
        assertEquals(
            listOf("case number" to false, "name" to false, "has_hearing" to true, "date" to false),
            found.map { it.name to it.conditional },
        )
    }

    @Test
    fun `matches names as Notify does, ignoring case, spaces, underscores and hyphens`() {
        assertEquals("firstname", placeholderKey(" First_Name "))
        val found = findPlaceholders("((First name)) ((first_name)) ((FIRST-NAME))")
        assertEquals(1, found.size)
        assertEquals("First name", found[0].name)
    }

    @Test
    fun `treats a name used both ways as text`() {
        val p = findPlaceholders("((urgent??URGENT: )) ((urgent))").single()
        assertEquals("urgent", p.name)
        assertFalse(p.conditional)
        assertEquals(listOf("URGENT: "), p.shows)
    }

    @Test
    fun `ignores empty and unclosed placeholders`() {
        assertEquals(emptyList<Placeholder>(), findPlaceholders("(( )) ((name) (name))"))
    }

    @Test
    fun `reads null texts as empty`() {
        assertEquals(listOf("a"), findPlaceholders(null, "((a))", null).map { it.name })
    }
}

class ApiPersonalisationTest {
    @Test
    fun `sends values, yes or no for conditionals, and name in brackets for anything missing`() {
        val placeholders = findPlaceholders("((name)) ((date)) ((items)) ((welsh??x)) ((urgent??y))")
        val result = apiPersonalisation(placeholders, obj("""{"Name":"Ann","items":["a","b"],"welsh":true}"""))
        assertEquals(obj("""{"name":"Ann","date":"((date))","items":["a","b"],"welsh":"yes","urgent":"no"}"""), result.personalisation)
        assertEquals(listOf("date"), result.missing)
    }
}

class LookupAndYesTest {
    @Test
    fun `looks values up by Notify name`() {
        assertEquals(JsonPrimitive("Ann"), lookup(obj("""{"first_name":"Ann"}"""), "First Name"))
        assertEquals(null, lookup(obj("{}"), "x"))
    }

    @Test
    fun `counts true, yes, y and 1 as yes`() {
        val yes = listOf(JsonPrimitive(true), JsonPrimitive("yes"), JsonPrimitive("Y"), JsonPrimitive("true"), JsonPrimitive("1"))
        assertTrue(yes.all(::isYes))
        val no = listOf(JsonPrimitive(false), JsonPrimitive("no"), JsonPrimitive(""), null, JsonPrimitive("maybe"), JsonPrimitive(1))
        assertFalse(no.any(::isYes))
    }
}

class DataKeyTest {
    @Test
    fun `edits the key the data already has for a placeholder`() {
        assertEquals("first_name", dataKey(obj("""{"first_name":"Ann"}"""), "First name"))
        assertEquals("First name", dataKey(obj("""{"First name":"Ann","first_name":"Bob"}"""), "First name"))
        assertEquals("First name", dataKey(obj("{}"), "First name"))
        assertEquals(null, lookup(obj("{}"), "constructor"))
    }
}

class RepeatedCallsTest {
    @Test
    fun `give the same result for the same text`() {
        val text = "Dear ((name)), ((paid??Thank you.)) Ref ((ref))"
        assertEquals(findPlaceholders(text), findPlaceholders(text))
        assertEquals(3, findPlaceholders(text).size)
    }
}
