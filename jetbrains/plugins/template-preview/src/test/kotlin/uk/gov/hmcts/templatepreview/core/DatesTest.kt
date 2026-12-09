package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val K_09_03_2026 = "09/03/2026"
private const val K_2026_03_09 = "2026-03-09"
private const val ANYTHING = "anything"
private const val DD_MM_YYYY = "dd-MM-yyyy"
private const val DD_MM_YYYY_TEXT = "dd/MM/yyyy"
private const val YYYY_MM_DD = "yyyy-MM-dd"

class DatesTest {
    @Test
    fun `recognises date-only formats`() {
        assertTrue(isDateOnlyFormat(YYYY_MM_DD))
        assertTrue(isDateOnlyFormat(DD_MM_YYYY_TEXT))
        assertFalse(isDateOnlyFormat("yyyy-MM-dd HH:mm"))
        assertFalse(isDateOnlyFormat("d MMMM yyyy"))
    }

    @Test
    fun `parses and formats`() {
        assertEquals(DateParts(2026, 3, 9), parseDate(K_2026_03_09, YYYY_MM_DD))
        assertEquals(DateParts(2026, 3, 9), parseDate("9/3/2026", "d/M/yyyy"))
        assertEquals(K_09_03_2026, formatDate(DateParts(2026, 3, 9), DD_MM_YYYY_TEXT))
    }

    @Test
    fun `rejects impossible dates and mismatches`() {
        assertNull(parseDate("2026-02-30", YYYY_MM_DD))
        assertNull(parseDate(K_09_03_2026, YYYY_MM_DD))
    }

    @Test
    fun `converts between the stored value and the date input`() {
        assertEquals(K_2026_03_09, storedToInput(K_09_03_2026, DD_MM_YYYY_TEXT))
        assertEquals(K_09_03_2026, inputToStored(K_2026_03_09, DD_MM_YYYY_TEXT))
        assertEquals("", inputToStored("", DD_MM_YYYY_TEXT))
        assertEquals("", storedToInput("nonsense", DD_MM_YYYY_TEXT))
    }

    @Test
    fun `checks the shape of a value against a date format`() {
        assertEquals(true, matchesDateFormat("01-02-2020", DD_MM_YYYY))
        assertEquals(true, matchesDateFormat("1-2-2020", DD_MM_YYYY))
        assertEquals(true, matchesDateFormat("2020-02-01", YYYY_MM_DD))
        assertEquals(true, matchesDateFormat("1 March 2020", "d MMMM yyyy"))
        assertEquals(true, matchesDateFormat("1 Mar 20", "d MMM yy"))
        assertEquals(true, matchesDateFormat("01/02/20", "dd/MM/yy"))
        assertEquals(false, matchesDateFormat("234", DD_MM_YYYY))
        assertEquals(false, matchesDateFormat("01/02/2020", DD_MM_YYYY))
        assertEquals(false, matchesDateFormat("first of May", YYYY_MM_DD))
        assertEquals(false, matchesDateFormat("2020-02-01", "dd MMMM yyyy"))
    }

    @Test
    fun `leaves formats with time tokens or quoted text unchecked`() {
        assertNull(matchesDateFormat(ANYTHING, "yyyy-MM-dd HH:mm"))
        assertNull(matchesDateFormat(ANYTHING, "dd 'of' MMMM yyyy"))
        assertNull(matchesDateFormat(ANYTHING, "yyyy"))
        assertNull(matchesDateFormat(ANYTHING, "yyyy-MM-dd'T'HH:mm:ss"))
    }
}
