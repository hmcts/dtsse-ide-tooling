package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import uk.gov.hmcts.docmosis.inferSchema

class MessagesTest {
    @Test
    fun `a pdf travels as a binary string that reads back byte for byte`() {
        val bytes = ByteArray(256) { it.toByte() }
        val message = Json.parseToJsonElement(HostMessages.pdf(3, 7, bytes)) as JsonObject
        assertEquals("pdf", (message["type"] as JsonPrimitive).content)
        assertEquals(3, (message["seq"] as JsonPrimitive).content.toInt())
        assertEquals(7, (message["request"] as JsonPrimitive).content.toInt())
        val text = (message["bytes"] as JsonPrimitive).content
        assertEquals(bytes.toList(), text.map { it.code.toByte() })
    }

    @Test
    fun `init carries the template schema in the shape the webview reads`() {
        val result = inferSchema(listOf(field("claimant.name"), rep("items", listOf(field("n")))))
        val message = Json.parseToJsonElement(HostMessages.init(TemplateInfo("T.docx", result.root, listOf("careful")), obj("""{"a":1}"""), ".hmcts-template-preview/T/default.json", "pdf.worker.min.mjs", false)) as JsonObject
        assertEquals(setOf("type", "template", "data", "dataPath", "workerUri", "dev"), message.keys)
        val template = message["template"] as JsonObject
        assertEquals(setOf("name", "schema", "warnings"), template.keys)
        assertEquals("object", ((template["schema"] as JsonObject)["kind"] as JsonPrimitive).content)
    }

    @Test
    fun `reads each message the webview sends`() {
        assertEquals(WebviewMessage.Ready, WebviewMessage.parse("""{"type":"ready"}"""))
        assertEquals(WebviewMessage.Render(4, obj("""{"a":"b"}"""), true), WebviewMessage.parse("""{"type":"render","id":4,"data":{"a":"b"},"dev":true}"""))
        assertEquals(WebviewMessage.CancelRender, WebviewMessage.parse("""{"type":"cancelRender"}"""))
        assertEquals(WebviewMessage.LoadData, WebviewMessage.parse("""{"type":"loadData"}"""))
        assertEquals(WebviewMessage.SaveData(obj("{}")), WebviewMessage.parse("""{"type":"saveData","data":{}}"""))
        assertEquals(WebviewMessage.OpenPdf, WebviewMessage.parse("""{"type":"openPdf"}"""))
        assertNull(WebviewMessage.parse("""{"type":"nonsense"}"""))
        assertNull(WebviewMessage.parse("""{"type":"render","id":1}"""))
    }
}
