package uk.gov.hmcts.docmosis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val ECONNREFUSED = "ECONNREFUSED"
private const val ECONNRESET = "ECONNRESET"
private const val ENOTFOUND = "ENOTFOUND"
private const val FETCH_FAILED = "fetch failed"
private const val OUTER = "outer"
private const val TEMPLATEFILE = "templateFile"

class RenderTest {
    private val docx = "PK\u0003\u0004template".toByteArray(Charsets.ISO_8859_1)

    private fun bytesOf(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val bodies: Map<RenderFormat, Pair<ByteArray, String>> = mapOf(
        RenderFormat.PDF to ("%PDF-1.7 rendered".toByteArray() to "application/pdf"),
        RenderFormat.DOCX to ("PK\u0003\u0004rendered".toByteArray(Charsets.ISO_8859_1) to "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        RenderFormat.ODT to ("PK\u0003\u0004rendered".toByteArray(Charsets.ISO_8859_1) to "application/vnd.oasis.opendocument.text"),
        RenderFormat.DOC to (bytesOf(0xd0, 0xcf, 0x11, 0xe0, 1, 2, 3) to "application/msword"),
        RenderFormat.HTML to ("<html></html>".toByteArray() to "text/html; charset=utf-8"),
        RenderFormat.TXT to ("Hello".toByteArray() to "text/plain; charset=utf-8"),
    )

    private fun reply(body: String, status: Int = 200, type: String = "application/octet-stream") =
        RenderResponse(status, type, body.toByteArray(Charsets.ISO_8859_1))

    private fun pdfReply() = bodies.getValue(RenderFormat.PDF).let { RenderResponse(200, it.second, it.first) }

    private fun transportOf(handler: (RenderRequest) -> RenderResponse) = RenderTransport { request, _, _ -> handler(request) }

    private fun failing(code: String, message: String = code, causeMessage: String = message, summary: String = FETCH_FAILED) =
        RenderTransport { _, _, _ -> throw TransportException(summary, code, causeMessage) }

    private val noEnv: (String) -> String? = { null }

    private fun options(
        transport: RenderTransport,
        template: ByteArray? = docx,
        data: JsonObject? = JsonObject(emptyMap()),
        env: (String) -> String? = noEnv,
        format: RenderFormat = RenderFormat.PDF,
        url: String? = null,
        signal: CancellationSignal? = null,
        templatePath: Path? = null,
        dataPath: Path? = null,
    ) = RenderOptions(template = template, templatePath = templatePath, data = data, dataPath = dataPath, format = format, url = url, signal = signal, transport = transport, env = env)

    private val noRequest = RenderTransport { _, _, _ -> error("no request") }

    private fun part(request: RenderRequest, name: String) = request.parts.single { it.name == name }

    @Test
    fun `renderFile posts the multipart request and returns the bytes for every format`() {
        for ((format, body) in bodies) {
            var seen: RenderRequest? = null
            val transport = transportOf { request ->
                seen = request
                RenderResponse(200, body.second, body.first)
            }
            val result = renderFile(
                RenderOptions(
                    template = docx,
                    data = Json.parseToJsonElement("""{"a":1}""") as JsonObject,
                    format = format,
                    devMode = true,
                    url = "http://svc/",
                    transport = transport,
                    env = noEnv,
                ),
            )
            assertArrayEquals(body.first, result.bytes, format.id)
            assertEquals(format, result.format)
            assertEquals(body.second, result.contentType)
            val request = seen!!
            assertEquals("http://svc/api/render", request.url)
            assertEquals(format.id, part(request, "outputFormat").text)
            assertEquals("true", part(request, "devMode").text)
            assertEquals("template.docx", part(request, TEMPLATEFILE).filename)
            assertArrayEquals(docx, part(request, TEMPLATEFILE).bytes)
            assertEquals(Json.parseToJsonElement("""{"a":1}"""), Json.parseToJsonElement(part(request, "data").text))
            val (contentType, multipart) = request.multipart()
            assertTrue(contentType.startsWith("multipart/form-data; boundary="))
            assertTrue(String(multipart, Charsets.ISO_8859_1).contains("name=\"templateFile\"; filename=\"template.docx\""))
        }
    }

    @Test
    fun `renderFile defaults to pdf, devMode false and the AAT service`() {
        var seen: RenderRequest? = null
        renderFile(options(transportOf { seen = it; pdfReply() }))
        assertEquals("$DEFAULT_URL/api/render", seen!!.url)
        assertEquals("pdf", part(seen!!, "outputFormat").text)
        assertEquals("false", part(seen!!, "devMode").text)
    }

    @Test
    fun `a wrong magic byte is a RenderError that shows what came back`() {
        val e = assertThrows<RenderError> {
            renderFile(options(transportOf { reply("<html>login\u0000page</html>", 200, "text/html") }))
        }
        assertEquals(200, e.status)
        assertTrue(Regex("not a pdf \\(HTTP 200, content-type text/html\\)").containsMatchIn(e.message!!))
        assertEquals(listOf("<html>login?page</html>"), e.lines)
    }

    @Test
    fun `html and txt are judged by content type`() {
        for (format in listOf(RenderFormat.HTML, RenderFormat.TXT)) {
            assertThrows<RenderError> {
                renderFile(options(transportOf { reply("hello", 200, "application/json") }, format = format))
            }
        }
    }

    @Test
    fun `a 400 carries the service shortMsg and longMsg, without repeated lines`() {
        val body = """{"succeeded":false,"shortMsg":"Bad field","longMsg":"Bad field\nline 3 of the template"}"""
        val e = assertThrows<RenderError> { renderFile(options(transportOf { reply(body, 400, "application/json") })) }
        assertEquals(400, e.status)
        assertEquals("Bad field", e.shortMsg)
        assertEquals("Bad field\nline 3 of the template", e.longMsg)
        assertEquals(listOf("Bad field", "line 3 of the template"), e.lines)
        assertEquals("render failed (HTTP 400):", e.message)
    }

    @Test
    fun `a failure that is not JSON shows the start of the body, an empty 200 is a failure`() {
        val bad = assertThrows<RenderError> { renderFile(options(transportOf { reply("Bad gateway", 502) })) }
        assertEquals(502, bad.status)
        assertEquals(listOf("Bad gateway"), bad.lines)
        val empty = assertThrows<RenderError> { renderFile(options(transportOf { reply("", 200) })) }
        assertEquals(200, empty.status)
    }

    @Test
    fun `DNS and connection failures are RenderUnreachable`() {
        val dns = assertThrows<RenderUnreachable> {
            renderFile(options(failing(ENOTFOUND), url = "https://doc-render.aat.platform.hmcts.net"))
        }
        assertEquals(ENOTFOUND, dns.code)
        assertFalse(dns.tls)
        assertEquals("cannot resolve doc-render.aat.platform.hmcts.net (ENOTFOUND)", dns.message)
        val refused = assertThrows<RenderUnreachable> { renderFile(options(failing(ECONNREFUSED))) }
        assertFalse(refused.tls)
        assertEquals(ECONNREFUSED, refused.code)
        assertThrows<RenderUnreachable> {
            renderFile(options(RenderTransport { _, _, _ -> throw TransportException("timed out", timedOut = true) }))
        }
    }

    @Test
    fun `a signal is forwarded to the request and its abort is not reported as unreachable`() {
        val signal = CancellationSignal()
        val started = CountDownLatch(1)
        var forwarded: CancellationSignal? = null
        val transport = RenderTransport { _, s, _ ->
            forwarded = s
            val latch = CountDownLatch(1)
            s!!.onCancel { latch.countDown() }
            started.countDown()
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            throw RenderCancelled()
        }
        var thrown: Throwable? = null
        val worker = Thread { thrown = runCatching { renderFile(options(transport, signal = signal)) }.exceptionOrNull() }
        worker.start()
        assertTrue(started.await(10, TimeUnit.SECONDS))
        assertFalse(signal.isCancelled)
        signal.cancel()
        worker.join(10_000)
        assertTrue(thrown is RenderCancelled && thrown !is RenderUnreachable)
        assertTrue(forwarded === signal && signal.isCancelled)
    }

    @Test
    fun `a transport failure after cancelling is reported as cancelled`() {
        val signal = CancellationSignal()
        val transport = RenderTransport { _, _, _ ->
            signal.cancel()
            throw TransportException(FETCH_FAILED, ECONNRESET)
        }
        assertThrows<RenderCancelled> { renderFile(options(transport, signal = signal)) }
    }

    @Test
    fun `DOC_RENDER_URL is read on each call`() {
        val urls = ArrayList<String>()
        val transport = transportOf { urls.add(it.url); pdfReply() }
        renderFile(options(transport, env = { "http://one" }))
        renderFile(options(transport, env = { "http://two" }))
        assertEquals(listOf("http://one/api/render", "http://two/api/render"), urls)
    }

    @Test
    fun `an unknown format is rejected before any request`() {
        assertThrows<RenderOptionError> { RenderFormat.parse("rtf") }
        assertEquals(RenderFormat.PDF, RenderFormat.parse("pdf"))
        assertTrue(RenderOptionError("x") is IllegalArgumentException)
    }

    @Test
    fun `an empty DOC_RENDER_URL falls back to the default`() {
        val urls = ArrayList<String>()
        renderFile(options(transportOf { urls.add(it.url); pdfReply() }, env = { "" }))
        assertEquals(listOf("$DEFAULT_URL/api/render"), urls)
    }

    @Test
    fun `a malformed service URL is a RenderOptionError before any request, and the env var is checked too`() {
        val e = assertThrows<RenderOptionError> { renderFile(options(noRequest, url = "not a url")) }
        assertTrue(e.message!!.contains("not a valid URL: not a url"))
        assertThrows<RenderOptionError> { renderFile(options(noRequest, env = { "doc-render:8080" })) }
        val ftp = assertThrows<RenderOptionError> { renderFile(options(noRequest, url = "ftp://host")) }
        assertTrue(ftp.message!!.contains("http:// or https://"))
    }

    @Test
    fun `TLS and socket failures say the VPN or network is at fault and keep the code`() {
        val codes = listOf(
            "ERR_TLS_CERT_ALTNAME_INVALID", "ERR_SSL_WRONG_VERSION_NUMBER", "UNABLE_TO_VERIFY_LEAF_SIGNATURE", "CERT_HAS_EXPIRED",
            "SELF_SIGNED_CERT_IN_CHAIN", "DEPTH_ZERO_SELF_SIGNED_CERT", "UND_ERR_SOCKET", ECONNRESET,
        )
        for (code in codes) {
            val e = assertThrows<RenderUnreachable>(code) { renderFile(options(failing(code, causeMessage = "detail text"), url = "https://svc")) }
            assertTrue(e.tls)
            assertEquals(code, e.code)
            assertTrue(e.message!!.contains(code) && e.message!!.contains("VPN or the network is probably at fault"), e.message)
        }
    }

    @Test
    fun `another fetch failure keeps the cause code and message in the error`() {
        val e = assertThrows<RenderError> {
            renderFile(options(failing("UND_ERR_INVALID_ARG", causeMessage = "bad header"), url = "http://svc"))
        }
        assertEquals("request to http://svc failed: fetch failed (UND_ERR_INVALID_ARG: bad header)", e.message)
    }

    @Test
    fun `template and data each take bytes or an object, or a path, and exactly one of the two`(@TempDir dir: Path) {
        val docxPath = dir.resolve("My.docx")
        val dataPath = dir.resolve("d.json")
        Files.write(docxPath, docx)
        val raw = """{"amount": 100.00, "id": 12345678901234567890, "k": 1, "k": 2}"""
        Files.writeString(dataPath, raw)
        var seen: RenderRequest? = null
        val transport = transportOf { seen = it; pdfReply() }
        renderFile(options(transport, template = null, data = null, templatePath = docxPath, dataPath = dataPath))
        assertEquals("My.docx", part(seen!!, TEMPLATEFILE).filename)
        assertArrayEquals(docx, part(seen!!, TEMPLATEFILE).bytes)
        assertEquals(raw, part(seen!!, "data").text)

        renderFile(options(transport, data = JsonObject(mapOf("path" to JsonPrimitive("x")))))
        assertEquals("""{"path":"x"}""", part(seen!!, "data").text)

        assertThrows<RenderOptionError> { renderFile(options(noRequest, templatePath = docxPath)) }
        assertThrows<RenderOptionError> { renderFile(options(noRequest, template = null)) }
        assertThrows<RenderOptionError> { renderFile(options(noRequest, dataPath = dataPath)) }
        assertThrows<RenderOptionError> { renderFile(options(noRequest, data = null)) }
        assertNotNull(seen)
    }

    @Test
    fun `the JDK transport classifies a failure by its whole cause chain`() {
        val unresolved = java.net.ConnectException().apply { initCause(java.nio.channels.UnresolvedAddressException()) }
        val dns = JdkRenderTransport.classify(unresolved)
        assertEquals(FETCH_FAILED, dns.message)
        assertEquals(ENOTFOUND, dns.code)
        assertEquals("UnresolvedAddressException", dns.causeMessage)

        val wrappedHost = java.io.IOException(OUTER, java.net.UnknownHostException("doc-render.aat.platform.hmcts.net"))
        assertEquals(ENOTFOUND, JdkRenderTransport.classify(wrappedHost).code)
        assertEquals("doc-render.aat.platform.hmcts.net", JdkRenderTransport.classify(wrappedHost).causeMessage)

        val refused = JdkRenderTransport.classify(java.io.IOException(OUTER, java.net.ConnectException("Connection refused")))
        assertEquals(ECONNREFUSED, refused.code)
        assertEquals("Connection refused", refused.causeMessage)

        val tls = JdkRenderTransport.classify(java.io.IOException(OUTER, javax.net.ssl.SSLHandshakeException("PKIX path building failed")))
        assertEquals("ERR_TLS_SSLHANDSHAKEEXCEPTION", tls.code)

        val timeout = JdkRenderTransport.classify(java.io.IOException(OUTER, java.net.http.HttpTimeoutException("request timed out")))
        assertTrue(timeout.timedOut)

        val reset = JdkRenderTransport.classify(java.io.IOException(OUTER, java.io.IOException("Connection reset")))
        assertEquals(ECONNRESET, reset.code)
        assertEquals("Connection reset", reset.causeMessage)
    }

    @Test
    fun `a cancel listener can be removed`() {
        val signal = CancellationSignal()
        var called = false
        signal.onCancel { called = true }.invoke()
        signal.cancel()
        assertFalse(called)
    }
}
