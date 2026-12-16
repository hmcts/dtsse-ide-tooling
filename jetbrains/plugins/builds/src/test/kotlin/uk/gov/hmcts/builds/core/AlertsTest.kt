package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AlertsTest {
    private fun status(
        state: PrState,
        context: String = "continuous-integration/jenkins/pr-head",
        targetUrl: String? = "https://b/job/x/1/",
    ) = PrStatus(context, state, targetUrl)

    private fun pr(statuses: List<PrStatus>, sha: String = "sha1", number: Int = 123) =
        OpenPr("hmcts/pcs-api", "pcs-api", number, "t", "u", sha, "r", statuses)

    private fun tracked(sha: String, state: PrBuildState?, number: Int = 123, inputs: List<String> = emptyList()) =
        AlertState(mapOf("hmcts/pcs-api#$number" to TrackedPr(sha, state)), inputs)

    @Test
    fun jenkinsStatusIgnoresNonJenkinsStatuses() {
        assertNull(jenkinsStatusOf(listOf(status(PrState.SUCCESS, "sonar"))))
        assertNull(jenkinsStatusOf(emptyList()))
    }

    @Test
    fun jenkinsStatusMapsEveryGitHubState() {
        assertEquals(PrBuildState.PENDING, jenkinsStatusOf(listOf(status(PrState.PENDING)))?.state)
        assertEquals(PrBuildState.PENDING, jenkinsStatusOf(listOf(status(PrState.EXPECTED)))?.state)
        assertEquals(PrBuildState.SUCCESS, jenkinsStatusOf(listOf(status(PrState.SUCCESS)))?.state)
        assertEquals(PrBuildState.FAILURE, jenkinsStatusOf(listOf(status(PrState.FAILURE)))?.state)
        assertEquals(PrBuildState.ERROR, jenkinsStatusOf(listOf(status(PrState.ERROR)))?.state)
    }

    @Test
    fun jenkinsStatusPrefersPrHeadAndKeepsTheTargetUrlWhenPresent() {
        val result =
            jenkinsStatusOf(
                listOf(
                    status(PrState.FAILURE, "continuous-integration/jenkins/pr-merge", "m"),
                    status(PrState.SUCCESS, "Jenkins pr-head", "h"),
                ),
            )
        assertEquals(JenkinsPrStatus(PrBuildState.SUCCESS, "h"), result)
        assertEquals(JenkinsPrStatus(PrBuildState.SUCCESS), jenkinsStatusOf(listOf(status(PrState.SUCCESS, "jenkins", null))))
    }

    @Test
    fun detectsPendingJenkinsBuilds() {
        assertTrue(anyPending(listOf(pr(listOf(status(PrState.SUCCESS))), pr(listOf(status(PrState.PENDING))))))
        assertFalse(anyPending(listOf(pr(listOf(status(PrState.SUCCESS))), pr(emptyList()))))
    }

    @Test
    fun keysBySlugAndNumber() = assertEquals("hmcts/pcs-api#123", prKey(pr(emptyList())))

    @Test
    fun awaitingStatusDetectsATrackedPrWithANewHeadAndNoStatus() {
        val tracked = tracked("old", PrBuildState.SUCCESS)
        assertTrue(awaitingStatus(tracked, listOf(pr(emptyList(), "new"))))
        assertFalse(awaitingStatus(tracked, listOf(pr(emptyList(), "old"))))
        assertFalse(awaitingStatus(tracked, listOf(pr(listOf(status(PrState.PENDING)), "new"))))
        assertFalse(awaitingStatus(EMPTY_ALERT_STATE, listOf(pr(emptyList(), "new"))))
        assertTrue(awaitingStatus(tracked("new", null), listOf(pr(emptyList(), "new"))))
    }

    @Test
    fun alertsNeedReposUnlessTheScopeIsAll() {
        assertFalse(canRunAlerts("workspace", 0))
        assertTrue(canRunAlerts("workspace", 3))
        assertTrue(canRunAlerts("all", 0))
    }

    @Test
    fun setsABaselineWithoutAlertingForPrsSeenFirstTime() {
        val (next, events) = evaluate(EMPTY_ALERT_STATE, listOf(pr(listOf(status(PrState.FAILURE))), pr(listOf(status(PrState.PENDING)), "s", 2), pr(emptyList())))
        assertEquals(emptyList<FinishedEvent>(), events)
        assertEquals(TrackedPr("sha1", PrBuildState.FAILURE), next.prs["hmcts/pcs-api#123"])
        assertEquals(TrackedPr("s", PrBuildState.PENDING), next.prs["hmcts/pcs-api#2"])
        assertEquals(2, next.prs.size)
    }

    @Test
    fun keepsATrackedPrWhoseNewHeadHasNoStatusYetAndAlertsWhenItFinishes() {
        val first = evaluate(tracked("old", PrBuildState.SUCCESS), listOf(pr(emptyList(), "new")))
        assertEquals(emptyList<FinishedEvent>(), first.events)
        assertEquals(TrackedPr("new", null), first.next.prs["hmcts/pcs-api#123"])
        val same = evaluate(first.next, listOf(pr(emptyList(), "new")))
        assertEquals(TrackedPr("new", null), same.next.prs["hmcts/pcs-api#123"])
        assertEquals(1, evaluate(first.next, listOf(pr(listOf(status(PrState.FAILURE)), "new"))).events.size)
    }

    @Test
    fun keepsTheEntryWhenTheStatusDisappearsOnTheSameHead() {
        val next = evaluate(tracked("sha1", PrBuildState.SUCCESS), listOf(pr(emptyList()))).next
        assertEquals(TrackedPr("sha1", PrBuildState.SUCCESS), next.prs["hmcts/pcs-api#123"])
    }

    @Test
    fun alertsOnPendingToFinishedWithTheTargetUrl() {
        val (next, events) = evaluate(tracked("sha1", PrBuildState.PENDING, inputs = listOf("i")), listOf(pr(listOf(status(PrState.FAILURE)))))
        assertEquals(1, events.size)
        assertEquals(PrBuildState.FAILURE, events[0].state)
        assertEquals("https://b/job/x/1/", events[0].targetUrl)
        assertEquals(listOf("i"), next.inputs)
        assertEquals(emptyList<FinishedEvent>(), evaluate(next, listOf(pr(listOf(status(PrState.FAILURE))))).events)
    }

    @Test
    fun alertsWithoutATargetUrlWhenThereIsNone() {
        val (_, events) = evaluate(tracked("sha1", PrBuildState.PENDING), listOf(pr(listOf(status(PrState.SUCCESS, targetUrl = null)))))
        assertEquals(1, events.size)
        assertNull(events[0].targetUrl)
    }

    @Test
    fun alertsWhenANewHeadCommitFinishedBetweenPolls() {
        assertEquals(1, evaluate(tracked("old", PrBuildState.SUCCESS), listOf(pr(listOf(status(PrState.SUCCESS)), "new"))).events.size)
    }

    @Test
    fun doesNotAlertWhileStillPending() {
        assertEquals(emptyList<FinishedEvent>(), evaluate(tracked("sha1", PrBuildState.PENDING), listOf(pr(listOf(status(PrState.PENDING))))).events)
    }

    @Test
    fun forgetsPrsThatAreNoLongerOpen() {
        assertEquals(emptyMap<String, TrackedPr>(), evaluate(tracked("s", PrBuildState.PENDING, number = 9), emptyList()).next.prs)
    }

    @Test
    fun marksAnInputBuildOnceAndCapsTheList() {
        val first = markInput(EMPTY_ALERT_STATE, "b1")
        assertEquals(MarkedInput(AlertState(emptyMap(), listOf("b1")), true), first)
        assertEquals(MarkedInput(first.state, false), markInput(first.state, "b1"))
        var state = EMPTY_ALERT_STATE
        for (i in 0 until 120) state = markInput(state, "b$i").state
        assertEquals(100, state.inputs.size)
        assertEquals("b119", state.inputs.last())
    }

    private fun event(state: PrBuildState) = FinishedEvent(pr(emptyList()), state)

    @Test
    fun formatsAlertsWithStageAndDuration() {
        assertEquals(
            "pcs-api PR #123 failed (Functional tests, 14m)",
            formatAlert(event(PrBuildState.FAILURE), AlertDetail("Functional tests", 14 * 60_000L)),
        )
    }

    @Test
    fun formatsEachVerbAndOmitsMissingDetail() {
        assertEquals("pcs-api PR #123 passed", formatAlert(event(PrBuildState.SUCCESS)))
        assertEquals("pcs-api PR #123 errored (20s)", formatAlert(event(PrBuildState.ERROR), AlertDetail(durationMs = 20_000)))
        assertEquals("pcs-api PR #123 passed (1h)", formatAlert(event(PrBuildState.SUCCESS), AlertDetail(durationMs = 3_600_000)))
        assertEquals("pcs-api PR #123 passed (1h 15m)", formatAlert(event(PrBuildState.SUCCESS), AlertDetail(durationMs = 4_500_000)))
        assertEquals("pcs-api PR #123 failed (Build)", formatAlert(event(PrBuildState.FAILURE), AlertDetail(failedStage = "Build")))
    }

    @Test
    fun formatsInputAlerts() = assertEquals("pcs-api PR #4 is waiting for input (Deploy?)", formatInputAlert("pcs-api", 4, "Deploy?"))

    @Test
    fun roundTripsTheStateThroughJson() {
        val state = AlertState(mapOf("a#1" to TrackedPr("s", PrBuildState.ERROR), "a#2" to TrackedPr("t", null)), listOf("b1"))
        assertEquals(state, AlertState.fromJson(state.toJson()))
    }

    @Test
    fun readsUnusableStoredStateAsEmpty() {
        assertEquals(EMPTY_ALERT_STATE, AlertState.fromJson(null))
        assertEquals(EMPTY_ALERT_STATE, AlertState.fromJson("not json"))
        assertEquals(EMPTY_ALERT_STATE, AlertState.fromJson("[]"))
        val partial = AlertState.fromJson("""{"prs":{"a#1":{"sha":"s","state":"BOGUS"},"a#2":{"state":"PENDING"},"a#3":{"sha":"s","state":"PENDING"}}}""")
        assertEquals(mapOf("a#3" to TrackedPr("s", PrBuildState.PENDING)), partial.prs)
    }
}
