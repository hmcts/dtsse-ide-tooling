package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

const val SIDECAR_FOLDER = ".hmcts-template-preview"

@OptIn(ExperimentalSerializationApi::class)
private val PRETTY = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

/** An 8-character hash of a path, to tell apart templates that share a file name. */
fun shortHash(file: Path): String =
    MessageDigest.getInstance("SHA-256")
        .digest(file.toAbsolutePath().normalize().toString().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(8)

private fun stem(file: Path): String = file.fileName.toString().substringBeforeLast('.', file.fileName.toString())

/**
 * The template's path relative to the workspace, without its extension, as the sidecar folder name:
 * `docs/X.docx` saves to `.hmcts-template-preview/docs/X/default.json`. A template outside the workspace uses
 * `_external/<name>-<hash>`.
 */
private fun sidecarKey(root: Path, docx: Path): Path {
    val name = stem(docx)
    val base = (docx.toAbsolutePath().normalize().parent ?: docx.toAbsolutePath().normalize().root).resolve(name)
    val normalRoot = root.toAbsolutePath().normalize()
    val relative = if (base.root == normalRoot.root) normalRoot.relativize(base) else null
    if (relative == null || relative.toString().isEmpty() || relative.startsWith("..")) {
        return Path.of("_external", "$name-${shortHash(docx)}")
    }
    return relative
}

fun sidecarPath(root: Path, docx: Path): Path =
    root.resolve(SIDECAR_FOLDER).resolve(sidecarKey(root, docx)).resolve("default.json")

/** Where earlier versions saved data, keyed by the template's file name alone. */
fun legacySidecarPath(root: Path, docx: Path): Path = root.resolve(SIDECAR_FOLDER).resolve(stem(docx)).resolve("default.json")

/** Creates the sidecar folder with a `*` .gitignore so saved data is never committed. */
fun ensureSidecarFolder(root: Path, file: Path) {
    Files.createDirectories(file.parent)
    val ignore = root.resolve(SIDECAR_FOLDER).resolve(".gitignore")
    try {
        Files.writeString(ignore, "*\n", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    } catch (_: FileAlreadyExistsException) {
        // CREATE_NEW refuses to overwrite: the folder already has its .gitignore.
    }
}

/** The saved data, null when there is none or the file holds something other than an object; throws when it is not JSON. */
fun readSidecar(file: Path): JsonObject? {
    val text =
        try {
            Files.readString(file)
        } catch (_: NoSuchFileException) {
            return null
        }
    return Json.parseToJsonElement(text) as? JsonObject
}

data class SavedData(val data: JsonObject, val from: Path)

/**
 * Reads the template's sidecar, falling back to the file-name-keyed one earlier versions wrote.
 * The fallback is left in place; the data is saved to the new path on the next render or save.
 */
fun readTemplateSidecar(root: Path, docx: Path): SavedData? {
    val file = sidecarPath(root, docx)
    readSidecar(file)?.let { return SavedData(it, file) }
    val legacy = legacySidecarPath(root, docx)
    if (legacy == file) return null
    return readSidecar(legacy)?.let { SavedData(it, legacy) }
}

@Throws(IOException::class)
fun writeSidecar(root: Path, file: Path, data: JsonObject) {
    ensureSidecarFolder(root, file)
    Files.writeString(file, PRETTY.encodeToString(JsonObject.serializer(), data) + "\n")
}
