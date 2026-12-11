package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class StatusTest {
    @ParameterizedTest(name = "maps colour {0} to {1}")
    @CsvSource("blue,SUCCESS", "red,FAILURE", "yellow,UNSTABLE", "aborted,ABORTED", "notbuilt,NOTBUILT", "disabled,NOTBUILT", "blue_anime,RUNNING")
    fun mapsColours(color: String, status: BuildStatus) = assertEquals(status, statusFromColor(color))

    @Test
    fun mapsAMissingColourToNotBuilt() = assertEquals(BuildStatus.NOTBUILT, statusFromColor(null))

    private fun build(result: String? = null, building: Boolean? = null) = BuildSummary(1, result, building, url = "u")

    @Test
    fun mapsBuilds() {
        assertEquals(BuildStatus.NOTBUILT, statusFromBuild(null))
        assertEquals(BuildStatus.RUNNING, statusFromBuild(build(building = true)))
        assertEquals(BuildStatus.SUCCESS, statusFromBuild(build("SUCCESS")))
        assertEquals(BuildStatus.FAILURE, statusFromBuild(build("FAILURE")))
        assertEquals(BuildStatus.UNSTABLE, statusFromBuild(build("UNSTABLE")))
        assertEquals(BuildStatus.ABORTED, statusFromBuild(build("ABORTED")))
        assertEquals(BuildStatus.NOTBUILT, statusFromBuild(build(null)))
    }

    @ParameterizedTest(name = "maps stage {0} to {1}")
    @CsvSource(
        "SUCCESS,SUCCESS", "FAILED,FAILURE", "UNSTABLE,UNSTABLE", "ABORTED,ABORTED", "IN_PROGRESS,RUNNING",
        "PAUSED_PENDING_INPUT,RUNNING", "NOT_EXECUTED,NOTBUILT",
    )
    fun mapsStages(stage: String, status: BuildStatus) = assertEquals(status, statusFromStage(stage))

    @Test
    fun mapsAMissingStageStatusToNotBuilt() = assertEquals(BuildStatus.NOTBUILT, statusFromStage(null))

    @Test
    fun hasAnIconAndAWordForEveryStatus() {
        for (status in BuildStatus.entries) {
            assertNotNull(iconFor(status))
            assertEquals(true, statusWord(status).isNotEmpty())
        }
        assertEquals("not built", statusWord(BuildStatus.NOTBUILT))
    }
}
