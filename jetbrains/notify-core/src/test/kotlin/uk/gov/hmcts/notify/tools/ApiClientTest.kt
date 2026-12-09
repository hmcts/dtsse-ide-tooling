package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CancellationException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

const val SERVICE = "26785a09-ab16-4eb0-8407-a37497a57506"
const val SECRET = "3d844edf-8d35-48ac-975b-e847b4f122b0"

/** A key in Notify's format, made up for tests. */
const val KEY = "my_test_key-$SERVICE-$SECRET"

private fun decode(part: String) = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(part))).jsonObject

class FakeTransport(private val status: Int = 200, private val body: String = "{}") : HttpTransport {
    val calls = ArrayList<ApiRequest>()

    override fun send(request: ApiRequest, cancel: CancelToken): ApiResponse {
        calls.add(request)
        return ApiResponse(status, body)
    }
}

class ParseApiKeyTest {
    @Test
    fun `takes the service id and secret from the last 73 characters`() {
        assertEquals(ApiKey(SERVICE, SECRET), parseApiKey(KEY))
        assertEquals(ApiKey(SERVICE, SECRET), parseApiKey("  key-with-dashes-in-its-name-$SERVICE-$SECRET\n"))
    }

    @Test
    fun `refuses anything else`() {
        val message = "The secret isn't a GOV.UK Notify API key: it should end with a service ID and a secret, both UUIDs."
        assertEquals(message, assertThrows(IllegalArgumentException::class.java) { parseApiKey("not-a-key") }.message)
        assertEquals(message, assertThrows(IllegalArgumentException::class.java) { parseApiKey("${SERVICE}x$SECRET") }.message)
    }
}

class SignTokenTest {
    @Test
    fun `signs an HS256 JWT with the service id as issuer and the time in seconds`() {
        val token = signToken(ApiKey(SERVICE, SECRET), 1_700_000_000_999)
        val (header, claims, signature) = token.split(".")
        assertEquals(Json.parseToJsonElement("""{"typ":"JWT","alg":"HS256"}"""), decode(header))
        assertEquals(Json.parseToJsonElement("""{"iss":"$SERVICE","iat":1700000000}"""), decode(claims))
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(SECRET.toByteArray(), "HmacSHA256")) }
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal("$header.$claims".toByteArray())), signature)
    }
}

class NotifyClientTest {
    private fun client(transport: FakeTransport, baseUrl: String? = "https://notify.test") = NotifyClient(KEY, baseUrl, transport)

    @Test
    fun `lists templates with a bearer token`() {
        val transport = FakeTransport(body = """{"templates":[{"id":"t1","name":"A","type":"email","version":1,"body":"b"}]}""")
        val templates = client(transport).listTemplates()
        assertEquals(listOf(NotifyTemplate("t1", TemplateType.EMAIL, "A", 1, "b")), templates)
        val call = transport.calls.single()
        assertEquals("https://notify.test/v2/templates", call.url)
        assertEquals("GET", call.method)
        val auth = call.headers.getValue("Authorization")
        assertTrue(auth.startsWith("Bearer "))
        assertEquals(SERVICE, decode(auth.substring(7).split(".")[1]).getValue("iss").jsonPrimitive.content)
    }

    @Test
    fun `asks for one type of template, encoded`() {
        val transport = FakeTransport(body = """{"templates":[]}""")
        val client = client(transport)
        client.listTemplates("sms")
        client.listTemplates("a&b=c")
        client.listTemplates(TemplateType.LETTER)
        assertEquals(
            listOf("https://notify.test/v2/templates?type=sms", "https://notify.test/v2/templates?type=a%26b%3Dc", "https://notify.test/v2/templates?type=letter"),
            transport.calls.map { it.url },
        )
    }

    @Test
    fun `drops surrounding whitespace and trailing slashes from baseUrl`() {
        for (baseUrl in listOf("https://notify.test//", "https://notify.test/ ", " https://notify.test\n")) {
            val transport = FakeTransport(body = """{"templates":[]}""")
            client(transport, baseUrl).listTemplates()
            assertEquals("https://notify.test/v2/templates", transport.calls.single().url, "baseUrl [$baseUrl]")
        }
    }

    @Test
    fun `uses the public API when baseUrl is missing, empty, blank or only slashes`() {
        for (baseUrl in listOf(null, "", " ", "/", " / ")) {
            val transport = FakeTransport(body = """{"templates":[]}""")
            client(transport, baseUrl).listTemplates()
            assertEquals("https://api.notifications.service.gov.uk/v2/templates", transport.calls.single().url, "baseUrl $baseUrl")
        }
    }

