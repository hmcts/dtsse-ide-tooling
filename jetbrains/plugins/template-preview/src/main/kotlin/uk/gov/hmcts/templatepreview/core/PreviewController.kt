package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import uk.gov.hmcts.docmosis.CancellationSignal
import uk.gov.hmcts.docmosis.InstructionNode
import uk.gov.hmcts.docmosis.InstructionRefs
import uk.gov.hmcts.docmosis.JdkRenderTransport
import uk.gov.hmcts.docmosis.ObjectSchema
import uk.gov.hmcts.docmosis.RenderTransport
import uk.gov.hmcts.docmosis.inferSchema
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executor

/** What the controller needs from the IDE. Every callback may arrive on any thread. */
interface PreviewUi {
    fun log(line: String)

    /** An error the user should see. */
    fun showError(text: String)

    /** Asks for a JSON file to merge into the form, starting in [startDir]; null when the user cancels. */
    fun chooseDataFile(startDir: Path): Path?

    /** Shows [file], a PDF just saved, to the user. */
    fun reveal(file: Path)
}

/** Resolved against the page, so the worker is served from the bundle with the script. */
const val WORKER_URI = "pdf.worker.min.mjs"

private class RenderRequest(val id: Int, val data: JsonObject, val dev: Boolean)

private class RenderOutput(val id: Int, val bytes: ByteArray, val pdfPath: Path)

/**
 * One open preview, free of the IDE: the webview's messages in, the template, render and saved data out.
 * [post] sends a JSON message to the webview.
 */
