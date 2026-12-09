package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest

/** Where a template comes from: the repo and the ref the library lists. */
data class BlobSource(val owner: String, val repo: String, val ref: String?)

fun LibraryConfig.source(): BlobSource = BlobSource(owner, repo, ref)

private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

/** Git's object id for a blob, which the tree listing gives as `sha`. */
fun gitBlobSha(bytes: ByteArray): String =
    hex(MessageDigest.getInstance("SHA-1").apply { update("blob ${bytes.size}\u0000".toByteArray()) }.digest(bytes)) // NOSONAR: git's blob id is SHA-1; this checks the download against the listing, not authenticity

private val UNSAFE = Regex("[^A-Za-z0-9._-]+")

/**
 * One folder name per ref. The readable part keeps only filesystem-safe characters, and the hash of the whole
 * ref keeps refs apart that differ only in case or in the characters replaced, so a ref containing `/` stays
 * one folder. No ref maps to `default`, which is the default branch's.
 */
fun refFolder(ref: String?): String {
    if (ref == null) return "default"
    val readable = UNSAFE.replace(ref, "_").take(48)
    return "$readable-${hex(MessageDigest.getInstance("SHA-256").digest(ref.toByteArray())).take(10)}"
}

class EnsuredFile(val file: Path, val downloaded: Boolean)

/**
 * Downloaded templates, each at a path fixed by its repo, ref and path in the repo, so a newer version from the
 * same ref replaces the file in place. A manifest per repo and ref records the blob each file holds.
 */
class BlobCache(
    private val root: Path,
    private val readManifest: (Path) -> JsonElement? = ::readJson,
) {
    private class Parsed(val key: Any?, val mtime: Long, val manifest: Map<String, String>)

    private val manifests = HashMap<Path, Parsed>()
    private val locks = HashMap<Path, Any>()

    private fun folder(kind: String, source: BlobSource): Path =
        root.resolve(kind).resolve(source.owner.lowercase()).resolve(source.repo.lowercase()).resolve(refFolder(source.ref))

    fun file(source: BlobSource, repoPath: String): Path {
        val base = folder("libraries", source)
        val file = base.resolve(Path.of("", *repoPath.split('/').toTypedArray())).normalize()
        if (file == base || !file.startsWith(base)) throw IllegalArgumentException("Refusing to cache $repoPath outside $base")
        return file
    }

    private fun manifestFile(source: BlobSource): Path {
        val folder = folder("library-manifests", source)
        return folder.resolveSibling("${folder.fileName}.json")
    }

    /** Other windows write the manifest too, so it is read again whenever the file has been replaced. */
    @Synchronized
    private fun manifest(file: Path): Map<String, String> {
        val attributes =
            try {
                Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java)
            } catch (_: NoSuchFileException) {
                manifests.remove(file)
                return emptyMap()
            }
        val key = attributes.fileKey()
        val mtime = attributes.lastModifiedTime().toMillis()
        manifests[file]?.takeIf { it.key == key && it.mtime == mtime }?.let { return it.manifest }
        val stored = (readManifest(file) as? JsonObject)?.mapNotNull { (name, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { name to it.content } }?.toMap() ?: emptyMap()
        manifests[file] = Parsed(key, mtime, stored)
        return stored
    }

    /** The cached file when it holds [template]'s blob. */
    fun cached(source: BlobSource, template: Template): Path? {
        val file = file(source, template.path)
        if (manifest(manifestFile(source))[template.path] != template.sha) return null
        return file.takeIf { Files.exists(it) }
    }

    /** The cached file for [template], downloading it first when the cache is missing or older. */
    fun ensure(source: BlobSource, template: Template, download: () -> ByteArray): EnsuredFile {
        cached(source, template)?.let { return EnsuredFile(it, false) }

        val bytes = download()
        val actual = gitBlobSha(bytes)
        if (actual != template.sha) throw IllegalStateException("Downloaded ${template.path} doesn't match its listing (blob $actual, expected ${template.sha}).")
        val file = file(source, template.path)
        writeAtomic(file, bytes)
        record(source, template)
        return EnsuredFile(file, true)
    }

    /** Serialised per manifest, and merged with the manifest on disk, which other windows also write. */
    private fun record(source: BlobSource, template: Template) {
        val key = manifestFile(source)
        val lock = synchronized(locks) { locks.getOrPut(key) { Any() } }
        synchronized(lock) {
            val merged = manifest(key) + (template.path to template.sha)
            synchronized(this) { manifests.remove(key) }
            writeAtomic(key, JsonObject(merged.mapValues { JsonPrimitive(it.value) }).toString())
        }
    }
}
