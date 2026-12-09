package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonObject
import uk.gov.hmcts.ide.common.CancelToken
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.notify.tools.NotifyPreview
import uk.gov.hmcts.notify.tools.NotifyProduct
import uk.gov.hmcts.notify.tools.NotifyTemplate
import uk.gov.hmcts.notify.tools.TemplateType
import uk.gov.hmcts.notify.tools.apiPersonalisation
import uk.gov.hmcts.notify.tools.findPlaceholders
import uk.gov.hmcts.notify.tools.templateAdminUrl
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

data class DiffSide(val title: String, val text: String)

/** What an editor session needs from the IDE around it. */
interface EditorEnvironment {
    /** Sends [json] to the editor's webview. */
    fun post(json: String)

    fun setTitle(title: String)

    fun copyToClipboard(text: String)

    fun openExternal(url: String)

    fun showDiff(title: String, left: DiffSide, right: DiffSide)

    /** Asks for a JSON file to load, starting in [startIn]; null when the person cancels. */
    fun chooseDataFile(startIn: Path): Path?

    fun showError(message: String)

    fun log(line: String)
}

private data class PreviewRequest(val id: Int, val data: JsonObject)

private data class PreviewOutput(val id: Int, val preview: NotifyPreview, val missing: List<String>)

/**
 * The host side of one editor panel: loads the template, answers the webview's messages, previews through Notify and
 * keeps the template's saved data and draft.
 *
 * [pool] runs everything off the event dispatch thread. Messages that touch the template, its files or the key run
 * one at a time in the order they arrived; previews run on their own so a newer one can replace an older.
 */
