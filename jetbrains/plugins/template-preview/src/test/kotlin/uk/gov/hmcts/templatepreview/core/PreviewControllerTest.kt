package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import uk.gov.hmcts.docmosis.InstructionNode
import uk.gov.hmcts.docmosis.RenderResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private const val INVALID = "invalid"

class PreviewControllerTest {
    @TempDir lateinit var root: Path

    private val tree: List<InstructionNode> =
        listOf(
            field("{dateFormat(d,'d MMMM yyyy','dd/MM/yyyy')}", listOf("d")),
            field("{dateFormat(served,'d MMMM yyyy')}", listOf("served")),
        )
    private val posted = CopyOnWriteArrayList<JsonObject>()
    private val errors = CopyOnWriteArrayList<String>()
    private val pool = Executors.newCachedThreadPool()
    private var chooser: (Path) -> Path? = { null }
    private lateinit var controller: PreviewController
    private lateinit var docx: Path

    private fun types() = posted.map { (it["type"] as JsonPrimitive).content }

    private fun start(delayMs: Long) {
        docx = root.resolve("Templates/T.docx")
        Files.createDirectories(docx.parent)
        Files.writeString(docx, "not read by the fake library")
        controller =
            PreviewController(
                docx = docx,
                root = root,
                post = { posted.add(Json.parseToJsonElement(it) as JsonObject) },
                ui =
                    object : PreviewUi {
                        override fun log(line: String) = Unit

                        override fun showError(text: String) {
                            errors.add(text)
                        }

                        override fun chooseDataFile(startDir: Path): Path? = chooser(startDir)

                        override fun reveal(file: Path) = Unit
                    },
                renderDir = root.resolve(".storage/render"),
                renderExecutor = pool,
                transport = FakeTransport {
                    Thread.sleep(delayMs)
                    RenderResponse(200, "application/pdf", "%PDF-fake".toByteArray())
                },
                readTree = { tree },
            )
        controller.handleSafely(WebviewMessage.Ready)
        until("init") { "init" in types() }
    }

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $what; posted ${types()}")
            Thread.sleep(10)
        }
    }

    private fun render(id: Int, data: String) = controller.handleSafely(WebviewMessage.Render(id, obj(data), false))

    @BeforeEach
    fun clear() {
        posted.clear()
    }

    @AfterEach
    fun stop() {
        controller.dispose()
        pool.shutdownNow()
    }

    private fun request(type: String) = (posted.first { (it["type"] as JsonPrimitive).content == type }["request"] as JsonPrimitive).content.toInt()

    @Test
    fun `discards a render in flight when the host refuses newer data`() {
        start(300)
        render(1, """{"d":"01/02/2020"}""")
        until("the first render to start") { "rendering" in types() }
        render(2, """{"d":"nonsense"}""")
        until("the refusal") { INVALID in types() }
        assertEquals(2, request(INVALID))
        Thread.sleep(500)
        assertTrue("pdf" !in types())
        assertTrue("renderError" !in types())

        render(3, """{"d":"01/02/2020"}""")
        until("the next render") { "pdf" in types() }
        assertEquals(3, request("pdf"))
    }

    @Test
    fun `discards a render in flight when the webview refuses newer data`() {
        start(300)
        render(1, """{"d":"01/02/2020"}""")
        until("the render to start") { "rendering" in types() }
        controller.handleSafely(WebviewMessage.CancelRender)
        Thread.sleep(500)
        assertTrue("pdf" !in types())
        assertTrue("renderError" !in types())
    }

    @Test
    fun `renders a date-time in a date whose template names no input format`() {
        start(0)
        render(1, """{"served":"2024-05-01T10:00:00"}""")
        until("a result") { INVALID in types() || "pdf" in types() }
        assertTrue("pdf" in types())
    }

    @Test
    fun `tells the user when saving the data fails`() {
        start(0)
        Files.writeString(root.resolve(".hmcts-template-preview"), "a file where the folder should be")
        controller.handleSafely(WebviewMessage.SaveData(obj("""{"d":"x"}""")))
        until("an error message") { errors.isNotEmpty() }
        assertTrue(Regex("couldn't save \\.hmcts-template-preview/Templates/T/default\\.json").containsMatchIn(errors[0]), errors[0])
        val last = posted.last()
        assertEquals("info", (last["type"] as JsonPrimitive).content)
        assertTrue((last["message"] as JsonPrimitive).content.startsWith("Couldn't save"))
    }

    @Test
    fun `shows an error for any message the host fails to handle`() {
        start(0)
        chooser = { throw IllegalStateException("dialog broke") }
        controller.handleSafely(WebviewMessage.LoadData)
        until("an error message") { errors.isNotEmpty() }
        assertEquals("HMCTS Template Preview: dialog broke", errors[0])
    }

    @Test
    fun `merges a chosen data file into the form`() {
        start(0)
        val file = root.resolve("data.json")
        Files.writeString(file, """{"d":"01/02/2020"}""")
        chooser = { file }
        controller.handleSafely(WebviewMessage.LoadData)
        assertEquals(JsonPrimitive("01/02/2020"), (posted.last()["data"] as JsonObject)["d"])
    }

    @Test
    fun `loads data saved by an earlier version and says where it will be saved`() {
        docx = root.resolve("Templates/T.docx")
        Files.createDirectories(docx.parent)
        Files.writeString(docx, "x")
        writeSidecar(root, legacySidecarPath(root, docx), obj("""{"d":"old"}"""))
        start(0)
        val init = posted.first { (it["type"] as JsonPrimitive).content == "init" }
        assertEquals(JsonPrimitive("old"), (init["data"] as JsonObject)["d"])
        assertTrue(posted.any { (it["type"] as JsonPrimitive).content == "info" && (it["message"] as JsonPrimitive).content.startsWith("Loaded data saved by an earlier version") })
    }
}
