package app.yinyu.core.data

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** Reads lyric tags through random access. Callers may back this with a local file or HTTP ranges. */
class EmbeddedLyricsReader(
    private val fileSize: Long,
    private val readAt: (Long, Int) -> ByteArray,
) {
    fun read(): String? {
        if (fileSize < 10) return null
        val head = bytes(0, minOf(12L, fileSize).toInt())
        return when {
            head.startsWith("ID3") -> readId3(head) ?: run {
                val next = 10L + syncSafe(head, 6)
                if (next + 4 <= fileSize && bytes(next, 4).startsWith("fLaC")) readFlac(next)
                else null
            }
            head.startsWith("fLaC") -> readFlac(0)
            head.size >= 8 && head.copyOfRange(4, 8).startsWith("ftyp") -> readMp4()
            else -> null
        }?.trim()?.takeIf(String::isNotEmpty)
    }

    private fun readId3(header: ByteArray): String? {
        val version = header[3].u()
        if (version !in 2..4) return null
        val size = syncSafe(header, 6)
        if (size <= 0 || size > MAX_TAG || 10L + size > fileSize) return null
        var tag = bytes(10, size)
        if (header[5].u() and 0x80 != 0) tag = deUnsynchronize(tag)
        var cursor = 0
        if (header[5].u() and 0x40 != 0 && tag.size >= 4) {
            val extended = if (version == 4) syncSafe(tag, 0) else be32(tag, 0)
            cursor = if (version == 4) extended else extended + 4
            if (cursor !in 0..tag.size) return null
        }
        while (cursor + (if (version == 2) 6 else 10) <= tag.size) {
            val idLength = if (version == 2) 3 else 4
            val id = tag.copyOfRange(cursor, cursor + idLength).toString(Charsets.ISO_8859_1)
            if (id.all { it == '\u0000' }) break
            if (!id.all { it.isLetterOrDigit() }) break
            val frameSize = when (version) {
                2 -> (tag[cursor + 3].u() shl 16) or (tag[cursor + 4].u() shl 8) or tag[cursor + 5].u()
                4 -> syncSafe(tag, cursor + 4)
                else -> be32(tag, cursor + 4)
            }
            val headerSize = if (version == 2) 6 else 10
            if (frameSize <= 0 || frameSize > tag.size - cursor - headerSize) break
            val payload = tag.copyOfRange(cursor + headerSize, cursor + headerSize + frameSize)
            val result = when (id) {
                "USLT", "ULT" -> unsynchronizedLyrics(payload)
                "SYLT", "SLT" -> synchronizedLyrics(payload)
                "TXXX", "TXX", "COMM", "COM" -> describedLyrics(payload, id)
                else -> null
            }
            if (!result.isNullOrBlank()) return result
            cursor += headerSize + frameSize
        }
        return null
    }

    private fun unsynchronizedLyrics(payload: ByteArray): String? {
        if (payload.size < 5) return null
        val encoding = payload[0].u()
        val contentStart = afterTerminator(payload, 4, encoding) ?: return null
        return decodeText(payload, contentStart, payload.size, encoding).takeIf(String::isNotBlank)
    }

    private fun synchronizedLyrics(payload: ByteArray): String? {
        if (payload.size < 7 || payload[4].u() != 2) return null // milliseconds only
        val encoding = payload[0].u()
        var cursor = afterTerminator(payload, 6, encoding) ?: return null
        val lines = mutableListOf<String>()
        while (cursor < payload.size && lines.size < 1000) {
            val next = afterTerminator(payload, cursor, encoding) ?: break
            if (next + 4 > payload.size) break
            val text = decodeText(payload, cursor, next - terminatorSize(encoding), encoding).trim()
            val time = be32(payload, next)
            if (text.isNotBlank()) lines += "[%02d:%02d.%02d]%s".format(
                time / 60_000, time / 1000 % 60, time % 1000 / 10, text)
            cursor = next + 4
        }
        return lines.joinToString("\n").takeIf(String::isNotBlank)
    }

    private fun describedLyrics(payload: ByteArray, id: String): String? {
        if (payload.size < 3) return null
        val encoding = payload[0].u()
        val start = if (id == "COMM" || id == "COM") 4 else 1
        if (start >= payload.size) return null
        val valueStart = afterTerminator(payload, start, encoding) ?: return null
        val description = decodeText(payload, start, valueStart - terminatorSize(encoding), encoding)
        if (!description.contains("lyric", ignoreCase = true) &&
            !description.contains("歌词")) return null
        return decodeText(payload, valueStart, payload.size, encoding).takeIf(String::isNotBlank)
    }

    private fun readFlac(start: Long): String? {
        var cursor = start + 4L
        repeat(100) {
            if (cursor + 4 > fileSize) return null
            val header = bytes(cursor, 4)
            val last = header[0].u() and 0x80 != 0
            val type = header[0].u() and 0x7F
            val size = (header[1].u() shl 16) or (header[2].u() shl 8) or header[3].u()
            cursor += 4
            if (cursor + size > fileSize) return null
            if (type == 4 && size <= MAX_TAG) {
                val result = parseVorbisComments(bytes(cursor, size))
                if (!result.isNullOrBlank()) return result
            }
            cursor += size
            if (last) return null
        }
        return null
    }

    private fun parseVorbisComments(data: ByteArray): String? {
        var cursor = 0
        if (data.size < 8) return null
        val vendor = le32(data, cursor); cursor += 4
        if (vendor < 0 || vendor > data.size - cursor - 4) return null
        cursor += vendor
        val count = le32(data, cursor); cursor += 4
        if (count !in 0..100_000) return null
        repeat(count) {
            if (cursor + 4 > data.size) return null
            val size = le32(data, cursor); cursor += 4
            if (size < 0 || size > data.size - cursor) return null
            val entry = data.copyOfRange(cursor, cursor + size).toString(Charsets.UTF_8)
            cursor += size
            val key = entry.substringBefore('=', "").uppercase()
                .replace("_", "").replace(" ", "")
            if (key in LYRIC_KEYS) return entry.substringAfter('=').takeIf(String::isNotBlank)
        }
        return null
    }

    private data class BoxHeader(val type: String, val start: Long, val content: Long, val end: Long)

    private fun readMp4(): String? = scanBoxes(0, fileSize, 0, 0)

    private fun scanBoxes(start: Long, end: Long, depth: Int, count: Int): String? {
        if (depth > 7 || count > 20_000) return null
        var cursor = start
        var inspected = count
        while (cursor + 8 <= end && inspected++ < 20_000) {
            val box = boxHeader(cursor, end) ?: break
            val result = when (box.type) {
                "moov", "udta", "ilst" -> scanBoxes(box.content, box.end, depth + 1, inspected)
                "meta" -> scanBoxes(box.content + 4, box.end, depth + 1, inspected)
                "\u00a9lyr" -> readMp4Data(box.content, box.end)
                "----" -> readMp4Freeform(box.content, box.end)
                else -> null
            }
            if (!result.isNullOrBlank()) return result
            cursor = box.end
        }
        return null
    }

    private fun readMp4Freeform(start: Long, end: Long): String? {
        var cursor = start
        var name: String? = null
        var value: String? = null
        while (cursor + 8 <= end) {
            val box = boxHeader(cursor, end) ?: break
            if (box.type == "name" && box.end - box.content in 4..256) {
                name = bytes(box.content + 4, (box.end - box.content - 4).toInt()).toString(Charsets.UTF_8)
            }
            if (box.type == "data") value = readMp4Text(box.content, box.end)
            cursor = box.end
        }
        return value?.takeIf { name?.contains("lyric", ignoreCase = true) == true }
    }

    private fun readMp4Data(start: Long, end: Long): String? {
        var cursor = start
        while (cursor + 8 <= end) {
            val box = boxHeader(cursor, end) ?: break
            if (box.type == "data") return readMp4Text(box.content, box.end)
            cursor = box.end
        }
        return null
    }

    private fun readMp4Text(start: Long, end: Long): String? {
        val length = end - start - 8 // type and locale fields
        if (length !in 1..MAX_TEXT.toLong()) return null
        val dataType = bytes(start, 4)[3].u()
        val data = bytes(start + 8, length.toInt())
        return when (dataType) {
            2 -> data.toString(Charsets.UTF_16BE)
            else -> data.toString(Charsets.UTF_8)
        }.trim('\u0000', '\uFEFF', ' ', '\n', '\r').takeIf(String::isNotBlank)
    }

    private fun boxHeader(position: Long, end: Long): BoxHeader? {
        val head = bytes(position, 8)
        val size32 = be32Unsigned(head, 0)
        val type = head.copyOfRange(4, 8).toString(Charsets.ISO_8859_1)
        val headerSize = if (size32 == 1L) 16 else 8
        val size = when (size32) {
            0L -> end - position
            1L -> if (position + 16 <= end) ByteBuffer.wrap(bytes(position + 8, 8)).long else return null
            else -> size32
        }
        if (size < headerSize || size > end - position) return null
        return BoxHeader(type, position, position + headerSize, position + size)
    }

    private fun bytes(position: Long, length: Int): ByteArray {
        if (position < 0 || length < 0 || length > MAX_TAG || position > fileSize - length)
            throw IOException("无效的歌词读取范围")
        val result = readAt(position, length)
        if (result.size != length) throw IOException("歌词数据不完整")
        return result
    }

    private fun ByteArray.startsWith(value: String): Boolean =
        size >= value.length && copyOfRange(0, value.length).toString(Charsets.ISO_8859_1) == value

    private fun Byte.u() = toInt() and 0xFF
    private fun be32(data: ByteArray, at: Int) = ByteBuffer.wrap(data, at, 4).order(ByteOrder.BIG_ENDIAN).int
    private fun be32Unsigned(data: ByteArray, at: Int) = be32(data, at).toLong() and 0xFFFFFFFFL
    private fun le32(data: ByteArray, at: Int) = ByteBuffer.wrap(data, at, 4).order(ByteOrder.LITTLE_ENDIAN).int
    private fun syncSafe(data: ByteArray, at: Int) =
        (data[at].u() shl 21) or (data[at + 1].u() shl 14) or
            (data[at + 2].u() shl 7) or data[at + 3].u()

    private fun deUnsynchronize(data: ByteArray): ByteArray {
        val output = ByteArray(data.size)
        var written = 0
        var index = 0
        while (index < data.size) {
            output[written++] = data[index]
            if (data[index].u() == 0xFF && index + 1 < data.size && data[index + 1].u() == 0) index++
            index++
        }
        return output.copyOf(written)
    }

    private fun terminatorSize(encoding: Int) = if (encoding == 1 || encoding == 2) 2 else 1

    private fun afterTerminator(data: ByteArray, from: Int, encoding: Int): Int? {
        val step = terminatorSize(encoding)
        var cursor = from
        while (cursor + step <= data.size) {
            if (data[cursor].u() == 0 && (step == 1 || data[cursor + 1].u() == 0)) return cursor + step
            cursor += step
        }
        return null
    }

    private fun decodeText(data: ByteArray, start: Int, end: Int, encoding: Int): String {
        if (start >= end || end > data.size) return ""
        val charset = when (encoding) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return data.copyOfRange(start, end).toString(charset)
            .trim('\u0000', '\uFEFF', ' ', '\n', '\r')
    }

    private companion object {
        const val MAX_TAG = 8 * 1024 * 1024
        const val MAX_TEXT = 2 * 1024 * 1024
        val LYRIC_KEYS = setOf("LYRIC", "LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "LRC", "WM/LYRICS")
    }
}
