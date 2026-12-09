package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

private const val GIT_TREES = "/git/trees/"
private const val REPOS_ACME_LETTERS_COMMITS_HEAD = "/repos/acme/letters/commits/HEAD"
private const val REPOS_ACME_LETTERS_GIT_TREES_C1_RECURSIVE_1 = "/repos/acme/letters/git/trees/c1?recursive=1"
private const val FORMS_A_DOCX = "forms/A.docx"

class LibraryIndexStoreTest {
    @TempDir lateinit var dir: Path

    private val library = parseLibraries("""[{"repo":"acme/letters","path":"forms"}]""").libraries[0]
    private val direct = java.util.concurrent.Executor { it.run() }
    private fun store(now: () -> Long = { 0 }, executor: java.util.concurrent.Executor = direct) = IndexStore(dir, now, executor)

    /** A repo whose HEAD is `sha`, answering 304 when asked with the current ETag. */
    private class Repo {
        @Volatile var sha = "c1"

        @Volatile var files = listOf(blobEntry(FORMS_A_DOCX, "a"))
        val http =
            FakeHttp(
                mapOf(
                    REPOS_ACME_LETTERS_COMMITS_HEAD to { call ->
                        if (call.headers["if-none-match"] == "\"$sha\"") response(304) else response(200, sha, mapOf("etag" to "\"$sha\""))
                    },
                    REPOS_ACME_LETTERS_GIT_TREES_C1_RECURSIVE_1 to { tree("t1", false, *files.toTypedArray()) },
                    "/repos/acme/letters/git/trees/c2?recursive=1" to { tree("t2", false, *files.toTypedArray()) },
                ),
            )
        val client = GitHubClient(http, "tok")
    }

    @Test
    fun `fetches and persists the listing with its commit and ETag`() {
        val result = store({ 1000 }).revalidate(library, Repo().client).await()
        assertTrue(result.checked && result.changed)
        val saved = Json.parseToJsonElement(Files.readString(store().file(library.id))) as JsonObject
        assertEquals(JsonPrimitive(1), saved["version"])
        assertEquals(JsonPrimitive("c1"), saved["commit"])
        assertEquals(JsonPrimitive("\"c1\""), saved["etag"])
        assertEquals(JsonPrimitive(1000), saved["checkedAt"])
        assertEquals(listOf(Template(FORMS_A_DOCX, "a", 100)), LibraryIndex.fromJson(saved)!!.templates)
    }

    @Test
    fun `loads the saved listing in a new session without the network`() {
        store().revalidate(library, Repo().client).await()
        assertEquals(listOf(FORMS_A_DOCX), store().load(library)?.templates?.map { it.path })
    }

    @Test
    fun `doesn't check again inside the minimum interval unless forced`() {
        var now = 0L
        val store = store({ now })
        val repo = Repo()
        store.revalidate(library, repo.client).await()
        now = MIN_CHECK_INTERVAL_MS - 1
        val skipped = store.revalidate(library, repo.client).await()
        assertFalse(skipped.checked || skipped.changed)
        assertEquals(2, repo.http.calls.size)
        val forced = store.revalidate(library, repo.client, force = true).await()
        assertTrue(forced.checked)
        assertFalse(forced.changed)
        assertEquals(3, repo.http.calls.size)
    }

    @Test
    fun `keeps the listing on a 304 and refetches the tree only when the commit moves`() {
        var now = 0L
        val store = store({ now })
        val repo = Repo()
        store.revalidate(library, repo.client).await()
        assertEquals(1, repo.http.count(GIT_TREES))

        now += MIN_CHECK_INTERVAL_MS
        val unchanged = store.revalidate(library, repo.client).await()
        assertTrue(unchanged.checked)
        assertFalse(unchanged.changed)
        assertEquals(now, unchanged.index.checkedAt)
        assertEquals(1, repo.http.count(GIT_TREES))

        repo.sha = "c2"
        repo.files = listOf(blobEntry(FORMS_A_DOCX, "a2"), blobEntry("forms/B.docx", "b"))
        now += MIN_CHECK_INTERVAL_MS
        val moved = store.revalidate(library, repo.client).await()
        assertTrue(moved.checked && moved.changed)
        assertEquals("c2", moved.index.commit)
        assertEquals(listOf("a2", "b"), moved.index.templates.map { it.sha })
        assertEquals(2, repo.http.count(GIT_TREES))
    }

