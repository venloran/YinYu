package app.yinyu

import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class TagChanges(
    val title: String, val artist: String, val album: String,
    val artwork: ByteArray?, val lyrics: String?,
)

/** Rewrites only well-formed MP3 ID3v2 and FLAC metadata, preserving audio bytes and other tags. */
internal object AudioTagWriter {
    fun write(original: File, output: File, extension: String, changes: TagChanges) {
        when (extension.lowercase()) {
            "mp3" -> writeMp3(original, output, changes)
            "flac" -> writeFlac(original, output, changes)
            else -> throw IOException("此格式暂不支持安全写回源文件：$extension")
        }
    }

    private fun writeMp3(original: File, output: File, changes: TagChanges) {
        RandomAccessFile(original, "r").use { input ->
            val header = ByteArray(10)
            val hasTag = input.length() >= 10 && input.read(header) == 10 &&
                header.copyOfRange(0, 3).contentEquals("ID3".toByteArray())
            val version = if (hasTag) header[3].toInt() and 255 else 3
            if (version !in 3..4 || hasTag && header[5].toInt() != 0)
                throw IOException("不支持带扩展或压缩标记的 ID3 标签写回")
            val oldSize = if (hasTag) syncSafe(header, 6) else 0
            val oldEnd = if (hasTag) 10L + oldSize else 0L
            if (oldSize > 32 * 1024 * 1024 || oldEnd > input.length())
                throw IOException("原始 ID3 标签大小无效")
            val oldFrames = if (hasTag) ByteArray(oldSize).also { input.readFully(it) }
                else byteArrayOf()
            val frames = ByteArrayOutputStream()
            var at = 0
            while (at + 10 <= oldFrames.size) {
                val id = oldFrames.copyOfRange(at, at + 4).toString(Charsets.US_ASCII)
                if (id.all { it == '\u0000' }) break
                if (!id.matches(Regex("[A-Z0-9]{4}"))) throw IOException("原始 ID3 帧不完整")
                val size = if (version == 4) syncSafe(oldFrames, at + 4)
                    else be32(oldFrames, at + 4)
                if (size < 0 || at + 10L + size > oldFrames.size)
                    throw IOException("原始 ID3 帧长度无效")
                if (id !in setOf("TIT2", "TPE1", "TALB") &&
                    (id != "APIC" || changes.artwork == null) &&
                    (id != "USLT" || changes.lyrics == null))
                    frames.write(oldFrames, at, 10 + size)
                at += 10 + size
            }
            frame(frames, "TIT2", textPayload(changes.title, version), version)
            frame(frames, "TPE1", textPayload(changes.artist, version), version)
            frame(frames, "TALB", textPayload(changes.album, version), version)
            changes.artwork?.let { artwork ->
                val mime = imageMime(artwork)
                val payload = ByteArrayOutputStream().apply {
                    write(0); write(mime.toByteArray(Charsets.US_ASCII)); write(0)
                    write(3); write(0); write(artwork)
                }.toByteArray()
                frame(frames, "APIC", payload, version)
            }
            changes.lyrics?.let { lyrics ->
                val payload = ByteArrayOutputStream().apply {
                    write(if (version == 4) 3 else 1)
                    write("eng".toByteArray(Charsets.US_ASCII))
                    if (version == 4) write(0) else { write(0); write(0) }
                    write(encodeText(lyrics, version))
                }.toByteArray()
                frame(frames, "USLT", payload, version)
            }
            val body = frames.toByteArray()
            if (body.size >= 1 shl 28) throw IOException("新 ID3 标签过大")
            FileOutputStream(output).use { destination ->
                destination.write("ID3".toByteArray(Charsets.US_ASCII))
                destination.write(byteArrayOf(version.toByte(), 0, 0))
                destination.write(syncSafeBytes(body.size))
                destination.write(body)
                input.seek(oldEnd)
                copyRemainder(input, destination)
                destination.fd.sync()
            }
        }
    }

    private data class FlacBlock(val type: Int, val data: ByteArray)

