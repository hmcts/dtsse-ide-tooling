package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class JobTreeTest {
    private fun job(name: String) = JobSummary(name, "u/$name")

    @Test
    fun splitsJobsAndOrdersPrsNewestFirst() {
        val result = classifyJobs(
            listOf(job("PR-9"), job("feature%2Fz"), job("master"), job("PR-100"), job("feature%2Fa")),
            listOf(job("master"), job("other")),
        )
        assertEquals("master", result.master?.name)
        assertEquals("master", result.nightly?.name)
        assertEquals(listOf(100, 9), result.prs.map { it.number })
        assertEquals(listOf("feature%2Fa", "feature%2Fz"), result.branches.map { it.name })
    }

    @Test
    fun acceptsMainAndCopesWithNothing() {
        assertEquals("main", classifyJobs(listOf(job("main")), emptyList()).master?.name)
        assertEquals(ClassifiedJobs(null, null, emptyList(), emptyList()), classifyJobs(emptyList(), emptyList()))
    }

    private fun viewJob(folder: String, repo: String, branch: String) = JenkinsViewJob(branch, "https://b/job/$folder/job/$repo/job/$branch/")

    @Test
    fun findsMainAndNightlyMastersForARepo() {
        val jobs = listOf(
            viewJob("HMCTS_j_to_z", "pcs-api", "feature%2Fx"),
            viewJob("HMCTS_j_to_z_Nightly", "pcs-api", "master"),
            viewJob("HMCTS_j_to_z", "pcs-api", "master"),
            viewJob("HMCTS_j_to_z", "pcs-api", "main"),
            viewJob("HMCTS_j_to_z_Nightly", "pcs-api", "main"),
            viewJob("HMCTS_j_to_z", "pcs-frontend", "master"),
            JenkinsViewJob("x", "https://b/job/odd/"),
        )
        val found = masterJobsFromView(jobs, "pcs-api")
        assertSame(jobs[2], found.main)
        assertSame(jobs[1], found.nightly)
        assertNull(masterJobsFromView(jobs, "nope").main)
        assertNull(masterJobsFromView(jobs, "nope").nightly)
    }
}
