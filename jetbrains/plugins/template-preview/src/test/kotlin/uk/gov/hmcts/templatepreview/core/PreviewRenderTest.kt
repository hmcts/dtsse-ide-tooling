package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import uk.gov.hmcts.docmosis.CancellationSignal
import uk.gov.hmcts.docmosis.RenderCancelled
import uk.gov.hmcts.docmosis.RenderRequest
import uk.gov.hmcts.docmosis.RenderResponse
import uk.gov.hmcts.docmosis.RenderTransport
import uk.gov.hmcts.docmosis.TransportException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

private const val PDF_FAKE = "%PDF-fake"
private const val HTML_SIGN_IN_HTML = "<html>sign in</html>"
private const val A_X_DOCX = "A/X.docx"
private const val RESULT_2 = "result 2"
private const val RESULT_2_B = "result 2 B"
private const val START_1 = "start 1"
private const val START_3 = "start 3"
private const val START_4 = "start 4"

private val PDF = PDF_FAKE.toByteArray()

/** A transport that records the request and answers with a PDF, or whatever the handler returns. */
class FakeTransport(private val handler: (RenderRequest) -> RenderResponse = { RenderResponse(200, "application/pdf", PDF) }) : RenderTransport {
    val calls = CopyOnWriteArrayList<RenderRequest>()

    override fun send(request: RenderRequest, signal: CancellationSignal?, timeoutMs: Long): RenderResponse {
        calls.add(request)
        return handler(request)
    }
}

private fun RenderRequest.part(name: String) = parts.first { it.name == name }

class PreviewRenderTest {
    @TempDir lateinit var tmp: Path

    private fun template(): Path = tmp.resolve("T.docx").also { Files.writeString(it, "PK-not-read") }

    private fun render(docx: Path, transport: RenderTransport, dev: Boolean = false, signal: CancellationSignal? = null, env: (String) -> String? = { null }) =
        renderPdf(docx, obj("""{"a":1}"""), dev, tmp.resolve("out"), signal, transport, env)

    @Test
    fun `posts the template and data to the service and writes the PDF`() {
        val transport = FakeTransport()
        val result = render(template(), transport)
        assertEquals(PDF_FAKE, Files.readString(result.pdfPath))
        assertEquals(PDF_FAKE, String(result.bytes))
        assertTrue(transport.calls[0].url.endsWith("/api/render"))
        assertEquals("""{"a":1}""", transport.calls[0].part("data").text)
        assertEquals("pdf", transport.calls[0].part("outputFormat").text)
        assertEquals("false", transport.calls[0].part("devMode").text)
    }

    @Test
    fun `sets devMode when asked`() {
        val transport = FakeTransport()
        render(template(), transport, dev = true)
        assertEquals("true", transport.calls[0].part("devMode").text)
    }

    @Test
    fun `sends to DOC_RENDER_URL when it is set`() {
        val transport = FakeTransport()
        render(template(), transport, env = { if (it == "DOC_RENDER_URL") "https://doc-render.example" else null })
        assertEquals("https://doc-render.example/api/render", transport.calls[0].url)
    }

    @Test
    fun `rejects with the service's error lines when the render fails`() {
        val body = """{"shortMsg":"Bad template","longMsg":"Unknown field: <<x>> (word/document.xml, paragraph 2)"}"""
        val transport = FakeTransport { RenderResponse(400, "application/json", body.toByteArray()) }
        val error = assertThrows(RenderFailure::class.java) { render(template(), transport) }
        assertTrue(error.message!!.contains("render failed (HTTP 400)"))
        assertTrue("Unknown field: <<x>> (word/document.xml, paragraph 2)" in error.lines)
    }

    @Test
    fun `keeps the library message for a failure that never got an HTTP status`() {
        val transport = FakeTransport { throw TransportException("fetch failed", "UND_ERR_INVALID_ARG", "bad header") }
        val error = assertThrows(RenderFailure::class.java) { render(template(), transport) }
        assertEquals(0, error.status)
        assertEquals("request to https://doc-render.aat.platform.hmcts.net failed: fetch failed (UND_ERR_INVALID_ARG: bad header)", error.message)
        assertTrue("undefined" !in error.message!!)
    }

    @Test
    fun `explains a 200 response that is not a PDF, with the start of what came back`() {
        val transport = FakeTransport { RenderResponse(200, "text/html", HTML_SIGN_IN_HTML.toByteArray()) }
        val error = assertThrows(RenderFailure::class.java) { render(template(), transport) }
        assertTrue(error.message!!.contains("the response is not a pdf (HTTP 200, content-type text/html)"))
        assertTrue(error.message!!.contains(HTML_SIGN_IN_HTML))
        assertEquals(listOf(HTML_SIGN_IN_HTML), error.lines)
    }

    @Test
    fun `asks whether the VPN is connected when the service cannot be reached`() {
        val transport = FakeTransport { throw TransportException("fetch failed", "ENOTFOUND", "ENOTFOUND") }
        val error = assertThrows(IllegalStateException::class.java) { render(template(), transport) }
        assertTrue(error.message!!.contains("Can't reach dtsse-doc-render: is the VPN connected?"))
    }

