package uk.gov.hmcts.docmosis

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A file entry of a zip archive; [read] returns its bytes. Encrypted and zip64 archives aren't .docx files Word writes, so they aren't supported. */
internal class ZipEntryData(val name: String, val mtime: LocalDateTime, val read: () -> ByteArray)

internal class ZipFile(val name: String, val data: ByteArray, val mtime: LocalDateTime)

internal object Zip {
    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)

    private fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

    /** The archive's file entries in central-directory order. */
    fun open(file: Path): List<ZipEntryData> {
        val label = file.toString()
        val notZip = { DocxError("$label isn't a readable zip, so it isn't a .docx") }
        val buf =
            try {
                Files.readAllBytes(file)
            } catch (_: Exception) {
                throw notZip()
            }
        var eocd = -1
        var i = buf.size - 22
        val lowest = maxOf(0, buf.size - 22 - 0xffff)
        while (i >= lowest) {
            if (u32(buf, i) == 0x06054b50L) {
                eocd = i
                break
            }
            i--
        }
        if (eocd < 0) throw notZip()
        val count = u16(buf, eocd + 10)
        var at = u32(buf, eocd + 16)
        if (count == 0xffff || at == 0xffffffffL) throw DocxError("$label is a zip64 archive, which a .docx isn't")
        val entries = ArrayList<ZipEntryData>()
        for (k in 0 until count) {
            val p = at.toInt()
            if (at + 46 > buf.size || u32(buf, p) != 0x02014b50L) throw notZip()
            val flags = u16(buf, p + 8)
            val method = u16(buf, p + 10)
            val mtime = fromDosTime(u16(buf, p + 12), u16(buf, p + 14))
            val compressed = u32(buf, p + 20)
            val size = u32(buf, p + 24)
            val nameLen = u16(buf, p + 28)
            val local = u32(buf, p + 42)
            val nameEnd = minOf(buf.size, p + 46 + nameLen)
            val name = String(buf, p + 46, nameEnd - (p + 46), if (flags and 0x800 != 0) StandardCharsets.UTF_8 else StandardCharsets.ISO_8859_1)
            at += 46L + nameLen + u16(buf, p + 30) + u16(buf, p + 32)
            if (name.endsWith("/")) continue
            val read = {
                if (flags and 1 != 0) throw DocxError("$label: $name is encrypted")
                if (local + 30 > buf.size || u32(buf, local.toInt()) != 0x04034b50L) throw notZip()
                val l = local.toInt()
                val start = l + 30 + u16(buf, l + 26) + u16(buf, l + 28)
                val end = minOf(buf.size.toLong(), start + compressed).toInt()
                val raw = if (start >= end) ByteArray(0) else buf.copyOfRange(start, end)
                val data =
                    when (method) {
                        0 -> raw
                        8 -> inflate(raw) ?: throw DocxError("$label: $name is corrupt")
                        else -> throw DocxError("$label: $name uses zip compression method $method, which isn't supported")
                    }
                if (data.size.toLong() != size) throw DocxError("$label: $name is corrupt")
                data
            }
            entries.add(ZipEntryData(name, mtime, read))
        }
        return entries
    }

    private fun inflate(raw: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(chunk, 0, n)
            }
            return out.toByteArray()
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    /** Files zipped in the order given. An entry deflate doesn't shrink is stored, as zip does. */
    fun build(files: List<ZipFile>): ByteArray {
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        var offset = 0L
        for (f in files) {
            val name = f.name.toByteArray(StandardCharsets.UTF_8)
            val deflated = deflate(f.data)
            val stored = deflated.size >= f.data.size
            val body = if (stored) f.data else deflated
            val (time, date) = toDosTime(f.mtime)
            val local = ByteArray(30)
            put32(local, 0, 0x04034b50L)
            put16(local, 4, 20)
            put16(local, 6, if (f.name.any { it.code < 0x20 || it.code > 0x7e }) 0x800 else 0)
            put16(local, 8, if (stored) 0 else 8)
            put16(local, 10, time)
            put16(local, 12, date)
            put32(local, 14, crc32(f.data))
            put32(local, 18, body.size.toLong())
            put32(local, 22, f.data.size.toLong())
            put16(local, 26, name.size)
            val entry = ByteArray(46)
            put32(entry, 0, 0x02014b50L)
            put16(entry, 4, 20)
            System.arraycopy(local, 4, entry, 6, 26)
            put32(entry, 42, offset)
            out.write(local)
            out.write(name)
            out.write(body)
            central.write(entry)
            central.write(name)
            offset += local.size + name.size + body.size
        }
        val end = ByteArray(22)
        put32(end, 0, 0x06054b50L)
        put16(end, 8, files.size)
        put16(end, 10, files.size)
        put32(end, 12, central.size().toLong())
        put32(end, 16, offset)
        out.write(central.toByteArray())
        out.write(end)
        return out.toByteArray()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun crc32(data: ByteArray): Long = CRC32().also { it.update(data) }.value

    private fun put16(b: ByteArray, at: Int, v: Int) {
        b[at] = v.toByte()
        b[at + 1] = (v shr 8).toByte()
    }

    private fun put32(b: ByteArray, at: Int, v: Long) {
        put16(b, at, (v and 0xffff).toInt())
        put16(b, at + 2, ((v shr 16) and 0xffff).toInt())
    }

    /** DOS dates and times are local time, as zip and unzip treat them. */
    private fun toDosTime(mtime: LocalDateTime): Pair<Int, Int> {
        val d = if (mtime.year < 1980) LocalDateTime.of(1980, 1, 1, 0, 0) else mtime
        return ((d.hour shl 11) or (d.minute shl 5) or (d.second shr 1)) to (((d.year - 1980) shl 9) or (d.monthValue shl 5) or d.dayOfMonth)
    }

    private fun fromDosTime(time: Int, date: Int): LocalDateTime =
        LocalDateTime.of(1980 + (date shr 9), 1, 1, 0, 0)
            .plusMonths((((date shr 5) and 15) - 1).toLong())
            .plusDays(((date and 31) - 1).toLong())
            .plusHours((time shr 11).toLong())
            .plusMinutes(((time shr 5) and 63).toLong())
            .plusSeconds(((time and 31) * 2).toLong())

    fun toLocal(time: java.nio.file.attribute.FileTime): LocalDateTime = LocalDateTime.ofInstant(time.toInstant(), ZoneId.systemDefault())

    fun toFileTime(time: LocalDateTime): java.nio.file.attribute.FileTime =
        java.nio.file.attribute.FileTime.from(time.atZone(ZoneId.systemDefault()).toInstant())
}
