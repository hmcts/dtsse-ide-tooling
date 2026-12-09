package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uk.gov.hmcts.ide.common.JsonTree
import java.text.Collator
import java.util.Locale

class ProductsTest {
    @Test
    fun `has unique ids, all in AAT vaults`() {
        val ids = BUILT_IN_PRODUCTS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (p in BUILT_IN_PRODUCTS) {
            assertTrue(p.vault.endsWith("-aat"), p.id)
            assertTrue(Regex("[A-Za-z0-9-]+").matches(p.secret), p.id)
        }
    }

    @Test
    fun `is read only`() {
        @Suppress("UNCHECKED_CAST")
        assertThrows(UnsupportedOperationException::class.java) { (BUILT_IN_PRODUCTS as MutableList<NotifyProduct>).add(BUILT_IN_PRODUCTS[0]) }
    }

    @Test
    fun `lets the entries replace a built-in entry and add new ones, sorted by label`() {
        val merged =
            mergeProducts(
                JsonTree.parse(
                    """[{"id":"sptribs","label":"SPTribs (test key)","vault":"sptribs-aat","secret":"notify-test-key"},
                       {"id":"amp","vault":"amp-aat","secret":"notify-key"}]""",
                ),
            )
        assertEquals(BUILT_IN_PRODUCTS.size + 1, merged.size)
        assertEquals(NotifyProduct("sptribs", "SPTribs (test key)", "sptribs-aat", "notify-test-key"), merged.single { it.id == "sptribs" })
        assertEquals(NotifyProduct("amp", "amp", "amp-aat", "notify-key"), merged.single { it.id == "amp" })
        val collator = Collator.getInstance(Locale.ENGLISH)
        assertEquals(merged.map { it.label }.sortedWith(collator::compare), merged.map { it.label })
    }

    @Test
    fun `keeps a note, and a label that is blank falls back to the id`() {
        val merged = mergeProducts(JsonTree.parse("""[{"id":"n","label":"  ","vault":"v","secret":"s","note":"careful"}]"""))
        assertEquals(NotifyProduct("n", "n", "v", "s", "careful"), merged.single { it.id == "n" })
    }

    @Test
    fun `drops entries it cannot use`() {
        val merged =
            mergeProducts(
                JsonTree.parse(
                    """[{"id":"x"}, "nonsense", {"id":"../up","vault":"v","secret":"s"}, {"id":"y","vault":"v; rm -rf","secret":"s"}]""",
                ),
            )
        assertEquals(BUILT_IN_PRODUCTS.size, merged.size)
        assertEquals(BUILT_IN_PRODUCTS.size, mergeProducts(JsonPrimitive("not an array")).size)
        assertEquals(BUILT_IN_PRODUCTS.size, mergeProducts(null).size)
        assertEquals(BUILT_IN_PRODUCTS.size, mergeProducts(JsonArray(emptyList())).size)
    }
}
