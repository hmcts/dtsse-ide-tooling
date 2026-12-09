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
        val v1 = tpl("version one")
        var downloads = 0
        val download = { downloads++; bytes("version one") }

        val first = cache.ensure(letters, v1, download)
        assertEquals(root.resolve("libraries/acme/letters/default/forms/sub/A.docx"), first.file)
        assertTrue(first.downloaded)
        assertEquals("version one", Files.readString(first.file))

        val again = BlobCache(root).ensure(letters, v1, download)
        assertEquals(first.file, again.file)
        assertFalse(again.downloaded)
        assertEquals(1, downloads)
        assertEquals(first.file, cache.cached(letters, v1))
    }

    @Test
    fun `keeps a copy per ref, so two libraries on one repo at different refs keep their own versions`() {
        val cache = BlobCache(root)
        val main = cache.ensure(letters, tpl("on main")) { bytes("on main") }
        val release = cache.ensure(at("release"), tpl("on release")) { bytes("on release") }
        assertNotEquals(main.file, release.file)
        assertEquals("on main", Files.readString(main.file))
        assertEquals("on release", Files.readString(release.file))
        assertEquals(main.file, cache.cached(letters, tpl("on main")))
        assertEquals(release.file, cache.cached(at("release"), tpl("on release")))
    }

    @Test
    fun `gives each ref one folder of its own`() {
        val cache = BlobCache(Path.of("/store"))
        assertNotEquals(cache.file(at("a/b"), "c.docx"), cache.file(at("a"), "b/c.docx"))
        assertFalse('/' in refFolder("release/2"))
        assertEquals(refFolder("release/2"), refFolder("release/2"))
        assertNotEquals(refFolder("Main"), refFolder("main"))
        assertNotEquals(refFolder("a/b"), refFolder("a_b"))
        assertNotEquals(refFolder("default"), refFolder(null))
        assertFalse(Regex("^\\.\\.?$").matches(refFolder("..")))
    }

    @Test
    fun `replaces a stale copy in place when the listed blob changes`() {
        val cache = BlobCache(root)
        val first = cache.ensure(at("release/2"), tpl("version one")) { bytes("version one") }
        val v2 = tpl("version two")
        assertNull(cache.cached(at("release/2"), v2))
        val second = cache.ensure(at("release/2"), v2) { bytes("version two") }
        assertEquals(first.file, second.file)
        assertTrue(second.downloaded)
        assertEquals("version two", Files.readString(second.file))
        assertEquals(listOf("A.docx"), Files.list(second.file.parent).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `downloads again when the cached file has gone`() {
        val cache = BlobCache(root)
        val v1 = tpl("version one")
        val file = cache.ensure(letters, v1) { bytes("version one") }.file
        Files.delete(file)
        assertNull(cache.cached(letters, v1))
        assertEquals(file, cache.ensure(letters, v1) { bytes("version one") }.file)
    }

    @Test
    fun `rejects a download that doesn't match the listed blob and keeps the old copy`() {
        val cache = BlobCache(root)
        val file = cache.ensure(letters, tpl("version one")) { bytes("version one") }.file
        val error = assertThrows<IllegalStateException> { cache.ensure(letters, tpl("version two")) { bytes("truncated") } }
        assertTrue("doesn't match" in error.message!!)
        assertEquals("version one", Files.readString(file))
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
        val v1 = tpl("version one")
        cache.ensure(letters, v1) { bytes("version one") }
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