    @Test
    fun `doesn't refetch the tree when a new ETag names the same commit`() {
        val store = store()
        var etag = "\"one\""
        val http =
            FakeHttp(
                mapOf(
                    REPOS_ACME_LETTERS_COMMITS_HEAD to { response(200, "c1", mapOf("etag" to etag)) },
                    REPOS_ACME_LETTERS_GIT_TREES_C1_RECURSIVE_1 to { tree("t1", false) },
                ),
            )
        val client = GitHubClient(http, "tok")
        store.revalidate(library, client).await()
        etag = "\"two\""
        val result = store.revalidate(library, client, force = true).await()
        assertFalse(result.changed)
        assertEquals("\"two\"", result.index.etag)
        assertEquals(1, http.count(GIT_TREES))
    }

    @Test
    fun `shares one check between concurrent callers`() {
        val pool = Executors.newCachedThreadPool()
        try {
            val store = store(executor = pool)
            val repo = Repo()
            val held = Gate()
            repo.http.routes[REPOS_ACME_LETTERS_COMMITS_HEAD] = { assertTrue(held.await()); response(200, "c1", mapOf("etag" to "\"c1\"")) }
            val a = store.revalidate(library, repo.client)
            val b = store.revalidate(library, repo.client)
            assertSame(a, b)
            held.open()
            a.await()
            assertEquals(2, repo.http.calls.size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `runs a forced check of its own when a non-forced one is in flight`() {
        val pool = Executors.newCachedThreadPool()
        try {
            val held = Gate()
            var commits = 0
            val http =
                FakeHttp(
                    mapOf(
                        REPOS_ACME_LETTERS_COMMITS_HEAD to {
                            val n = synchronized(this) { ++commits }
                            if (n == 1) assertTrue(held.await())
                            response(200, "c$n", mapOf("etag" to "\"c$n\""))
                        },
                        REPOS_ACME_LETTERS_GIT_TREES_C1_RECURSIVE_1 to { tree("t1", false, blobEntry(FORMS_A_DOCX, "a")) },
                        "/repos/acme/letters/git/trees/c2?recursive=1" to { tree("t2", false, blobEntry(FORMS_A_DOCX, "a2")) },
                    ),
                )
            val client = GitHubClient(http, "tok")
            val store = store(executor = pool)
            val background = store.revalidate(library, client)
            val refresh = store.revalidate(library, client, force = true)
            assertNotSame(background, refresh)
            assertSame(refresh, store.revalidate(library, client))
            held.open()
            assertEquals("c1", background.await().index.commit)
            assertEquals("c2", refresh.await().index.commit)
            assertEquals(2, commits)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `doesn't hand a caller with a new token the in-flight result of the old one`() {
        val pool = Executors.newCachedThreadPool()
        try {
            val held = Gate()
            val http =
                FakeHttp(
                    mapOf(
                        REPOS_ACME_LETTERS_COMMITS_HEAD to { call ->
                            if (call.headers["authorization"] == "Bearer old") {
                                assertTrue(held.await())
                                unauthorized()
                            } else {
                                response(200, "c1", mapOf("etag" to "\"c1\""))
                            }
                        },
                        REPOS_ACME_LETTERS_GIT_TREES_C1_RECURSIVE_1 to { tree("t1", false, blobEntry(FORMS_A_DOCX, "a")) },
                    ),
                )
            val store = store(executor = pool)
            val before: CompletableFuture<Revalidation> = store.revalidate(library, GitHubClient(http, "old"))
            val after = store.revalidate(library, GitHubClient(http, "new"))
            held.open()
            assertEquals(GitHubErrorKind.UNAUTHORIZED, assertThrows<GitHubError> { before.await() }.kind)
            val result = after.await()
            assertTrue(result.checked && result.changed)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `ignores a saved listing for a different library`() {
        store().revalidate(library, Repo().client).await()
        val other = parseLibraries("""[{"repo":"acme/letters","path":"other"}]""").libraries[0]
        assertNull(store().load(other))
    }
}
