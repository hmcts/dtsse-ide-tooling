package uk.gov.hmcts.builds.core

private val MAIN_BRANCHES = listOf("master", "main")

data class PrJob(val job: JobSummary, val number: Int)

data class ClassifiedJobs(
    val master: JobSummary?,
    val nightly: JobSummary?,
    val branches: List<JobSummary>,
    val prs: List<PrJob>,
)

/** Splits a repo's jobs into master, nightly master, other branches and PRs (newest first). */
fun classifyJobs(main: List<JobSummary>, nightly: List<JobSummary>): ClassifiedJobs {
    val master = main.find { it.name in MAIN_BRANCHES }
    val nightlyMaster = nightly.find { it.name in MAIN_BRANCHES }
    val prs = ArrayList<PrJob>()
    val branches = ArrayList<JobSummary>()
    for (job in main) {
        val number = prNumberOf(job.name)
        if (number != null) prs.add(PrJob(job, number)) else if (job !== master) branches.add(job)
    }
    prs.sortByDescending { it.number }
    branches.sortWith { a, b -> decodeJobName(a.name).compareTo(decodeJobName(b.name)) }
    return ClassifiedJobs(master, nightlyMaster, branches, prs)
}

data class MasterJobs(val main: JenkinsViewJob? = null, val nightly: JenkinsViewJob? = null)

private val VIEW_JOB_URL = Regex("""/job/([^/]+)/job/([^/]+)/job/([^/]+)/?$""")

/** Picks a repo's master and nightly-master jobs out of a Build Monitor view's jobs. */
fun masterJobsFromView(jobs: List<JenkinsViewJob>, repoName: String): MasterJobs {
    var main: JenkinsViewJob? = null
    var nightly: JenkinsViewJob? = null
    for (job in jobs) {
        val match = VIEW_JOB_URL.find(job.url) ?: continue
        if (decodeJobName(match.groupValues[2]) != repoName) continue
        if (match.groupValues[3] !in MAIN_BRANCHES) continue
        if (match.groupValues[1].endsWith("_Nightly")) {
            if (nightly == null) nightly = job
        } else if (main == null) {
            main = job
        }
    }
    return MasterJobs(main, nightly)
}
