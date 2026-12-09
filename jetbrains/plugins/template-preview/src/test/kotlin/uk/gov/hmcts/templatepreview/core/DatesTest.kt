package uk.gov.hmcts.templatepreview.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DatesTest {
    @Test
    fun `recognises date-only formats`() {
        assertTrue(isDateOnlyFormat("yyyy-MM-dd"))
        assertTrue(isDateOnlyFormat("dd/MM/yyyy"))
        assertFalse(isDateOnlyFormat("yyyy-MM-dd HH:mm"))
        assertFalse(isDateOnlyFormat("d MMMM yyyy"))
    }

    @Test
    fun `parses and formats`() {
        assertEquals(DateParts(2026, 3, 9), parseDate("2026-03-09", "yyyy-MM-dd"))
        assertEquals(DateParts(2026, 3, 9), parseDate("9/3/2026", "d/M/yyyy"))
        assertEquals("09/03/2026", formatDate(DateParts(2026, 3, 9), "dd/MM/yyyy"))
    }

    @Test
    fun `rejects impossible dates and mismatches`() {
        assertNull(parseDate("2026-02-30", "yyyy-MM-dd"))
        assertNull(parseDate("09/03/2026", "yyyy-MM-dd"))
    }

    @Test
    fun `converts between the stored value and the date input`() {
        assertEquals("2026-03-09", storedToInput("09/03/2026", "dd/MM/yyyy"))
        assertEquals("09/03/2026", inputToStored("2026-03-09", "dd/MM/yyyy"))
        assertEquals("", inputToStored("", "dd/MM/yyyy"))
        assertEquals("", storedToInput("nonsense", "dd/MM/yyyy"))
    }

    @Test
    fun `checks the shape of a value against a date format`() {
        assertEquals(true, matchesDateFormat("01-02-2020", "dd-MM-yyyy"))
        assertEquals(true, matchesDateFormat("1-2-2020", "dd-MM-yyyy"))
        assertEquals(true, matchesDateFormat("2020-02-01", "yyyy-MM-dd"))
        assertEquals(true, matchesDateFormat("1 March 2020", "d MMMM yyyy"))
        assertEquals(true, matchesDateFormat("1 Mar 20", "d MMM yy"))
        assertEquals(true, matchesDateFormat("01/02/20", "dd/MM/yy"))
        assertEquals(false, matchesDateFormat("234", "dd-MM-yyyy"))
        assertEquals(false, matchesDateFormat("01/02/2020", "dd-MM-yyyy"))
        assertEquals(false, matchesDateFormat("first of May", "yyyy-MM-dd"))
        assertEquals(false, matchesDateFormat("2020-02-01", "dd MMMM yyyy"))
    }

    @Test
    fun `leaves formats with time tokens or quoted text unchecked`() {
        assertNull(matchesDateFormat("anything", "yyyy-MM-dd HH:mm"))
        assertNull(matchesDateFormat("anything", "dd 'of' MMMM yyyy"))
        assertNull(matchesDateFormat("anything", "yyyy"))
        assertNull(matchesDateFormat("anything", "yyyy-MM-dd'T'HH:mm:ss"))
    }
}
