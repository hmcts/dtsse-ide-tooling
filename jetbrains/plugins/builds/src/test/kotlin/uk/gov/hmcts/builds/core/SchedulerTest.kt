package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SchedulerTest {
    @Test
    fun pollsFasterWhileABuildIsPending() {
        assertEquals(30_000, nextPollDelay(true))
        assertEquals(300_000, nextPollDelay(false))
    }
}
