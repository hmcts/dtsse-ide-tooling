package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class WorkspaceYamlTest {
    @Test
    fun readsAppsLibsAndPlatopsEntries() {
        val repos = parseWorkspaceYaml(
            """
            # ---- apps ----
            repos:
              apps/pcs/pcs-api: { url: hmcts/pcs-api }
              apps/ccd/ccd-data-store-api:
                url: hmcts/ccd-data-store-api
                ref: main
              libs/rse-cft-lib: { url: https://github.com/hmcts/rse-cft-lib.git }
              platops/flux: { url: "git@github.com:hmcts/cnp-flux-config.git" }
              apps/x/short: hmcts/short
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                RepoEntry("apps/pcs/pcs-api", "pcs-api", "hmcts/pcs-api", "pcs"),
                RepoEntry("apps/ccd/ccd-data-store-api", "ccd-data-store-api", "hmcts/ccd-data-store-api", "ccd", "main"),
                RepoEntry("libs/rse-cft-lib", "rse-cft-lib", "hmcts/rse-cft-lib"),
                RepoEntry("platops/flux", "cnp-flux-config", "hmcts/cnp-flux-config"),
                RepoEntry("apps/x/short", "short", "hmcts/short", "x"),
            ),
            repos,
        )
    }

    @Test
    fun skipsEntriesWithoutAUsableUrl() {
        val repos = parseWorkspaceYaml(
            """
            repos:
              apps/a/one: {}
              apps/a/two: null
              apps/a/three: { url: 5 }
              apps/a/four: { url: not a repo }
              apps/a/five: { url: hmcts/five, ref: 3 }
              apps/a: { url: hmcts/short-path }
            """.trimIndent(),
        )
        assertEquals(listOf("apps/a/five", "apps/a"), repos.map { it.path })
        assertNull(repos[0].ref)
        assertNull(repos[1].product)
    }

    @ParameterizedTest(name = "returns nothing for {0}")
    @ValueSource(strings = ["", "repos: [a]", "repos: 3", "other: 1", ":\n  - [", "null"])
    fun returnsNothingForUnusableDocuments(text: String) = assertEquals(emptyList<RepoEntry>(), parseWorkspaceYaml(text))
}