class NotifyEditorSession(
    private val service: NotifyService,
    private val env: EditorEnvironment,
    private val product: NotifyProduct,
    private val templateId: String,
    storageRoot: Path,
    pool: Executor,
) {
    private val storage = NotifyStorage(storageRoot, product.id, templateId)
    private val lane = SerialExecutor(pool) { env.log("A Notify task of $templateId failed: ${errorMessage(it)}") }
    private val renderer: LatestRenderer<PreviewRequest, PreviewOutput>
    private val loadPending = AtomicBoolean(false)

    @Volatile private var template: NotifyTemplate? = null

    @Volatile private var loadFailed = false

    @Volatile private var disposed = false

    /** The Notify version the saved draft was started from, while there is one. */
    private var draftBase: Int? = null

    init {
        renderer =
            LatestRenderer(
                pool,
                object : LatestRendererHandlers<PreviewRequest, PreviewOutput> {
                    override fun run(request: PreviewRequest, seq: Int, cancel: CancelToken) = preview(request, cancel)

                    override fun onStart(seq: Int) = post(EditorMessages.previewing(seq))

                    override fun onResult(seq: Int, result: PreviewOutput) =
                        post(EditorMessages.preview(seq, result.id, previewContent(result.preview), result.missing))

                    override fun onError(seq: Int, error: Throwable, request: PreviewRequest) {
                        env.log("Notify preview $seq of $templateId failed: ${errorMessage(error)}")
                        post(EditorMessages.previewError(seq, request.id, errorMessage(error)))
                    }
                },
            )
    }

    /** True when the template failed to load and hasn't been loaded again since. */
    val failed: Boolean get() = loadFailed && !loadPending.get()

    fun dispose() {
        disposed = true
        renderer.cancel()
    }

    /** Loads the template and the saved data and draft, unless a load is already under way. */
    fun load() {
        if (disposed || !loadPending.compareAndSet(false, true)) return
        lane.execute {
            try {
                init()
            } catch (e: Throwable) {
                loadFailed = true
                env.log("Couldn't load Notify template $templateId for ${product.label}: ${errorMessage(e)}")
                post(EditorMessages.loadError(errorMessage(e)))
                if (e is CancellationException) throw e
            } finally {
                loadPending.set(false)
            }
        }
    }

    private fun post(json: String) {
        if (!disposed) env.post(json)
    }

    /** Handles a message from the webview; [json] is its text. */
    fun receive(json: String) {
        val message = parseEditorMessage(json) ?: return
        when (message) {
            EditorToHost.Ready, EditorToHost.Retry -> load()
            is EditorToHost.Preview -> renderer.request(PreviewRequest(message.id, message.data))
            EditorToHost.CancelPreview -> renderer.cancel()
            else -> lane.execute { handleSafely(message) }
        }
    }

    private fun handleSafely(message: EditorToHost) {
        try {
            handle(message)
        } catch (e: Throwable) {
            env.log("Couldn't handle \"${message.type}\": ${errorMessage(e)}")
            env.showError("GOV.UK Notify Templates: ${errorMessage(e)}")
        }
    }

    private fun handle(message: EditorToHost) {
        when (message) {
            is EditorToHost.DataChanged ->
                try {
                    storage.writeData(message.data)
                } catch (e: Exception) {
                    env.log("Couldn't save ${storage.dataFile}: ${errorMessage(e)}")
                }
            is EditorToHost.SaveData -> saveData(message.data)
            EditorToHost.LoadData -> loadData()
            is EditorToHost.SaveDraft -> saveDraft(message.subject, message.body)
            EditorToHost.DiscardDraft -> {
                draftBase = null
                storage.deleteDraft()
                post(EditorMessages.info("Reverted to Notify's version."))
            }
            is EditorToHost.Copy -> {
                env.copyToClipboard(message.text)
                post(EditorMessages.info("Copied the ${message.what}. Paste it into the template in Notify."))
            }
            is EditorToHost.ShowDiff -> showDiff(message.subject, message.body)
            EditorToHost.OpenInNotify -> env.openExternal(templateAdminUrl(service.client(product).serviceId, templateId))
            else -> Unit
        }
    }

    private fun init() {
        if (loadFailed) post(EditorMessages.loading())
        val loaded =
            try {
                service.client(product).getTemplate(templateId).also { loadFailed = false }
            } catch (e: Throwable) {
                loadFailed = true
                env.log("Couldn't load Notify template $templateId for ${product.label}: ${errorMessage(e)}")
                post(EditorMessages.loadError(errorMessage(e)))
                return
            }
        template = loaded
        env.setTitle("Notify: ${loaded.name}")

        var data = JsonObject(emptyMap())
        var draft: Draft? = null
        try {
            data = storage.readData() ?: data
        } catch (e: Exception) {
            post(EditorMessages.info("Ignored unreadable ${storage.relative(storage.dataFile)}: ${errorMessage(e)}"))
        }
        try {
            draft = storage.readDraft()
        } catch (e: Exception) {
            post(EditorMessages.info("Ignored unreadable ${storage.relative(storage.draftFile)}: ${errorMessage(e)}"))
        }
        draftBase = draft?.baseVersion
        post(
            EditorMessages.init(
                product,
                editorTemplate(loaded),
                data,
                storage.relative(storage.dataFile),
                draft,
                staleDraft = draft != null && draft.baseVersion < loaded.version,
            ),
        )
    }

    private fun preview(request: PreviewRequest, cancel: CancelToken): PreviewOutput {
        val loaded = template ?: throw IllegalStateException("The template has not loaded.")
        val placeholders = findPlaceholders(loaded.subject, loaded.body)
        val (personalisation, missing) = apiPersonalisation(placeholders, request.data)
        val preview = service.client(product).previewTemplate(templateId, personalisation, cancel)
        return PreviewOutput(request.id, preview, missing)
    }

    private fun saveDraft(subject: String, body: String) {
        val loaded = template ?: return
        val notify = editorTemplate(loaded)
        if (subject == notify.subject && body == notify.body) {
            draftBase = null
            storage.deleteDraft()
            return
        }
        val base = draftBase ?: loaded.version
        draftBase = base
        storage.writeDraft(Draft(subject, body, base))
    }

    private fun showDiff(subject: String, body: String) {
        val loaded = template ?: return
        val notify = editorTemplate(loaded)
        fun text(s: String, b: String) = if (notify.type == TemplateType.SMS) "$b\n" else "Subject: $s\n\n$b\n"
        env.showDiff(
            "${notify.name}: Notify v${notify.version} ↔ draft",
            DiffSide("Notify v${notify.version}", text(notify.subject, notify.body)),
            DiffSide("Draft", text(subject, body)),
        )
    }

    private fun saveData(data: JsonObject) {
        val relative = storage.relative(storage.dataFile)
        try {
            storage.writeData(data)
        } catch (e: Exception) {
            post(EditorMessages.info("Couldn't save $relative: ${errorMessage(e)}"))
            env.showError("GOV.UK Notify Templates: couldn't save $relative: ${errorMessage(e)}")
            return
        }
        post(EditorMessages.info("Saved $relative"))
    }

    private fun loadData() {
        val file = env.chooseDataFile(storage.dataFile.parent) ?: return
        try {
            val json = JsonTree.parse(Files.readString(file)) ?: throw IllegalArgumentException("it isn't valid JSON")
            val parsed = json.obj() ?: throw IllegalArgumentException("the file must contain a JSON object")
            post(EditorMessages.data(parsed))
        } catch (e: Exception) {
            post(EditorMessages.info("Couldn't load ${file.fileName}: ${errorMessage(e)}"))
        }
    }
}
