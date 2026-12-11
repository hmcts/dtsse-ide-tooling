package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProductViewsTest {
    @Test
    fun parsesOneMappingPerLine() {
        assertEquals(mapOf("civil" to "Civil-CUI", "pcs" to "PCS"), parseProductViews("civil=Civil-CUI\n\n  pcs = PCS \nbad\n=x\ny=\n"))
    }

    @Test
    fun roundTrips() {
        val views = mapOf("civil" to "Civil-CUI", "pcs" to "PCS")
        assertEquals(views, parseProductViews(formatProductViews(views)))
        assertEquals("", formatProductViews(emptyMap()))
    }
}