    private fun writeFlac(original: File, output: File, changes: TagChanges) {
        RandomAccessFile(original, "r").use { input ->
            if (input.length() < 8 || ByteArray(4).also(input::readFully)
                    .toString(Charsets.US_ASCII) != "fLaC")
                throw IOException("无效的 FLAC 文件")
            val blocks = mutableListOf<FlacBlock>()
            var last = false
            while (!last) {
                if (blocks.size >= 128) throw IOException("FLAC 元数据块过多")
                val flags = input.readUnsignedByte()
                last = flags and 0x80 != 0
                val type = flags and 0x7f
                val size = input.readUnsignedByte() shl 16 or
                    (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                if (size > 16 * 1024 * 1024 || input.filePointer + size > input.length())
                    throw IOException("FLAC 元数据块长度无效")
                blocks += FlacBlock(type, ByteArray(size).also(input::readFully))
            }
            if (blocks.firstOrNull()?.type != 0) throw IOException("FLAC 缺少 STREAMINFO")
            val audioStart = input.filePointer
            val newBlocks = mutableListOf<FlacBlock>()
            var wroteComments = false
            for (block in blocks) {
                if (block.type == 4) {
                    if (!wroteComments) {
                        newBlocks += FlacBlock(4, replaceComments(block.data, changes))
                        wroteComments = true
                    }
                } else if (block.type != 6 || changes.artwork == null) newBlocks += block
            }
            if (!wroteComments) newBlocks += FlacBlock(4, replaceComments(null, changes))
            changes.artwork?.let { newBlocks += FlacBlock(6, pictureBlock(it)) }
            FileOutputStream(output).use { destination ->
                destination.write("fLaC".toByteArray(Charsets.US_ASCII))
                newBlocks.forEachIndexed { index, block ->
                    if (block.data.size >= 1 shl 24) throw IOException("FLAC 元数据过大")
                    destination.write(block.type or if (index == newBlocks.lastIndex) 0x80 else 0)
                    destination.write(block.data.size shr 16 and 255)
                    destination.write(block.data.size shr 8 and 255)
                    destination.write(block.data.size and 255)
                    destination.write(block.data)
                }
                input.seek(audioStart)
                copyRemainder(input, destination)
                destination.fd.sync()
            }
        }
    }

    private fun replaceComments(data: ByteArray?, changes: TagChanges): ByteArray {
        val buffer = ByteBuffer.wrap(data ?: byteArrayOf()).order(ByteOrder.LITTLE_ENDIAN)
        val vendor = if (data != null) {
            if (buffer.remaining() < 4) throw IOException("FLAC 注释格式错误")
            val size = buffer.int
            if (size < 0 || size > buffer.remaining()) throw IOException("FLAC 注释格式错误")
            ByteArray(size).also(buffer::get)
        } else "YinYu".toByteArray()
        val comments = mutableListOf<String>()
        if (data != null) {
            if (buffer.remaining() < 4) throw IOException("FLAC 注释格式错误")
            val count = buffer.int
            if (count !in 0..100_000) throw IOException("FLAC 注释数量无效")
            repeat(count) {
                if (buffer.remaining() < 4) throw IOException("FLAC 注释格式错误")
                val size = buffer.int
                if (size < 0 || size > buffer.remaining()) throw IOException("FLAC 注释格式错误")
                comments += ByteArray(size).also(buffer::get).toString(Charsets.UTF_8)
            }
        }
        val changed = setOf("TITLE", "ARTIST", "ALBUM") +
            if (changes.lyrics != null) setOf("LYRICS", "LYRIC", "LRC") else emptySet()
        val kept = comments.filterNot { it.substringBefore('=').uppercase() in changed }
        val updated = kept + listOf("TITLE=${changes.title}", "ARTIST=${changes.artist}",
            "ALBUM=${changes.album}") +
            (changes.lyrics?.let { listOf("LYRICS=$it") } ?: emptyList())
        val output = ByteArrayOutputStream()
        writeLe32(output, vendor.size); output.write(vendor)
        writeLe32(output, updated.size)
        updated.forEach { value ->
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeLe32(output, bytes.size); output.write(bytes)
        }
        return output.toByteArray()
    }

    private fun pictureBlock(artwork: ByteArray): ByteArray {
        val mime = imageMime(artwork).toByteArray(Charsets.US_ASCII)
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(artwork, 0, artwork.size, dimensions)
        if (dimensions.outWidth <= 0 || dimensions.outHeight <= 0)
            throw IOException("封面不是可识别的图片")
        val output = ByteArrayOutputStream()
        writeBe32(output, 3); writeBe32(output, mime.size); output.write(mime)
        writeBe32(output, 0); writeBe32(output, dimensions.outWidth)
        writeBe32(output, dimensions.outHeight); writeBe32(output, 24)
        writeBe32(output, 0); writeBe32(output, artwork.size); output.write(artwork)
        return output.toByteArray()
    }

    private fun imageMime(bytes: ByteArray): String = when {
        bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(
            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> "image/png"
        bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() -> "image/jpeg"
        else -> throw IOException("写回封面仅支持 JPEG 或 PNG")
    }

    private fun textPayload(value: String, version: Int): ByteArray =
        byteArrayOf(if (version == 4) 3 else 1) + encodeText(value, version)

    private fun encodeText(value: String, version: Int): ByteArray =
        if (version == 4) value.toByteArray(Charsets.UTF_8)
        else value.toByteArray(Charsets.UTF_16)

    private fun frame(output: ByteArrayOutputStream, id: String, data: ByteArray, version: Int) {
        output.write(id.toByteArray(Charsets.US_ASCII))
        if (version == 4) output.write(syncSafeBytes(data.size))
        else writeBe32(output, data.size)
        output.write(0); output.write(0); output.write(data)
    }

    private fun syncSafe(bytes: ByteArray, start: Int): Int {
        if ((start until start + 4).any { bytes[it].toInt() and 0x80 != 0 })
            throw IOException("ID3 大小字段无效")
        return (bytes[start].toInt() shl 21) or (bytes[start + 1].toInt() shl 14) or
            (bytes[start + 2].toInt() shl 7) or bytes[start + 3].toInt()
    }

    private fun syncSafeBytes(size: Int) = byteArrayOf((size shr 21 and 127).toByte(),
        (size shr 14 and 127).toByte(), (size shr 7 and 127).toByte(), (size and 127).toByte())

    private fun be32(bytes: ByteArray, start: Int) = ByteBuffer.wrap(bytes, start, 4)
        .order(ByteOrder.BIG_ENDIAN).int
    private fun writeBe32(output: ByteArrayOutputStream, value: Int) {
        output.write(value shr 24 and 255); output.write(value shr 16 and 255)
        output.write(value shr 8 and 255); output.write(value and 255)
    }
    private fun writeLe32(output: ByteArrayOutputStream, value: Int) {
        output.write(value and 255); output.write(value shr 8 and 255)
        output.write(value shr 16 and 255); output.write(value shr 24 and 255)
    }
    private fun copyRemainder(input: RandomAccessFile, output: FileOutputStream) {
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
        }
    }
}