    @Test
    fun `keeps the files of templates with the same name in different folders apart`() {
        Files.createDirectories(tmp.resolve("A"))
        Files.createDirectories(tmp.resolve("B"))
        Files.writeString(tmp.resolve(A_X_DOCX), "a")
        Files.writeString(tmp.resolve("B/X.docx"), "b")
        val a = render(tmp.resolve(A_X_DOCX), FakeTransport())
        val b = render(tmp.resolve("B/X.docx"), FakeTransport())
        assertNotEquals(a.pdfPath, b.pdfPath)
        assertTrue(Regex("X-[0-9a-f]{8}").matches(renderStem(tmp.resolve(A_X_DOCX))))
    }

    @Test
    fun `cancels the request and rejects with RenderAbortedError when aborted`() {
        val signal = CancellationSignal()
        val started = CountDownLatch(1)
        val transport =
            FakeTransport {
                started.countDown()
                val released = CountDownLatch(1)
                signal.onCancel { released.countDown() }
                assertTrue(released.await(5, TimeUnit.SECONDS))
                throw RenderCancelled()
            }
        val canceller = Thread { assertTrue(started.await(5, TimeUnit.SECONDS)); signal.cancel() }.also { it.start() }
        assertThrows(RenderAbortedError::class.java) { render(template(), transport, signal = signal) }
        canceller.join()
    }

    @Test
    fun `rejects at once when already aborted`() {
        val signal = CancellationSignal().also { it.cancel() }
        val transport = FakeTransport()
        assertThrows(RenderAbortedError::class.java) { render(template(), transport, signal = signal) }
        assertEquals(0, transport.calls.size)
    }
}

class LatestRendererTest {
    private class Harness {
        val events = CopyOnWriteArrayList<String>()
        val releases = java.util.concurrent.ConcurrentHashMap<Int, CountDownLatch>()
        val results = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val signals = java.util.concurrent.ConcurrentHashMap<Int, CancellationSignal>()
        var failing = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        val renderer =
            LatestRenderer(
                object : LatestRendererHandlers<String, String> {
                    override fun run(request: String, seq: Int, signal: CancellationSignal): String {
                        signals[seq] = signal
                        val gate = releases.computeIfAbsent(seq) { CountDownLatch(1) }
                        assertTrue(gate.await(5, TimeUnit.SECONDS))
                        check(seq !in failing) { "boom" }
                        return results[seq] ?: request.uppercase()
                    }

                    override fun onStart(seq: Int) {
                        events.add("start $seq")
                    }

                    override fun onResult(seq: Int, result: String) {
                        events.add("result $seq $result")
                    }

                    override fun onError(seq: Int, error: Throwable, request: String) {
                        events.add("error $seq ${error.message}")
                    }
                },
                Executor { Thread(it).start() },
            )

        fun release(seq: Int) = releases.computeIfAbsent(seq) { CountDownLatch(1) }.countDown()

        fun await(what: String, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 5000
            while (!condition()) {
                if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $what; events $events")
                Thread.sleep(5)
            }
        }

        fun settle() = Thread.sleep(80)
    }

    @Test
    fun `delivers a result when nothing newer was requested`() {
        val h = Harness()
        h.renderer.request("a")
        h.await("start") { START_1 in h.events }
        h.release(1)
        h.await("result") { "result 1 A" in h.events }
        assertEquals(listOf(START_1, "result 1 A"), h.events)
    }

    @Test
    fun `drops the stale result and runs only the newest waiting request`() {
        val h = Harness()
        h.renderer.request("a")
        h.await(START_1) { START_1 in h.events }
        h.renderer.request("b")
        h.renderer.request("c")
        h.release(1)
        h.await(START_3) { START_3 in h.events }
        h.release(3)
        h.await("result 3") { "result 3 C" in h.events }
        assertEquals(listOf(START_1, START_3, "result 3 C"), h.events)
        assertTrue(!h.releases.containsKey(2))
    }

    @Test
    fun `drops a stale error as well`() {
        val h = Harness()
        h.failing.add(1)
        h.renderer.request("a")
        h.renderer.request("b")
        h.release(1)
        h.release(2)
        h.await(RESULT_2) { h.events.any { it.startsWith(RESULT_2) } }
        assertEquals(listOf(RESULT_2_B), h.events.filter { it.startsWith("result") || it.startsWith("error") })
    }

    @Test
    fun `cancel drops the running request and the waiting one, and aborts the running one`() {
        val h = Harness()
        h.renderer.request("a")
        h.await(START_1) { START_1 in h.events }
        h.renderer.request("b")
        h.renderer.cancel()
        assertTrue(h.signals.getValue(1).isCancelled)
        h.release(1)
        h.settle()
        assertEquals(listOf(START_1), h.events)
        assertTrue(!h.releases.containsKey(2))

        h.renderer.request("c")
        h.await(START_4) { START_4 in h.events }
        h.release(4)
        h.await("result 4") { "result 4 C" in h.events }
        assertEquals(listOf(START_1, START_4, "result 4 C"), h.events)
    }

    @Test
    fun `cancel drops an error from the cancelled request`() {
        val h = Harness()
        h.failing.add(1)
        h.renderer.request("a")
        h.await(START_1) { START_1 in h.events }
        h.renderer.cancel()
        h.release(1)
        h.settle()
        assertEquals(listOf(START_1), h.events)
    }

    @Test
    fun `reports an error for the latest request and keeps working afterwards`() {
        val h = Harness()
        h.failing.add(1)
        h.release(1)
        h.release(2)
        h.renderer.request("a")
        h.await("error 1") { "error 1 boom" in h.events }
        h.renderer.request("b")
        h.await(RESULT_2) { RESULT_2_B in h.events }
        assertEquals(listOf(START_1, "error 1 boom", "start 2", RESULT_2_B), h.events)
    }
}
