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

class PersonalisationSchemaTest {
    @Test
    fun `builds text inputs and checkboxes for a form`() {
        assertEquals(
            PersonalisationSchema(
                mapOf(
                    "name" to FieldSchema("string", emptyList(), emptyList()),
                    "welsh" to FieldSchema("boolean", emptyList(), listOf("Shows: \"Cymraeg\"")),
                ),
            ),
            personalisationSchema(findPlaceholders("((name)) ((welsh??Cymraeg))")),
        )
    }

    @Test
    fun `clips long conditional text and labels the second use of a text placeholder`() {
        val long = "x".repeat(80)
        val schema = personalisationSchema(findPlaceholders("((a??$long)) ((a))"))
        assertEquals(listOf("Also shows, when yes: \"${"x".repeat(57)}…\""), schema.properties.getValue("a").notes)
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

class PersonalisationFormTest {
    private val placeholders = findPlaceholders("Dear ((First name)), case ((case_ref)). ((remote??By video.)) ((items))")

    @Test
    fun `shows saved data the way the previews read it`() {
        assertEquals(
            obj("""{"First name":"Ann","case_ref":"123","remote":true,"items":"[\"a\",\"b\"]"}"""),
            formValues(placeholders, obj("""{"first_name":"Ann","CASE-REF":123,"Remote":"yes","items":["a","b"]}""")),
        )
        assertEquals(obj("""{"remote":false}"""), formValues(placeholders, obj("""{"remote":"no"}""")))
    }

    @Test
    fun `edits the key the data already has for a placeholder`() {
        assertEquals("first_name", dataKey(obj("""{"first_name":"Ann"}"""), "First name"))
        assertEquals("First name", dataKey(obj("""{"First name":"Ann","first_name":"Bob"}"""), "First name"))
        assertEquals("First name", dataKey(obj("{}"), "First name"))
        assertEquals(null, lookup(obj("{}"), "constructor"))
    }
}

class NotifyMarkdownTest {
    @Test
    fun `formats headings, paragraphs and line breaks`() {
        assertEquals("<h2>Your claim</h2>\n<p>Line one<br>line two</p>\n<h3>Next</h3>", notifyMarkdown("# Your claim\n\nLine one\nline two\n\n## Next"))
    }

    @Test
    fun `formats bullets and numbered lists`() {
        assertEquals(
            "<p>Bring:</p>\n<ul><li>a</li><li>b</li><li>c</li></ul>\n<ol><li>first</li><li>second</li></ol>",
            notifyMarkdown("Bring:\n* a\n- b\n• c\n\n1. first\n2. second"),
        )
    }

    @Test
    fun `formats inset text and horizontal rules`() {
        assertEquals(
            "<blockquote class=\"inset\">Important<br>still inset</blockquote>\n<hr>\n<p>after</p>",
            notifyMarkdown("^ Important\nstill inset\n\n---\nafter"),
        )
    }

    @Test
    fun `links markdown links and bare URLs, and escapes HTML`() {
        assertEquals(
            "<p><a href=\"https://example.gov.uk/a?b=1&amp;c=2\">Sign in</a> or <a href=\"https://gov.uk\">https://gov.uk</a>. &lt;script&gt;</p>",
            notifyMarkdown("[Sign in](https://example.gov.uk/a?b=1&c=2) or https://gov.uk. <script>"),
        )
    }

    @Test
    fun `links URLs in quotes without the quotes`() {
        assertEquals(
            "<p>Go to &quot;<a href=\"https://x.com\">https://x.com</a>&quot; now</p>",
            notifyMarkdown("Go to \"https://x.com\" now"),
        )
    }

    @Test
    fun `keeps placeholders in URLs and link text inside one link`() {
        assertEquals(
            "<p>See <a href=\"https://x.com/cases/((case id))\">https://x.com/cases/<span class=\"placeholder\">((case id))</span></a>.</p>",
            notifyMarkdown("See https://x.com/cases/((case id))."),
        )
        assertEquals(
            "<p><a href=\"https://x.com/((case id))?a=1&amp;b=2\">View <span class=\"placeholder\">((case id))</span></a></p>",
            notifyMarkdown("[View ((case id))](https://x.com/((case id))?a=1&b=2)"),
        )
    }

    @Test
    fun `escapes link text and a placeholder that looks like markup`() {
        assertEquals(
            "<p><a href=\"https://x.com\">&lt;b&gt;</a> <span class=\"placeholder\">((&lt;i&gt;))</span></p>",
            notifyMarkdown("[<b>](https://x.com) ((<i>))"),
        )
    }

    @Test
    fun `marks placeholders left unfilled`() {
        assertEquals("<p>Dear <span class=\"placeholder\">((name))</span></p>", notifyMarkdown("Dear ((name))"))
    }

    @Test
    fun `reads carriage returns as line breaks`() {
        assertEquals("<p>a<br>b</p>", notifyMarkdown("a\r\nb"))
        assertEquals("<p>a<br>b</p>", notifyMarkdown("a\rb"))
    }
}

class FillTest {
    @Test
    fun `fills values, applies conditionals and keeps missing placeholders`() {
        val text = "Dear ((Name)), ((welsh??Croeso. ))((english??Welcome. ))((missing))"
        assertEquals("Dear Ann, Croeso. ((missing))", fill(text, obj("""{"name":"Ann","welsh":true,"english":"no"}"""), ListStyle.INLINE))
    }

    @Test
    fun `turns lists into bullets where formatted and a sentence elsewhere`() {
        val data = obj("""{"items":["a","b","c"]}""")
        assertEquals("You need: \n\n* a\n* b\n* c\n\n", fill("You need: ((items))", data, ListStyle.BULLETS))
        assertEquals("You need: a, b and c", fill("You need: ((items))", data, ListStyle.INLINE))
        assertEquals("a", fill("((items))", obj("""{"items":["a"]}"""), ListStyle.INLINE))
    }

    @Test
    fun `inserts values that contain dollar signs and backslashes as they are`() {
        assertEquals("Cost: \$1 \\0", fill("Cost: ((x))", obj("""{"x":"${'$'}1 \\0"}"""), ListStyle.INLINE))
    }
}

class SmsCountTest {
    @Test
    fun `counts GSM messages at 160, then 153 per part`() {
        assertEquals(SmsCount(160, 1, false), smsCount("a".repeat(160)))
        assertEquals(SmsCount(161, 2, false), smsCount("a".repeat(161)))
        assertEquals(SmsCount(307, 3, false), smsCount("a".repeat(307)))
    }

    @Test
    fun `counts extended characters twice`() {
        assertEquals(SmsCount(6, 1, false), smsCount("€[]"))
    }

    @Test
    fun `counts Unicode messages at 70, then 67 per part`() {
        assertEquals(SmsCount(70, 1, true), smsCount("ŵ".repeat(70)))
        assertEquals(SmsCount(71, 2, true), smsCount("ŵ".repeat(71)))
    }

    @Test
    fun `counts Unicode messages by code point, as Notify does`() {
        assertEquals(SmsCount(70, 1, true), smsCount("😀".repeat(70)))
    }

    @Test
    fun `counts the characters Notify swaps for GSM ones as GSM`() {
        assertEquals(SmsCount(20, 1, false), smsCount("It’s “done” – see…"))
        assertEquals(SmsCount(6, 1, false), smsCount("a\u00a0b\tc\u200bd"))
        assertEquals(SmsCount(161, 2, false), smsCount("‘".repeat(161)))
        assertEquals(SmsCount(12, 1, false), smsCount("a\u2011b\u2212c\u201ad\u201ee\u202ff\u2028g"))
    }

    @Test
    fun `counts a zero width joiner as Unicode, as Notify does for text messages`() {
        assertTrue(smsCount("a\u200db").unicode)
    }

    @Test
    fun `counts an empty message as none`() {
        assertEquals(0, smsCount("").fragments)
    }
}

class RenderLocalTest {
    @Test
    fun `renders an email subject and HTML body`() {
        assertEquals(
            LocalPreview(subject = "Case 123", html = "<h2>Hi Ann</h2>\n<ul><li>a</li><li>b</li></ul>"),
            renderLocal(TemplateType.EMAIL, "Case ((ref))", "# Hi ((name))\n\n((items))", obj("""{"ref":"123","name":"Ann","items":["a","b"]}""")),
        )
    }

    @Test
    fun `renders a text message as plain text with its count`() {
        assertEquals(
            LocalPreview(text = "Hi Ann # not a heading", sms = SmsCount(22, 1, false)),
            renderLocal(TemplateType.SMS, null, "Hi ((name)) # not a heading ", obj("""{"name":"Ann"}""")),
        )
    }

    @Test
    fun `leaves out an empty subject`() {
        assertEquals(null, renderLocal(TemplateType.LETTER, "", "x", obj("{}")).subject)
    }
}

class RepeatedCallsTest {
    @Test
    fun `give the same result for the same text`() {
        val text = "Dear ((name)), ((paid??Thank you.)) Ref ((ref))"
        val data = obj("""{"name":"Ann","paid":"yes","ref":"123"}""")
        assertEquals(findPlaceholders(text), findPlaceholders(text))
        assertEquals(3, findPlaceholders(text).size)
        assertEquals(fill(text, data, ListStyle.INLINE), fill(text, data, ListStyle.INLINE))
        assertEquals("Dear Ann, Thank you. Ref 123", fill(text, data, ListStyle.INLINE))
        assertEquals(renderLocal(TemplateType.EMAIL, text, text, data), renderLocal(TemplateType.EMAIL, text, text, data))
        assertEquals(renderLocal(TemplateType.SMS, null, text, data), renderLocal(TemplateType.SMS, null, text, data))
    }
}
