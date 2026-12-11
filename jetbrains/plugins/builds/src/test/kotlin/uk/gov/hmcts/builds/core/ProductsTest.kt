package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProductsTest {
    private val repos = listOf(
        repoEntry("apps/pcs/pcs-api", "pcs"),
        repoEntry("apps/pcs/pcs-frontend", "pcs"),
        repoEntry("apps/civil/civil-service", "civil"),
        repoEntry("apps/aaa/aaa-one", "aaa"),
        repoEntry("apps/zzz/zzz-one", "zzz"),
        repoEntry("libs/lib"),
    )

    @Test
    fun groupsReposByProductAndSortsByName() {
        assertEquals(listOf("aaa" to 1, "civil" to 1, "pcs" to 2, "zzz" to 1), listProducts(repos).map { it.name to it.repos.size })
    }

    private val views = listOf(ViewRef("PCS", "u1"), ViewRef("Civil-CUI", "u2"))

    @Test
    fun matchesViewsCaseInsensitively() = assertEquals("u1", matchView("pcs", views)?.url)

    @Test
    fun honoursOverrides() = assertEquals("u2", matchView("civil", views, mapOf("civil" to "civil-cui"))?.url)

    @Test
    fun returnsNullWhenNoViewMatches() = assertNull(matchView("nfdiv", views))

    @Test
    fun findsTheRepoThatContainsAPath() {
        assertEquals("pcs-api", repoForPath(repos, "apps/pcs/pcs-api/src/Main.java")?.name)
        assertEquals("pcs-api", repoForPath(repos, "apps\\pcs\\pcs-api")?.name)
        assertNull(repoForPath(repos, "apps/pcs/pcs-api-other/x"))
    }
}
