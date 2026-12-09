package uk.gov.hmcts.templatepreview.core.library

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Writes through a temporary file and a rename, so readers never see a partial file. */
fun writeAtomic(file: Path, data: ByteArray) {
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling("${file.fileName}.${ProcessHandle.current().pid()}-${UUID.randomUUID().toString().take(8)}.tmp")
    try {
        Files.write(temp, data)
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: IOException) {
        Files.deleteIfExists(temp)
        throw e
    }
}

fun writeAtomic(file: Path, text: String) = writeAtomic(file, text.toByteArray(Charsets.UTF_8))

/** The parsed JSON, or null when the file is missing or isn't JSON. */
fun readJson(file: Path): JsonElement? =
    try {
        Json.parseToJsonElement(Files.readString(file))
    } catch (_: NoSuchFileException) {
        null
    } catch (_: SerializationException) {
        null
    }
