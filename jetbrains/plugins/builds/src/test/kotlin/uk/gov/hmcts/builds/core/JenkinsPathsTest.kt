package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class JenkinsPathsTest {
    @ParameterizedTest(name = "puts {0} in {1}")
    @CsvSource(
        "civil-service,HMCTS_a_to_c", "ccd-data-store-api,HMCTS_a_to_c", "dtsse-x,HMCTS_d_to_i", "Ia-case-api,HMCTS_d_to_i",
        "pcs-api,HMCTS_j_to_z", "zzz,HMCTS_j_to_z", "1repo,HMCTS_a_to_c",
    )
    fun foldersByInitial(repo: String, folder: String) = assertEquals(folder, folderFor(repo))

    @Test
    fun addsTheNightlySuffix() = assertEquals("HMCTS_j_to_z_Nightly", folderFor("pcs-api", true))

    @Test
    fun buildsJobUrls() {
        assertEquals("https://build.hmcts.net/job/HMCTS_j_to_z/job/pcs-api/", repoJobUrl("https://build.hmcts.net/", "pcs-api"))
        assertEquals("https://b/job/HMCTS_j_to_z_Nightly/job/pcs-api/", repoJobUrl("https://b", "pcs-api", true))
        assertEquals("https://b/job/F/job/r/job/feature%2Fx/", childJobUrl("https://b/job/F/job/r/", "feature%2Fx"))
        assertEquals("https://b/job/F/job/r/job/master/", childJobUrl("https://b/job/F/job/r", "master"))
    }

    @Test
    fun encodesRepoNamesLikeEncodeUriComponent() {
        assertEquals("https://b/job/HMCTS_j_to_z/job/z%20b%2Fc/", repoJobUrl("https://b", "z b/c"))
        assertEquals("https://b/job/HMCTS_a_to_c/job/a~(1)!/", repoJobUrl("https://b", "a~(1)!"))
    }

    @Test
    fun decodesJobNames() {
        assertEquals("feature/x", decodeJobName("feature%2Fx"))
        assertEquals("100%", decodeJobName("100%"))
        assertEquals("a+b", decodeJobName("a+b"))
    }

    @Test
    fun readsPrNumbers() {
        assertEquals(123, prNumberOf("PR-123"))
        assertNull(prNumberOf("master"))
    }

    @Test
    fun parsesBuildUrlsIncludingDisplayRedirectSuffixes() {
        assertEquals(
            ParsedBuildUrl(
                jobUrl = "https://build.hmcts.net/job/HMCTS_j_to_z/job/pcs-api/job/PR-123/",
                number = 7,
                buildUrl = "https://build.hmcts.net/job/HMCTS_j_to_z/job/pcs-api/job/PR-123/7/",
                repo = "pcs-api",
                jobName = "PR-123",
            ),
            parseBuildUrl("https://build.hmcts.net/job/HMCTS_j_to_z/job/pcs-api/job/PR-123/7/display/redirect"),
        )
        assertEquals(
            ParsedBuildUrl("https://b/job/feature%2Fx/", 3, "https://b/job/feature%2Fx/3/"),
            parseBuildUrl("https://b/job/feature%2Fx/3/"),
        )
        assertNull(parseBuildUrl("https://b/blue/organizations/x"))
        assertNull(parseBuildUrl("not a url"))
    }
}
