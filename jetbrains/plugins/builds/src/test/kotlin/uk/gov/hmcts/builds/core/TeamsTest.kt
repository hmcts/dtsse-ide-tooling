package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TeamsTest {
    private fun repo(product: String, name: String) = RepoEntry("apps/$product/$name", name, "hmcts/$name", product)

    private val repos = listOf(repo("pcs", "pcs-api"), repo("pcs", "pcs-frontend"), repo("civil", "civil-service"), repo("zeta", "z"), repo("alpha", "a"))
    private val views = listOf(
        JenkinsViewWithJobs("PCS", "v-pcs", listOf(JenkinsViewJob("j", "u", "red"))),
        JenkinsViewWithJobs("Civil-CUI", "v-civil", listOf(JenkinsViewJob("j", "u", "blue"))),
        JenkinsViewWithJobs("Alpha", "v-alpha", emptyList()),
    )

    @Test
    fun labelsWithTheViewNameAndSortsByLabel() {
        val teams = buildTeams(repos, views, mapOf("civil" to "civil-cui"))
        assertEquals(
            listOf(
                listOf("Alpha", "alpha", 1, "v-alpha"),
                listOf("Civil-CUI", "civil", 1, "v-civil"),
                listOf("PCS", "pcs", 2, "v-pcs"),
                listOf("zeta", "zeta", 1, null),
            ),
            teams.map { listOf(it.label, it.product, it.repos.size, it.view?.url) },
        )
    }

    @Test
    fun sortsByDisplayNameRatherThanProductNameIgnoringCase() {
        val teams = buildTeams(listOf(repo("b", "x"), repo("a", "y")), listOf(JenkinsViewWithJobs("Zed", "z", emptyList())), mapOf("a" to "zed"))
        assertEquals(listOf("b", "Zed"), teams.map { it.label })
    }

    @Test
    fun defaultsOverrides() = assertEquals("Alpha", buildTeams(repos, views)[0].label)
}