    @Test
    fun `reads one template and previews it with personalisation`() {
        val transport = FakeTransport(body = """{"id":"t 1","type":"sms","version":2,"body":"Hi Ann"}""")
        val client = client(transport)
        assertEquals(TemplateType.SMS, client.getTemplate("t 1").type)
        assertEquals("https://notify.test/v2/template/t%201", transport.calls[0].url)
        assertEquals("Hi Ann", client.previewTemplate("t1", obj("""{"name":"Ann"}""")).body)
        val preview = transport.calls[1]
        assertEquals("https://notify.test/v2/template/t1/preview", preview.url)
        assertEquals("POST", preview.method)
        assertEquals("application/json", preview.headers["Content-Type"])
        assertEquals(obj("""{"personalisation":{"name":"Ann"}}"""), Json.parseToJsonElement(preview.body!!))
    }

    @Test
    fun `reads a preview with a subject and HTML`() {
        val transport = FakeTransport(body = """{"id":"t1","type":"email","version":3,"subject":"Hi Ann","body":"Dear Ann","html":"<p>Dear Ann</p>"}""")
        assertEquals(NotifyPreview("t1", TemplateType.EMAIL, 3, "Dear Ann", "Hi Ann", "<p>Dear Ann</p>"), client(transport).previewTemplate("t1", obj("{}")))
    }

    @Test
    fun `leaves encodeURIComponent's unreserved characters alone in a template id`() {
        val transport = FakeTransport()
        client(transport).getTemplate("a!b'c(d)e*f~g/h")
        assertEquals("https://notify.test/v2/template/a!b'c(d)e*f~g%2Fh", transport.calls.single().url)
    }

    @Test
    fun `surfaces Notify's error list`() {
        val transport =
            FakeTransport(400, """{"status_code":400,"errors":[{"error":"BadRequestError","message":"Missing personalisation: name"}]}""")
        val error = assertThrows(NotifyApiError::class.java) { client(transport).previewTemplate("t1", obj("{}")) }
        assertEquals(400, error.status)
        assertEquals("GOV.UK Notify returned 400: BadRequestError: Missing personalisation: name", error.message)
        assertEquals(listOf(NotifyApiError.Detail("BadRequestError", "Missing personalisation: name")), error.errors)
    }

    @Test
    fun `reports a reply that is not JSON, and a network failure`() {
        val html = assertThrows(NotifyApiError::class.java) { client(FakeTransport(502, "<html>Bad gateway</html>")).listTemplates() }
        assertEquals("GOV.UK Notify returned 502: <html>Bad gateway</html>", html.message)

        val ok = assertThrows(NotifyApiError::class.java) { client(FakeTransport(200, "<html>")).listTemplates() }
        assertEquals("GOV.UK Notify returned a response that isn't JSON from GET /v2/templates", ok.message)

        val down =
            NotifyClient(KEY, "https://notify.test") { _, _ -> throw IOException("ENOTFOUND notify.test") }
        val error = assertThrows(IOException::class.java) { down.listTemplates() }
        assertEquals("Can't reach GOV.UK Notify at https://notify.test: ENOTFOUND notify.test", error.message)
    }

    @Test
    fun `reports no details when a failure has no body`() {
        val error = assertThrows(NotifyApiError::class.java) { client(FakeTransport(500, "")).listTemplates() }
        assertEquals("GOV.UK Notify returned 500: no details", error.message)
    }

    @Test
    fun `lets a cancellation through rather than reporting it as unreachable`() {
        val cancelled = NotifyClient(KEY, "https://notify.test") { _, _ -> throw CancellationException() }
        assertThrows(CancellationException::class.java) { cancelled.listTemplates() }
    }

    @Test
    fun `passes the cancel token to the transport`() {
        var seen: CancelToken? = null
        val token = CancelToken()
        NotifyClient(KEY, "https://notify.test") { _, cancel ->
            seen = cancel
            ApiResponse(200, "{}")
        }.getTemplate("t", token)
        assertEquals(token, seen)
    }

    @Test
    fun `refuses a key that is not a Notify key`() {
        assertThrows(IllegalArgumentException::class.java) { NotifyClient("nope") }
    }

    @Test
    fun `exposes the service id of its key`() {
        assertEquals(SERVICE, client(FakeTransport()).serviceId)
    }
}

class CancelTokenTest {
    @Test
    fun `runs listeners once when cancelled, and at once for a late listener`() {
        val token = CancelToken()
        var count = 0
        token.onCancel { count++ }
        token.cancel()
        token.cancel()
        assertEquals(1, count)
        token.onCancel { count++ }
        assertEquals(2, count)
        assertTrue(token.isCancelled)
    }
}
