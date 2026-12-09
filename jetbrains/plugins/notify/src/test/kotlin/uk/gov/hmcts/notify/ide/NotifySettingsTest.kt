package uk.gov.hmcts.notify.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.notify.tools.BUILT_IN_PRODUCTS
import uk.gov.hmcts.notify.tools.mergeProducts

class NotifySettingsTest {
    private val extra = """{"id":"extra","label":"Extra","vault":"extra-aat","secret":"key"}"""

    private fun settings(products: String) = NotifySettings().apply { loadState(NotifySettings.State().also { it.products = products }) }

    @Test
    fun `reads the products setting`() {
        assertTrue(mergeProducts(settings("[$extra]").productEntries()).any { it.id == "extra" })
    }

    @Test
    fun `adds nothing while the setting is blank or isn't JSON`() {
        for (text in listOf("", "   ", "not json", "{")) {
            assertNull(settings(text).productEntries(), text)
            assertEquals(BUILT_IN_PRODUCTS.size, mergeProducts(settings(text).productEntries()).size)
        }
    }

    @Test
    fun `adds nothing for JSON that isn't an array`() {
        assertFalse(mergeProducts(settings(extra).productEntries()).any { it.id == "extra" })
    }

    @Test
    fun `remembers the chosen product`() {
        val settings = NotifySettings()
        assertNull(settings.selected)
        settings.selected = "sptribs"
        assertEquals("sptribs", settings.state.selectedProduct)
    }
}
