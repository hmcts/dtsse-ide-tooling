package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

private const val ON_MAIN = "on main"
private const val ON_RELEASE = "on release"
private const val RELEASE_2 = "release/2"
private const val VERSION_ONE = "version one"
private const val VERSION_TWO = "version two"

class LibraryBlobCacheTest {
    @TempDir lateinit var root: Path

    private fun bytes(text: String) = text.toByteArray()

    private fun tpl(text: String, path: String = "forms/sub/A.docx") = Template(path, gitBlobSha(bytes(text)), text.length.toLong())

    private val letters = BlobSource("acme", "letters", null)

    private fun at(ref: String) = BlobSource("acme", "letters", ref)

    @Test
    fun `computes git's blob id`() {
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", gitBlobSha(bytes("hello\n")))
    }

    @Test
    fun `downloads on a miss to a path fixed by repo, ref and path, then serves hits without downloading`() {
        val cache = BlobCache(root)
        val v1 = tpl(VERSION_ONE)
        var downloads = 0
        val download = { downloads++; bytes(VERSION_ONE) }

        val first = cache.ensure(letters, v1, download)
        assertEquals(root.resolve("libraries/acme/letters/default/forms/sub/A.docx"), first.file)
        assertTrue(first.downloaded)
        assertEquals(VERSION_ONE, Files.readString(first.file))

        val again = BlobCache(root).ensure(letters, v1, download)
        assertEquals(first.file, again.file)
        assertFalse(again.downloaded)
        assertEquals(1, downloads)
        assertEquals(first.file, cache.cached(letters, v1))
    }

    @Test
    fun `keeps a copy per ref, so two libraries on one repo at different refs keep their own versions`() {
        val cache = BlobCache(root)
        val main = cache.ensure(letters, tpl(ON_MAIN)) { bytes(ON_MAIN) }
        val release = cache.ensure(at("release"), tpl(ON_RELEASE)) { bytes(ON_RELEASE) }
        assertNotEquals(main.file, release.file)
        assertEquals(ON_MAIN, Files.readString(main.file))
        assertEquals(ON_RELEASE, Files.readString(release.file))
        assertEquals(main.file, cache.cached(letters, tpl(ON_MAIN)))
        assertEquals(release.file, cache.cached(at("release"), tpl(ON_RELEASE)))
    }

    @Test
    fun `gives each ref one folder of its own`() {
        val cache = BlobCache(Path.of("/store"))
        assertNotEquals(cache.file(at("a/b"), "c.docx"), cache.file(at("a"), "b/c.docx"))
        assertFalse('/' in refFolder(RELEASE_2))
        assertEquals(refFolder(RELEASE_2), refFolder(RELEASE_2))
        assertNotEquals(refFolder("Main"), refFolder("main"))
        assertNotEquals(refFolder("a/b"), refFolder("a_b"))
        assertNotEquals(refFolder("default"), refFolder(null))
        assertFalse(Regex("^\\.\\.?$").matches(refFolder("..")))
    }

    @Test
    fun `replaces a stale copy in place when the listed blob changes`() {
        val cache = BlobCache(root)
        val first = cache.ensure(at(RELEASE_2), tpl(VERSION_ONE)) { bytes(VERSION_ONE) }
        val v2 = tpl(VERSION_TWO)
        assertNull(cache.cached(at(RELEASE_2), v2))
        val second = cache.ensure(at(RELEASE_2), v2) { bytes(VERSION_TWO) }
        assertEquals(first.file, second.file)
        assertTrue(second.downloaded)
        assertEquals(VERSION_TWO, Files.readString(second.file))
        assertEquals(listOf("A.docx"), Files.list(second.file.parent).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `downloads again when the cached file has gone`() {
        val cache = BlobCache(root)
        val v1 = tpl(VERSION_ONE)
        val file = cache.ensure(letters, v1) { bytes(VERSION_ONE) }.file
        Files.delete(file)
        assertNull(cache.cached(letters, v1))
        assertEquals(file, cache.ensure(letters, v1) { bytes(VERSION_ONE) }.file)
    }

    @Test
    fun `rejects a download that doesn't match the listed blob and keeps the old copy`() {
        val cache = BlobCache(root)
        val file = cache.ensure(letters, tpl(VERSION_ONE)) { bytes(VERSION_ONE) }.file
        val error = assertThrows<IllegalStateException> { cache.ensure(letters, tpl(VERSION_TWO)) { bytes("truncated") } }
        assertTrue("doesn't match" in error.message!!)
        assertEquals(VERSION_ONE, Files.readString(file))
    }

    @Test
    fun `records several downloads in the manifest at once`() {
        val cache = BlobCache(root)
        val names = (0 until 10).map { "T$it.docx" }
        val pool = Executors.newFixedThreadPool(5)
        try {
            names.map { name -> pool.submit { cache.ensure(letters, tpl(name, name)) { bytes(name) } } }.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        val manifest = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(root.resolve("library-manifests/acme/letters/default.json"))) as JsonObject
        assertEquals(names.sorted(), manifest.keys.sorted())
    }

    @Test
    fun `parses the manifest once while it is unchanged, and again after another window replaces it`() {
        var reads = 0
        val cache = BlobCache(root) { reads++; readJson(it) }
        val v1 = tpl(VERSION_ONE)
        cache.ensure(letters, v1) { bytes(VERSION_ONE) }
        reads = 0

        repeat(3) { assertFalse(cache.ensure(letters, v1) { bytes("never") }.downloaded) }
        assertEquals(1, reads)

        val manifest = root.resolve("library-manifests/acme/letters/default.json")
        val other = manifest.resolveSibling("default.json.other")
        Files.writeString(other, JsonObject(mapOf(v1.path to JsonPrimitive("another-blob"))).toString())
        Files.move(other, manifest, StandardCopyOption.REPLACE_EXISTING)
        assertNull(cache.cached(letters, v1))
        assertEquals(2, reads)
    }

    @Test
    fun `refuses a path that leaves the repo folder`() {
        val error = assertThrows<IllegalArgumentException> { BlobCache(Path.of("/store")).file(letters, "../../x.docx") }
        assertTrue("Refusing" in error.message!!)
    }
}
