package uk.gov.hmcts.notify.core

import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import uk.gov.hmcts.notify.tools.KeyStore
import uk.gov.hmcts.notify.tools.NotifyClient
import uk.gov.hmcts.notify.tools.mergeProducts
import java.nio.file.Path
import java.util.concurrent.Executor

class SidebarSelectionTest {
    @TempDir lateinit var root: Path

    @Test
    fun `records each selection as it arrives, so a load that runs late can't undo the last one`() {
        val queued = ArrayList<Runnable>()
        val pool = Executor { queued.add(it) }
        val notify = FakeNotify()
        val service =
            NotifyService(KeyStore { _, _ -> KEY }, { mergeProducts(null) }, { null }) { key -> NotifyClient(key, "https://notify.test", notify) }
        val view = FakePanel("picker") {}
        val store =
            object : SelectionStore {
                override var selected: String? = null
            }
        val environment =
            object : PickerEnvironment {
                override fun post(json: String) = view.post(json)

                override fun showError(message: String) = view.showError(message)

                override fun log(line: String) = view.log(line)
            }
        val sidebar = NotifySidebar(service, NotifyPanels(service, { root }, pool) { _, _, title, onMessage -> FakePanel(title, onMessage) }, store, environment, pool) { null }

        sidebar.receive("""{"type":"selectProduct","product":"sptribs"}""")
        sidebar.receive("""{"type":"selectProduct","product":"civil"}""")
        assertEquals("civil", store.selected)

        queued.reversed().forEach(Runnable::run)
        assertEquals(listOf(JsonPrimitive("civil")), view.posted("templates").map { it.getValue("product") })
    }
}
