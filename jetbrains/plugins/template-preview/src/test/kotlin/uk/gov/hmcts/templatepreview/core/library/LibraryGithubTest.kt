package uk.gov.hmcts.templatepreview.core.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.concurrent.CancellationException

private const val REPOS_ACME_LETTERS_COMMITS_HEAD = "/repos/acme/letters/commits/HEAD"
private const val FORMS = "forms"
private const val FORMS_A_DOCX = "forms/A.docx"
private const val LETTERS = "letters"
private const val T_FORMS = "t-forms"

private const val COMMIT = "c0ffee0000000000000000000000000000000000"

class LibraryGithubTest {
    private fun failure(work: () -> Any?): GitHubError = assertThrows<GitHubError> { work() }

    private fun client(http: GitHubHttp) = GitHubClient(http, "tok")

    @Test
    fun `resolves the default branch to a commit sha with its ETag`() {
        val http = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(200, "$COMMIT\n", mapOf("etag" to "\"e1\"")) }))
        val result = client(http).commit("acme", LETTERS, null)
        assertEquals(CommitCheck.Modified(COMMIT, "\"e1\""), result)
        assertEquals("application/vnd.github.sha", http.calls[0].headers["accept"])
        assertEquals("Bearer tok", http.calls[0].headers["authorization"])
        assertNull(http.calls[0].headers["if-none-match"])
    }

    @Test
    fun `sends the stored ETag and reports a 304 as unmodified`() {
        val http = FakeHttp(mapOf("/repos/acme/letters/commits/release%2F2" to { response(304) }))
        assertEquals(CommitCheck.Unmodified, client(http).commit("acme", LETTERS, "release/2", "\"e1\""))
        assertEquals("\"e1\"", http.calls[0].headers["if-none-match"])
    }

    @Test
    fun `asks for the raw blob`() {
        val http = FakeHttp(mapOf("/repos/acme/letters/git/blobs/b1" to { bytesResponse(byteArrayOf(1, 2, 3)) }))
        assertEquals(listOf<Byte>(1, 2, 3), client(http).blob("acme", LETTERS, "b1").toList())
        assertEquals("application/vnd.github.raw", http.calls[0].headers["accept"])
    }

    @Test
    fun `maps 401 to signing in again`() {
        val http = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(401) }))
        val error = failure { client(http).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.UNAUTHORIZED, error.kind)
        assertTrue(Regex("sign in to GitHub again", RegexOption.IGNORE_CASE).containsMatchIn(error.message!!))
    }

    @Test
    fun `maps an SSO 403 to the authorisation URL`() {
        val url = "https://github.com/orgs/acme/sso?authorization_request=abc"
        val http = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(403, "", mapOf("x-github-sso" to "required; url=$url")) }))
        val error = failure { client(http).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.SSO, error.kind)
        assertEquals(url, error.ssoUrl)
        assertTrue(url in error.message!!)
    }

    @Test
    fun `drops an SSO URL that is not on github com`() {
        val http =
            FakeHttp(
                mapOf(
                    REPOS_ACME_LETTERS_COMMITS_HEAD to {
                        response(403, "", mapOf("x-github-sso" to "required; url=https://github.com.evil.example/orgs/acme/sso"))
                    },
                ),
            )
        val error = failure { client(http).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.SSO, error.kind)
        assertNull(error.ssoUrl)
        assertTrue(error.message!!.endsWith("single sign-on."))
    }

    @Test
    fun `maps 404 to a missing or invisible repo`() {
        val error = failure { client(FakeHttp()).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.NOT_FOUND, error.kind)
        assertTrue("acme/letters" in error.message!!)
    }

    @Test
    fun `reports when the rate limit resets`() {
        val reset = Instant.parse("2030-01-01T12:00:00Z").epochSecond
        val limited = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(403, "", mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "$reset")) }))
        val error = failure { client(limited).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.RATE_LIMITED, error.kind)
        assertEquals(Instant.ofEpochSecond(reset), error.resetAt)
        assertTrue("resets at" in error.message!!)

        val secondary = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(429, "", mapOf("retry-after" to "60")) }))
        assertEquals(GitHubErrorKind.RATE_LIMITED, failure { client(secondary).commit("acme", LETTERS, null) }.kind)
    }

    @Test
    fun `prefers retry-after to the primary reset when GitHub sends both`() {
        val reset = Instant.now().epochSecond + 3600
        val both = FakeHttp(mapOf(REPOS_ACME_LETTERS_COMMITS_HEAD to { response(403, "", mapOf("retry-after" to "60", "x-ratelimit-remaining" to "4000", "x-ratelimit-reset" to "$reset")) }))
        val before = Instant.now()
        val error = failure { client(both).commit("acme", LETTERS, null) }
        assertEquals(GitHubErrorKind.RATE_LIMITED, error.kind)
        assertFalse(error.resetAt!!.isBefore(before.plusSeconds(60)))
        assertTrue(error.resetAt!!.isBefore(before.plusSeconds(120)))
    }

    @Test
    fun `maps a failure to reach GitHub to a network error`() {
        val http = GitHubHttp { _, _, _ -> throw java.io.IOException("fetch failed") }
        assertEquals(GitHubErrorKind.NETWORK, failure { client(http).commit("acme", LETTERS, null) }.kind)
    }

    @Test
    fun `lists the docx templates under the folder from one recursive tree`() {
        val http =
            FakeHttp(
                mapOf(
                    "/repos/acme/letters/git/trees/$COMMIT?recursive=1" to {
                        tree(
                            "root", false,
                            treeEntry(FORMS, T_FORMS),
                            blobEntry(FORMS_A_DOCX, "a", 10),
                            blobEntry("forms/sub/B.DOCX", "b", 20),
                            blobEntry("forms/~\$A.docx"),
                            blobEntry("forms/readme.md"),
                            blobEntry("formsextra/C.docx"),
                            blobEntry("other/D.docx"),
                        )
                    },
                ),
            )
        assertEquals(
            listOf(Template(FORMS_A_DOCX, "a", 10), Template("forms/sub/B.DOCX", "b", 20)),
            client(http).templates("acme", LETTERS, COMMIT, FORMS),
        )
        assertEquals(1, http.calls.size)
    }

    @Test
    fun `walks the folder tree by tree when the recursive listing is truncated`() {
        val http =
            FakeHttp(
                mapOf(
                    "/repos/acme/letters/git/trees/$COMMIT?recursive=1" to { tree("root", true) },
                    "/repos/acme/letters/git/trees/$COMMIT" to { tree("root", false, treeEntry(FORMS, T_FORMS), treeEntry("other", "t-other"), blobEntry("Top.docx")) },
                    "/repos/acme/letters/git/trees/t-forms" to { tree(T_FORMS, false, blobEntry("A.docx", "a"), treeEntry("sub", "t-sub"), treeEntry("more", "t-more")) },
                    "/repos/acme/letters/git/trees/t-sub" to { tree("t-sub", false, blobEntry("B.docx", "b"), treeEntry("deep", "t-deep")) },
                    "/repos/acme/letters/git/trees/t-more" to { tree("t-more", false, blobEntry("C.docx", "c")) },
                    "/repos/acme/letters/git/trees/t-deep" to { tree("t-deep", false, blobEntry("D.docx", "d")) },
                ),
            )
        val templates = client(http).templates("acme", LETTERS, COMMIT, FORMS)
        assertEquals(listOf(FORMS_A_DOCX, "forms/more/C.docx", "forms/sub/B.docx", "forms/sub/deep/D.docx"), templates.map { it.path })
        assertFalse(http.calls.any { it.url == "https://api.github.com/repos/acme/letters/git/trees/t-other" })
    }

    @Test
    fun `stops walking a truncated tree at the first failure`() {
        val folders = (0 until 20).map { "f$it" }
        val held = Gate()
        val routes = LinkedHashMap<String, Route>()
        routes["/repos/acme/letters/git/trees/$COMMIT?recursive=1"] = { tree("root", true) }
        routes["/repos/acme/letters/git/trees/$COMMIT"] = { tree("root", false, *folders.map { treeEntry(it, "t-$it") }.toTypedArray()) }
        routes["/repos/acme/letters/git/trees/t-f0"] = { response(500, "", statusText = "Server Error") }
        for (f in folders.drop(1)) {
            routes["/repos/acme/letters/git/trees/t-$f"] = { call ->
                val cancelled = Gate()
                call.signal?.onCancel { cancelled.open() }
                assertTrue(held.await())
                if (call.signal?.isCancelled == true) throw CancellationException("cancelled")
                tree("t-$f", false)
            }
        }
        val http = FakeHttp(routes)
        val error = failure { client(http).templates("acme", LETTERS, COMMIT, "") }
        assertEquals(500, error.status)
        val walked = { http.calls.filter { Regex("trees/t-f\\d+$").containsMatchIn(it.url) } }
        val started = walked()
        held.open()
        Thread.sleep(50)
        assertEquals(started.size, walked().size)
        assertTrue(started.size <= 8)
        assertTrue(started.drop(1).all { it.signal?.isCancelled == true })
    }

    @Test
    fun `lists nothing when the folder is missing from a truncated tree`() {
        val http =
            FakeHttp(
                mapOf(
                    "/repos/acme/letters/git/trees/$COMMIT?recursive=1" to { tree("root", true) },
                    "/repos/acme/letters/git/trees/$COMMIT" to { tree("root", false, treeEntry("other", "t-other")) },
                ),
            )
        assertEquals(emptyList<Template>(), client(http).templates("acme", LETTERS, COMMIT, FORMS))
    }

    @Test
    fun `keeps docx files and skips Word lock files`() {
        assertTrue(isTemplate("a/B.docx", ""))
        assertFalse(isTemplate("a/~\$B.docx", ""))
        assertTrue(isTemplate("a/B.docx", "a"))
        assertFalse(isTemplate("ab/B.docx", "a"))
    }
}
