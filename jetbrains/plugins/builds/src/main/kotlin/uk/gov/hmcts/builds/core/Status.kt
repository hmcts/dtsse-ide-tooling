package uk.gov.hmcts.builds.core

enum class BuildStatus { SUCCESS, FAILURE, UNSTABLE, ABORTED, RUNNING, NOTBUILT }

fun statusFromColor(color: String?): BuildStatus {
    if (color.isNullOrEmpty()) return BuildStatus.NOTBUILT
    if (color.endsWith("_anime")) return BuildStatus.RUNNING
    return when (color) {
        "blue" -> BuildStatus.SUCCESS
        "red" -> BuildStatus.FAILURE
        "yellow" -> BuildStatus.UNSTABLE
        "aborted" -> BuildStatus.ABORTED
        else -> BuildStatus.NOTBUILT
    }
}

fun statusFromBuild(build: BuildSummary?): BuildStatus {
    if (build == null) return BuildStatus.NOTBUILT
    if (build.building == true) return BuildStatus.RUNNING
    return when (build.result) {
        "SUCCESS" -> BuildStatus.SUCCESS
        "FAILURE" -> BuildStatus.FAILURE
        "UNSTABLE" -> BuildStatus.UNSTABLE
        "ABORTED" -> BuildStatus.ABORTED
        else -> BuildStatus.NOTBUILT
    }
}

fun statusFromStage(stageStatus: String?): BuildStatus =
    when (stageStatus) {
        "SUCCESS" -> BuildStatus.SUCCESS
        "FAILED" -> BuildStatus.FAILURE
        "UNSTABLE" -> BuildStatus.UNSTABLE
        "ABORTED" -> BuildStatus.ABORTED
        "IN_PROGRESS", "PAUSED_PENDING_INPUT" -> BuildStatus.RUNNING
        else -> BuildStatus.NOTBUILT
    }

/** Semantic icon choice; the IDE layer maps each to a platform icon. */
enum class StatusIcon { PASSED, FAILED, WARNING, ABORTED, RUNNING, NOT_BUILT }

fun iconFor(status: BuildStatus): StatusIcon =
    when (status) {
        BuildStatus.SUCCESS -> StatusIcon.PASSED
        BuildStatus.FAILURE -> StatusIcon.FAILED
        BuildStatus.UNSTABLE -> StatusIcon.WARNING
        BuildStatus.ABORTED -> StatusIcon.ABORTED
        BuildStatus.RUNNING -> StatusIcon.RUNNING
        BuildStatus.NOTBUILT -> StatusIcon.NOT_BUILT
    }

fun statusWord(status: BuildStatus): String = if (status == BuildStatus.NOTBUILT) "not built" else status.name.lowercase()
