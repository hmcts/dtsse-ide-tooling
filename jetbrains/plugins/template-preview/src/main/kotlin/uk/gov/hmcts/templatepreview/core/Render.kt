package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.JsonObject
import uk.gov.hmcts.docmosis.CancellationSignal
import uk.gov.hmcts.docmosis.RenderCancelled
import uk.gov.hmcts.docmosis.RenderError
import uk.gov.hmcts.docmosis.RenderFormat
import uk.gov.hmcts.docmosis.RenderOptions
import uk.gov.hmcts.docmosis.RenderTransport
import uk.gov.hmcts.docmosis.RenderUnreachable
import uk.gov.hmcts.docmosis.JdkRenderTransport
import uk.gov.hmcts.docmosis.renderFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor

/** The service's [RenderError] with its error lines appended to the message, so one string says everything. */
class RenderFailure(error: RenderError) :
    Exception(if (error.lines.isNotEmpty()) "${error.message}\n${error.lines.joinToString("\n")}" else error.message) {
    val status: Int = error.status
    val lines: List<String> = error.lines
}

class RenderAbortedError : Exception("Render cancelled")

/** The file name stem for a template's render files, unique per template path. */
fun renderStem(docx: Path): String = "${docx.fileName.toString().substringBeforeLast('.')}-${shortHash(docx)}"

class PdfOutput(val pdfPath: Path, val bytes: ByteArray)

/** Renders the template on the hosted dtsse-doc-render and writes the PDF to the output folder. */
fun renderPdf(
    docx: Path,
    data: JsonObject,
    dev: Boolean,
    outDir: Path,
    signal: CancellationSignal? = null,
    transport: RenderTransport = JdkRenderTransport,
    env: (String) -> String? = System::getenv,
): PdfOutput {
    if (signal?.isCancelled == true) throw RenderAbortedError()
    Files.createDirectories(outDir)
    val pdfPath = outDir.resolve("${renderStem(docx)}.pdf")
    val bytes =
        try {
            renderFile(
                RenderOptions(
                    templatePath = docx,
                    data = data,
                    format = RenderFormat.PDF,
                    devMode = dev,
                    signal = signal,
                    transport = transport,
                    env = env,
                ),
            ).bytes
        } catch (e: RenderCancelled) {
            throw RenderAbortedError()
        } catch (e: RenderUnreachable) {
            if (signal?.isCancelled == true) throw RenderAbortedError()
            throw IllegalStateException(
                if (e.tls) e.message else "Can't reach dtsse-doc-render: is the VPN connected? (${e.message})",
                e,
            )
        } catch (e: RenderError) {
            if (signal?.isCancelled == true) throw RenderAbortedError()
            throw RenderFailure(e)
        }
    Files.write(pdfPath, bytes)
    return PdfOutput(pdfPath, bytes)
}

interface LatestRendererHandlers<Request, Result> {
    fun run(request: Request, seq: Int, signal: CancellationSignal): Result

    fun onStart(seq: Int)

    fun onResult(seq: Int, result: Result)

    fun onError(seq: Int, error: Throwable, request: Request)
}

/**
 * Runs one render at a time and keeps only the newest waiting request. Every request gets a sequence number,
 * and a result is delivered only if no newer request or cancel has been made since.
 */
class LatestRenderer<Request, Result>(
    private val handlers: LatestRendererHandlers<Request, Result>,
    private val executor: Executor,
) {
    private val lock = Any()
    private var seq = 0
    private var running = false
    private var pending: Pair<Request, Int>? = null
    private var inFlight: CancellationSignal? = null

    fun request(request: Request): Int =
        synchronized(lock) {
            val next = ++seq
            pending = request to next
            if (!running) {
                running = true
                executor.execute(::drain)
            }
            next
        }

    /** Drops the waiting request and aborts the running one, so neither delivers anything. */
    fun cancel() {
        val signal =
            synchronized(lock) {
                seq++
                pending = null
                inFlight
            }
        signal?.cancel()
    }

    private fun drain() {
        while (true) {
            val (request, current, signal) =
                synchronized(lock) {
                    val next = pending
                    if (next == null) {
                        running = false
                        return
                    }
                    pending = null
                    val s = CancellationSignal()
                    inFlight = s
                    Triple(next.first, next.second, s)
                }
            try {
                handlers.onStart(current)
                val result = handlers.run(request, current, signal)
                synchronized(lock) { if (current == seq) handlers.onResult(current, result) }
            } catch (error: Throwable) {
                synchronized(lock) { if (current == seq) handlers.onError(current, error, request) }
            } finally {
                synchronized(lock) { inFlight = null }
            }
        }
    }
}