class PreviewController(
    private val docx: Path,
    private val root: Path,
    private val post: (String) -> Unit,
    private val ui: PreviewUi,
    private val renderDir: Path,
    renderExecutor: Executor,
    private val workerUri: String = WORKER_URI,
    private val transport: RenderTransport = JdkRenderTransport,
    private val env: (String) -> String? = System::getenv,
    readTree: (Path) -> List<InstructionNode> = ::readInstructionTree,
) {
    private val dataFile: Path = sidecarPath(root, docx)
    private val reader = CachedTemplateReader(docx, readTree)

    @Volatile private var lastPdf: Path? = null

    @Volatile private var schema: ObjectSchema? = null

    @Volatile private var instructions: List<InstructionRefs> = emptyList()

    @Volatile private var tree: List<InstructionNode>? = null

    private val renderer =
        LatestRenderer(
            object : LatestRendererHandlers<RenderRequest, RenderOutput> {
                override fun run(request: RenderRequest, seq: Int, signal: CancellationSignal): RenderOutput {
                    val result = renderPdf(docx, request.data, request.dev, renderDir, signal, transport, env)
                    return RenderOutput(request.id, result.bytes, result.pdfPath)
                }

                override fun onStart(seq: Int) = post(HostMessages.rendering(seq))

                override fun onResult(seq: Int, result: RenderOutput) {
                    lastPdf = result.pdfPath
                    post(HostMessages.pdf(seq, result.id, result.bytes))
                }

                override fun onError(seq: Int, error: Throwable, request: RenderRequest) {
                    if (error is RenderAbortedError) return
                    ui.log("Render $seq failed: ${errorMessage(error)}")
                    val failures = parseRenderFailures(if (error is RenderFailure) error.lines.joinToString("\n") else errorMessage(error))
                    val fields =
                        failures.flatMap { failure ->
                            fieldsForFailure(failure, instructions, schema).map { RenderErrorField(it, failure.reason) }
                        }
                    post(HostMessages.renderError(seq, request.id, errorMessage(error), fields))
                }
            },
            renderExecutor,
        )

    fun dispose() = renderer.cancel()

    /** Reads the template, or returns null when it hasn't changed since the last read. */
    private fun loadTemplate(force: Boolean): TemplateInfo? {
        val read = reader.read()
        if (!force && read === tree) return null
        tree = read
        val result = inferSchema(read)
        schema = result.root
        instructions = result.refs
        return TemplateInfo(docx.fileName.toString(), result.root, result.warnings)
    }

    /** Called when the .docx has changed on disk. */
    fun reloadTemplate() {
        try {
            loadTemplate(false)?.let { post(HostMessages.template(it)) }
        } catch (e: Exception) {
            tree = null
            post(HostMessages.templateError(errorMessage(e)))
        }
    }

    fun handleSafely(message: WebviewMessage) {
        try {
            handle(message)
        } catch (e: Exception) {
            ui.log("Couldn't handle $message: ${errorMessage(e)}")
            ui.showError("HMCTS Template Preview: ${errorMessage(e)}")
        }
    }

    fun handle(message: WebviewMessage) {
        when (message) {
            WebviewMessage.Ready -> init()
            is WebviewMessage.Render -> {
                try {
                    writeSidecar(root, dataFile, message.data)
                } catch (e: Exception) {
                    ui.log("Couldn't save $dataFile: ${errorMessage(e)}")
                }
                schema?.let { current ->
                    val issues = renderBlockers(current, message.data, message.dev)
                    if (issues.isNotEmpty()) {
                        renderer.cancel()
                        post(HostMessages.invalid(message.id, issues))
                        return
                    }
                }
                renderer.request(RenderRequest(message.id, message.data, message.dev))
            }
            WebviewMessage.CancelRender -> renderer.cancel()
            WebviewMessage.LoadData -> loadData()
            is WebviewMessage.SaveData -> saveData(message.data)
            WebviewMessage.OpenPdf -> openPdf()
        }
    }

    private fun init() {
        val template =
            try {
                loadTemplate(true)!!
            } catch (e: Exception) {
                tree = null
                ui.log("Couldn't read $docx: ${errorMessage(e)}")
                post(HostMessages.templateError(errorMessage(e)))
                return
            }
        var data = JsonObject(emptyMap())
        try {
            readTemplateSidecar(root, docx)?.let { saved ->
                data = saved.data
                if (saved.from != dataFile) {
                    post(
                        HostMessages.info(
                            "Loaded data saved by an earlier version from ${root.relativize(saved.from)}; it will be saved to ${root.relativize(dataFile)}.",
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            post(HostMessages.info("Ignored unreadable $dataFile: ${errorMessage(e)}"))
        }
        post(HostMessages.init(template, data, root.relativize(dataFile).toString(), workerUri, false))
    }

    private fun saveData(data: JsonObject) {
        val relative = root.relativize(dataFile)
        try {
            writeSidecar(root, dataFile, data)
        } catch (e: Exception) {
            ui.log("Couldn't save $dataFile: ${errorMessage(e)}")
            post(HostMessages.info("Couldn't save $relative: ${errorMessage(e)}"))
            ui.showError("HMCTS Template Preview: couldn't save $relative: ${errorMessage(e)}")
            return
        }
        post(HostMessages.info("Saved $relative"))
    }

    private fun loadData() {
        val file = ui.chooseDataFile(dataFile.parent) ?: return
        try {
            val parsed = Json.parseToJsonElement(Files.readString(file))
            if (parsed !is JsonObject) throw IllegalArgumentException("the file must contain a JSON object")
            post(HostMessages.data(parsed))
        } catch (e: Exception) {
            post(HostMessages.info("Couldn't load ${file.fileName}: ${errorMessage(e)}"))
        }
    }

    private fun openPdf() {
        val pdf = lastPdf
        if (pdf == null) {
            post(HostMessages.info("Render the template first."))
            return
        }
        val target = dataFile.resolveSibling("${docx.fileName.toString().substringBeforeLast('.')}.pdf")
        ensureSidecarFolder(root, dataFile)
        Files.copy(pdf, target, StandardCopyOption.REPLACE_EXISTING)
        ui.reveal(target)
        post(HostMessages.info("Saved ${root.relativize(target)}"))
    }
}
