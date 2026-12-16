package uk.gov.hmcts.builds.core

const val PENDING_POLL_MS = 30_000L
const val IDLE_POLL_MS = 300_000L

fun nextPollDelay(hasPending: Boolean): Long = if (hasPending) PENDING_POLL_MS else IDLE_POLL_MS
