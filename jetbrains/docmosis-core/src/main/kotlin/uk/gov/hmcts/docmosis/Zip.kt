package uk.gov.hmcts.docmosis

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A file entry of a zip archive; [read] returns its bytes. Encrypted and zip64 archives aren't .docx files Word writes, so they aren't supported. */
internal class ZipEntryData(val name: String, val read: () -> ByteArray)

internal object Zip {
    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)

    private fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

    /** The archive's file entries in central-directory order. */
    fun open(file: Path): List<ZipEntryData> {
        val label = file.toString()
        val buf =
            try {
                Files.readAllBytes(file)
            } catch (_: Exception) {
                throw notZip(label)
            }
        val eocd = findEndRecord(buf)
        if (eocd < 0) throw notZip(label)
        val count = u16(buf, eocd + 10)
        var at = u32(buf, eocd + 16)
        if (count == 0xffff || at == 0xffffffffL) throw DocxError("$label is a zip64 archive, which a .docx isn't")
        val entries = ArrayList<ZipEntryData>()
        for (k in 0 until count) {
            val p = at.toInt()
            if (at + 46 > buf.size || u32(buf, p) != 0x02014b50L) throw notZip(label)
            val entry = centralEntry(buf, label, p)
            at += 46L + u16(buf, p + 28) + u16(buf, p + 30) + u16(buf, p + 32)
            if (entry.name.endsWith("/")) continue
            entries.add(ZipEntryData(entry.name) { extract(buf, entry) })
        }
        return entries
    }

    private fun notZip(label: String) = DocxError("$label isn't a readable zip, so it isn't a .docx")

    /** Where the end-of-central-directory record starts, searching back from the end of the file, or -1. */
    private fun findEndRecord(buf: ByteArray): Int {
        val lowest = maxOf(0, buf.size - 22 - 0xffff)
        for (i in buf.size - 22 downTo lowest) {
            if (u32(buf, i) == 0x06054b50L) return i
        }
        return -1
    }

    private class CentralEntry(val label: String, val name: String, val flags: Int, val method: Int, val compressed: Long, val size: Long, val local: Long)

    private fun centralEntry(buf: ByteArray, label: String, p: Int): CentralEntry {
        val flags = u16(buf, p + 8)
        val nameLen = u16(buf, p + 28)
        val nameEnd = minOf(buf.size, p + 46 + nameLen)
        val name = String(buf, p + 46, nameEnd - (p + 46), if (flags and 0x800 != 0) StandardCharsets.UTF_8 else StandardCharsets.ISO_8859_1)
        return CentralEntry(label, name, flags, u16(buf, p + 10), u32(buf, p + 20), u32(buf, p + 24), u32(buf, p + 42))
    }

    private fun extract(buf: ByteArray, entry: CentralEntry): ByteArray {
        val label = entry.label
        val name = entry.name
        if (entry.flags and 1 != 0) throw DocxError("$label: $name is encrypted")
        if (entry.local + 30 > buf.size || u32(buf, entry.local.toInt()) != 0x04034b50L) throw notZip(label)
        val l = entry.local.toInt()
        val start = l + 30 + u16(buf, l + 26) + u16(buf, l + 28)
        val end = minOf(buf.size.toLong(), start + entry.compressed).toInt()
        val raw = if (start >= end) ByteArray(0) else buf.copyOfRange(start, end)
        val data =
            when (entry.method) {
                0 -> raw
                8 -> inflate(raw, entry.size) ?: throw DocxError("$label: $name is corrupt")
                else -> throw DocxError("$label: $name uses zip compression method ${entry.method}, which isn't supported")
            }
        if (data.size.toLong() != entry.size) throw DocxError("$label: $name is corrupt")
        return data
    }

    /** The inflated bytes, or null when they are corrupt or run past [limit], the size the entry declares. */
    private fun inflate(raw: ByteArray, limit: Long): ByteArray? {
        val inflater = Inflater(true)
        try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(chunk, 0, n)
                if (out.size() > limit) return null
            }
            return out.toByteArray()
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }
}
