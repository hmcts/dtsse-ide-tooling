package uk.gov.hmcts.builds.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.gov.hmcts.ide.common.JsonTree
import uk.gov.hmcts.ide.common.formatDuration
import uk.gov.hmcts.ide.common.get
import uk.gov.hmcts.ide.common.items
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.ide.common.string

enum class PrBuildState { PENDING, SUCCESS, FAILURE, ERROR }

data class JenkinsPrStatus(val state: PrBuildState, val targetUrl: String? = null)

/** A tracked PR's head commit and its Jenkins state; a null state means the head has no Jenkins status yet. */
data class TrackedPr(val sha: String, val state: PrBuildState?)

data class AlertState(
    val prs: Map<String, TrackedPr> = emptyMap(),
    val inputs: List<String> = emptyList(),
) {
    fun toJson(): String =
        JsonObject(
            mapOf(
                "prs" to
                    JsonObject(
                        prs.mapValues { (_, tracked) ->
                            JsonObject(
                                mapOf(
                                    "sha" to JsonPrimitive(tracked.sha),
                                    "state" to JsonPrimitive(tracked.state?.name ?: "NONE"),
                                ),
                            )
                        },
                    ),
                "inputs" to JsonArray(inputs.map(::JsonPrimitive)),
            ),
        ).toString()

    companion object {
        /** An unreadable value reads as empty, which only costs a fresh baseline. */
        fun fromJson(text: String?): AlertState {
            val root = text?.let(JsonTree::parse).obj() ?: return EMPTY_ALERT_STATE
            val prs = LinkedHashMap<String, TrackedPr>()
            for ((key, value) in root["prs"].obj().orEmpty()) {
                val sha = value["sha"].string() ?: continue
                val name = value["state"].string() ?: continue
                val state = if (name == "NONE") null else runCatching { PrBuildState.valueOf(name) }.getOrNull() ?: continue
                prs[key] = TrackedPr(sha, state)
            }
            return AlertState(prs, root["inputs"].items().mapNotNull { it.string() })
        }
    }
}

data class FinishedEvent(val pr: OpenPr, val state: PrBuildState, val targetUrl: String? = null)

val EMPTY_ALERT_STATE = AlertState()

private fun PrState.toBuildState(): PrBuildState =
    when (this) {
        PrState.PENDING, PrState.EXPECTED -> PrBuildState.PENDING
        PrState.SUCCESS -> PrBuildState.SUCCESS
        PrState.FAILURE -> PrBuildState.FAILURE
        PrState.ERROR -> PrBuildState.ERROR
    }

/** The Jenkins status of a PR; `pr-head` is the build of the PR head itself, so it wins over `pr-merge`. */
fun jenkinsStatusOf(statuses: List<PrStatus>): JenkinsPrStatus? {
    val jenkins = statuses.filter { it.context.lowercase().contains("jenkins") }
    val chosen = jenkins.find { it.context.endsWith("pr-head") } ?: jenkins.firstOrNull() ?: return null
    return JenkinsPrStatus(chosen.state.toBuildState(), chosen.targetUrl?.takeIf { it.isNotEmpty() })
}

fun prKey(slug: String, number: Int): String = "$slug#$number"

fun prKey(pr: OpenPr): String = prKey(pr.slug, pr.number)

fun anyPending(prs: List<OpenPr>): Boolean = prs.any { jenkinsStatusOf(it.statuses)?.state == PrBuildState.PENDING }

/** True when a tracked PR has a head commit whose Jenkins status hasn't appeared yet. */
fun awaitingStatus(previous: AlertState, prs: List<OpenPr>): Boolean =
    prs.any { pr ->
        val seen = previous.prs[prKey(pr)]
        seen != null && jenkinsStatusOf(pr.statuses) == null && (seen.sha != pr.headSha || seen.state == null)
    }

/** Alerts need a loaded cft-workspace with repos, unless every open PR is in scope. */
fun canRunAlerts(scope: String, repoCount: Int): Boolean = scope == "all" || repoCount > 0

data class Evaluation(val next: AlertState, val events: List<FinishedEvent>)

/**
 * A build is reported when it goes from pending to finished, or when a new head commit appears on a
 * PR already being tracked (its pending state may have passed between polls). A PR seen for the first
 * time only sets a baseline, so a restart never replays old results.
 */
fun evaluate(previous: AlertState, prs: List<OpenPr>): Evaluation {
    val next = LinkedHashMap<String, TrackedPr>()
    val events = ArrayList<FinishedEvent>()
    for (pr in prs) {
        val status = jenkinsStatusOf(pr.statuses)
        val key = prKey(pr)
        val seen = previous.prs[key]
        if (status == null) {
            carriedOver(seen, pr)?.let { next[key] = it }
            continue
        }
        next[key] = TrackedPr(pr.headSha, status.state)
        if (hasFinished(seen, pr, status.state)) events.add(FinishedEvent(pr, status.state, status.targetUrl))
    }
    return Evaluation(AlertState(next, previous.inputs), events)
}

private fun carriedOver(seen: TrackedPr?, pr: OpenPr): TrackedPr? =
    when {
        seen == null -> null
        seen.sha == pr.headSha -> seen
        else -> TrackedPr(pr.headSha, null)
    }

private fun hasFinished(seen: TrackedPr?, pr: OpenPr, state: PrBuildState): Boolean =
    seen != null && state != PrBuildState.PENDING && (seen.sha != pr.headSha || seen.state == PrBuildState.PENDING || seen.state == null)

data class MarkedInput(val state: AlertState, val isNew: Boolean)

/** Marks a paused build as notified; isNew is false when it already was. */
fun markInput(state: AlertState, buildUrl: String): MarkedInput {
    if (buildUrl in state.inputs) return MarkedInput(state, false)
    return MarkedInput(state.copy(inputs = (state.inputs + buildUrl).takeLast(100)), true)
}

data class AlertDetail(val failedStage: String? = null, val durationMs: Long? = null)

fun formatAlert(event: FinishedEvent, detail: AlertDetail = AlertDetail()): String {
    val verb =
        when (event.state) {
            PrBuildState.SUCCESS -> "passed"
            PrBuildState.FAILURE -> "failed"
            else -> "errored"
        }
    val head = "${event.pr.repo} PR #${event.pr.number} $verb"
    val parts = listOfNotNull(detail.failedStage?.takeIf { it.isNotEmpty() }, detail.durationMs?.let(::formatDuration))
    return if (parts.isNotEmpty()) "$head (${parts.joinToString(", ")})" else head
}

fun formatInputAlert(repo: String, number: Int, stage: String): String = "$repo PR #$number is waiting for input ($stage)"
