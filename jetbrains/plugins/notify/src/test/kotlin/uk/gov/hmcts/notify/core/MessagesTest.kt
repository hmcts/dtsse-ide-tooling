package uk.gov.hmcts.notify.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import uk.gov.hmcts.notify.tools.NotifyPreview
import uk.gov.hmcts.notify.tools.NotifyProduct
import uk.gov.hmcts.notify.tools.TemplateType

class MessagesTest {
    private val sptribs = NotifyProduct("sptribs", "SPTribs", "sptribs-aat", "uk-gov-notify-api-key")
    private val template = EditorTemplate("t1", "Hearing notice", TemplateType.EMAIL, 3, "Subject", "Body")

    @Test
    fun `lists products for the side view, with a note only where there is one`() {
        val noted = NotifyProduct("civil", "Civil", "civil-aat", "k", "careful")
        assertEquals(
            obj(
                """{"type":"init","products":[{"id":"sptribs","label":"SPTribs","vault":"sptribs-aat","secret":"uk-gov-notify-api-key"},
                   {"id":"civil","label":"Civil","vault":"civil-aat","secret":"k","note":"careful"}],"selected":"civil"}""",
            ),
            obj(PickerMessages.init(listOf(sptribs, noted), "civil")),
        )
        assertEquals(obj("""{"type":"init","products":[]}"""), obj(PickerMessages.init(emptyList(), null)))
    }

    @Test
    fun `sends the side view's loading, templates, error and status messages`() {
        assertEquals(obj("""{"type":"loading","product":"p","message":"m"}"""), obj(PickerMessages.loading("p", "m")))
        assertEquals(
            obj("""{"type":"templates","product":"p","templates":[{"id":"t","name":"N","type":"sms"}],"status":"s"}"""),
            obj(PickerMessages.templates("p", listOf(TemplateSummary("t", "N", TemplateType.SMS)), "s")),
        )
        assertEquals(obj("""{"type":"error","product":"p","message":"m"}"""), obj(PickerMessages.error("p", "m")))
        assertEquals(obj("""{"type":"status","message":"m"}"""), obj(PickerMessages.status("m")))
    }

    @Test
    fun `sends the editor everything it needs to start, leaving out a draft there isn't`() {
        val without = obj(EditorMessages.init(sptribs, template, obj("""{"a":"b"}"""), "x/default.json", null, false))
        assertEquals(
            obj(
                """{"type":"init","product":{"id":"sptribs","label":"SPTribs"},
                   "template":{"id":"t1","name":"Hearing notice","type":"email","version":3,"subject":"Subject","body":"Body"},
                   "data":{"a":"b"},"dataPath":"x/default.json","staleDraft":false}""",
            ),
            without,
        )
        val with = obj(EditorMessages.init(sptribs, template, obj("{}"), "p", Draft("s", "b", 1), true))
        assertEquals(obj("""{"subject":"s","body":"b","baseVersion":1}"""), with["draft"])
    }

    @Test
    fun `sends the editor's preview messages, leaving out a missing subject and HTML`() {
        assertEquals(
            obj("""{"type":"preview","seq":2,"request":5,"preview":{"body":"B"},"missing":["x"]}"""),
            obj(EditorMessages.preview(2, 5, PreviewContent(null, "B", null), listOf("x"))),
        )
        assertEquals(
            obj("""{"type":"preview","seq":1,"request":1,"preview":{"subject":"S","body":"B","html":"<p>B</p>"},"missing":[]}"""),
            obj(EditorMessages.preview(1, 1, PreviewContent("S", "B", "<p>B</p>"), emptyList())),
        )
        assertEquals(obj("""{"type":"previewing","seq":4}"""), obj(EditorMessages.previewing(4)))
        assertEquals(obj("""{"type":"previewError","seq":4,"request":3,"message":"m"}"""), obj(EditorMessages.previewError(4, 3, "m")))
        assertEquals(obj("""{"type":"loading"}"""), obj(EditorMessages.loading()))
        assertEquals(obj("""{"type":"loadError","message":"m"}"""), obj(EditorMessages.loadError("m")))
        assertEquals(obj("""{"type":"data","data":{"a":1}}"""), obj(EditorMessages.data(obj("""{"a":1}"""))))
        assertEquals(obj("""{"type":"info","message":"m"}"""), obj(EditorMessages.info("m")))
    }

    @Test
    fun `drops an empty subject and HTML from a Notify preview`() {
        assertEquals(PreviewContent(null, "B", null), previewContent(NotifyPreview("t", TemplateType.SMS, 1, "B", "", "")))
    }

    @Test
    fun `reads every message the side view sends`() {
        assertEquals(PickerToHost.Ready, parsePickerMessage("""{"type":"ready"}"""))
        assertEquals(PickerToHost.SelectProduct("p"), parsePickerMessage("""{"type":"selectProduct","product":"p"}"""))
        assertEquals(PickerToHost.Refresh, parsePickerMessage("""{"type":"refresh"}"""))
        assertEquals(PickerToHost.OpenTemplate("t"), parsePickerMessage("""{"type":"openTemplate","template":"t"}"""))
    }

    @Test
    fun `reads every message the editor sends`() {
        val data = obj("""{"a":"b"}""")
        assertEquals(EditorToHost.Ready, parseEditorMessage("""{"type":"ready"}"""))
        assertEquals(EditorToHost.Retry, parseEditorMessage("""{"type":"retry"}"""))
        assertEquals(EditorToHost.Preview(4, data), parseEditorMessage("""{"type":"preview","id":4,"data":{"a":"b"}}"""))
        assertEquals(EditorToHost.CancelPreview, parseEditorMessage("""{"type":"cancelPreview"}"""))
        assertEquals(EditorToHost.DataChanged(data), parseEditorMessage("""{"type":"dataChanged","data":{"a":"b"}}"""))
        assertEquals(EditorToHost.LoadData, parseEditorMessage("""{"type":"loadData"}"""))
        assertEquals(EditorToHost.SaveData(data), parseEditorMessage("""{"type":"saveData","data":{"a":"b"}}"""))
        assertEquals(EditorToHost.SaveDraft("s", "b"), parseEditorMessage("""{"type":"saveDraft","subject":"s","body":"b"}"""))
        assertEquals(EditorToHost.DiscardDraft, parseEditorMessage("""{"type":"discardDraft"}"""))
        assertEquals(EditorToHost.Copy("body", "t"), parseEditorMessage("""{"type":"copy","what":"body","text":"t"}"""))
        assertEquals(EditorToHost.ShowDiff("s", "b"), parseEditorMessage("""{"type":"showDiff","subject":"s","body":"b"}"""))
        assertEquals(EditorToHost.OpenInNotify, parseEditorMessage("""{"type":"openInNotify"}"""))
    }

    @Test
    fun `ignores messages it doesn't know or that are malformed`() {
        for (text in listOf("", "nope", "[]", """{"type":"other"}""", """{"type":"preview","id":"1","data":{}}""", """{"type":"preview","id":1}""", """{"type":"saveDraft","body":"b"}""")) {
            assertNull(parseEditorMessage(text), text)
        }
        for (text in listOf("", "{", """{"type":"selectProduct"}""", """{"type":"openTemplate","template":1}""")) {
            assertNull(parsePickerMessage(text), text)
        }
    }
}
