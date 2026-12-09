package uk.gov.hmcts.ide.common.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WebviewMessagesTest {
    @Test
    fun wrapsJsonInAMessageEvent() {
        assertEquals(
            "window.dispatchEvent(new MessageEvent('message', {data: {\"type\":\"init\",\"n\":1}}));",
            WebviewMessages.toPageScript("""{"type":"init","n":1}"""),
        )
    }

    @Test
    fun escapesLineSeparatorsThatJsSourceRejects() {
        val script = WebviewMessages.toPageScript("\"a b c\"")
        assertEquals("window.dispatchEvent(new MessageEvent('message', {data: \"a\\u2028b\\u2029c\"}));", script)
    }

    @Test
    fun acceptsAnyJsonValue() {
        assertEquals("window.dispatchEvent(new MessageEvent('message', {data: [1,2]}));", WebviewMessages.toPageScript("[1,2]"))
    }

    @Test
    fun rejectsTextThatIsNotJson() {
        assertThrows(IllegalArgumentException::class.java) { WebviewMessages.toPageScript("{not json") }
    }
}
