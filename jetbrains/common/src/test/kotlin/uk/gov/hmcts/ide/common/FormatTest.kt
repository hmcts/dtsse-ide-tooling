package uk.gov.hmcts.ide.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class FormatTest {
    @ParameterizedTest(name = "formats {0} ms as {1}")
    @CsvSource("-5,0s", "45000,45s", "840000,14m", "3600000,1h", "3900000,1h 5m")
    fun formatsDurations(ms: Long, text: String) = assertEquals(text, formatDuration(ms))

    @ParameterizedTest(name = "formats {0} ms ago as {1}")
    @CsvSource("0,just now", "-10000,just now", "300000,5m ago", "10800000,3h ago", "180000000,2d ago")
    fun formatsRelativeTimes(ago: Long, text: String) = assertEquals(text, relativeTime(1_000_000_000 - ago, 1_000_000_000))
}
