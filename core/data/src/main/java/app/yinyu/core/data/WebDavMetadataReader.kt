package app.yinyu.core.data

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit

/** Reads audio tags through bounded HTTP range requests without downloading the whole song. */
internal class WebDavMetadataReader {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    fun read(source: SourceEntity, headers: Map<String, String>, track: TrackEntity,
             includeCodec: Boolean = false): AudioFileMetadata {
        val root = source.baseUrl?.toHttpUrlOrNull() ?: throw IOException("无效的 WebDAV 来源")
        val url = track.uri.toHttpUrlOrNull() ?: throw IOException("无效的歌曲地址")
        if (!url.isWithin(root) || track.sizeBytes <= 0) throw IOException("无法读取歌曲长度或地址")
        val dataSource = RangeDataSource(client, url, track.sizeBytes, headers)
        val retriever = MediaMetadataRetriever()
        val metadata = try {
            retriever.setDataSource(dataSource)
            fun tag(key: Int) = retriever.extractMetadata(key)
                ?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }
            AudioFileMetadata(
                title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                albumArtist = tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                genre = tag(MediaMetadataRetriever.METADATA_KEY_GENRE),
                year = tag(MediaMetadataRetriever.METADATA_KEY_YEAR),
                trackNumber = tag(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                discNumber = tag(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                durationMs = tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?.takeIf { it > 0 },
                bitrate = tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull(),
                sampleRate = tag(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull(),
                bitDepth = tag(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull(),
                codecMime = tag(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
            )
        } finally {
            retriever.release()
            dataSource.close()
        }
        if (!includeCodec) return metadata
        val codecSource = RangeDataSource(client, url, track.sizeBytes, headers)
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(codecSource)
            val audioFormat = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            metadata.copy(
                codecMime = audioFormat?.getString(MediaFormat.KEY_MIME) ?: metadata.codecMime,
                sampleRate = metadata.sampleRate ?: audioFormat?.takeIf {
                    it.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                }?.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            )
        } catch (_: Exception) { metadata }
        finally {
            extractor.release()
            codecSource.close()
        }
    }

    fun readArtwork(source: SourceEntity, headers: Map<String, String>, track: TrackEntity): ByteArray? {
        val root = source.baseUrl?.toHttpUrlOrNull() ?: return null
        val url = track.uri.toHttpUrlOrNull() ?: return null
        if (!url.isWithin(root) || track.sizeBytes <= 0) return null
        val dataSource = RangeDataSource(client, url, track.sizeBytes, headers, 8L * 1024 * 1024)
        val retriever = MediaMetadataRetriever()
        val embedded = try {
            retriever.setDataSource(dataSource)
            retriever.embeddedPicture?.takeIf { it.size <= 4 * 1024 * 1024 }
        } finally {
            retriever.release()
            dataSource.close()
        }
        if (embedded != null) return embedded
        for (name in listOf("cover.jpg", "folder.jpg", "front.jpg", "album.jpg")) {
            val imageUrl = url.newBuilder().setPathSegment(url.pathSize - 1, name)
                .query(null).fragment(null).build()
            if (!imageUrl.isWithin(root)) continue
            val request = Request.Builder().url(imageUrl).get().apply {
                WebDavAuth.apply(this, headers)
            }.build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bytes = response.body?.byteStream()?.use { it.readNBytes(4 * 1024 * 1024 + 1) }
                    if (bytes != null && bytes.isNotEmpty() && bytes.size <= 4 * 1024 * 1024)
                        return bytes
                }
            }
        }
        return null
    }

    fun readEmbeddedLyrics(source: SourceEntity, headers: Map<String, String>, track: TrackEntity): String? {
        val root = source.baseUrl?.toHttpUrlOrNull() ?: return null
        val url = track.uri.toHttpUrlOrNull() ?: return null
        if (!url.isWithin(root) || track.sizeBytes <= 0) return null
        val dataSource = RangeDataSource(client, url, track.sizeBytes, headers, 12L * 1024 * 1024)
        return try {
            EmbeddedLyricsReader(track.sizeBytes) { position, size ->
                val bytes = ByteArray(size)
                var filled = 0
                while (filled < size) {
                    val count = dataSource.readAt(position + filled, bytes, filled, size - filled)
                    if (count <= 0) throw IOException("歌词数据不完整")
                    filled += count
                }
                bytes
            }.read()
        } finally { dataSource.close() }
    }

    fun readSidecarLyrics(source: SourceEntity, headers: Map<String, String>, track: TrackEntity): String? {
        val root = source.baseUrl?.toHttpUrlOrNull() ?: return null
        val audioUrl = track.uri.toHttpUrlOrNull() ?: return null
        if (!audioUrl.isWithin(root)) return null
        val filename = audioUrl.pathSegments.lastOrNull() ?: return null
        val base = filename.substringBeforeLast('.', "")
        if (base.isBlank()) return null
        val url = audioUrl.newBuilder()
            .setPathSegment(audioUrl.pathSize - 1, "$base.lrc")
            .query(null).fragment(null).build()
        if (!url.isWithin(root)) return null
        val request = Request.Builder().url(url).get().apply {
            WebDavAuth.apply(this, headers)
        }.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) return null
            val input = response.body?.byteStream() ?: return null
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size() + read > 512 * 1024) return null
                output.write(buffer, 0, read)
            }
            val bytes = output.toByteArray()
            if (bytes.isEmpty()) return null
            return when {
                bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                    bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16LE)
                bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                    bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16BE)
                else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            }
        }
    }

    private fun HttpUrl.isWithin(root: HttpUrl): Boolean =
        scheme == root.scheme && host == root.host && port == root.port &&
            encodedPath.startsWith(root.encodedPath)

    private class RangeDataSource(
        private val client: OkHttpClient,
        private val url: HttpUrl,
        private val fileSize: Long,
        private val headers: Map<String, String>,
        private val maxBytes: Long = 2L * 1024 * 1024,
    ) : MediaDataSource() {
        private val blocks = object : LinkedHashMap<Long, ByteArray>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>): Boolean =
                size > 4
        }
        private var downloaded = 0L
        private var closed = false

        override fun getSize(): Long = fileSize

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (closed) throw IOException("元数据读取已结束")
            if (position < 0 || offset < 0 || size < 0 || offset > buffer.size - size)
                throw IOException("无效的读取范围")
            if (size == 0) return 0
            if (position >= fileSize) return -1
            val blockStart = position / BLOCK_SIZE * BLOCK_SIZE
            val block = blocks[blockStart] ?: fetch(blockStart).also { blocks[blockStart] = it }
            val insideBlock = (position - blockStart).toInt()
            if (insideBlock >= block.size) throw IOException("WebDAV 返回的数据不足")
            val count = minOf(size, block.size - insideBlock)
            block.copyInto(buffer, offset, insideBlock, insideBlock + count)
            return count
        }

        private fun fetch(start: Long): ByteArray {
            val end = minOf(fileSize - 1, start + BLOCK_SIZE - 1)
            val requested = end - start + 1
            if (downloaded + requested > maxBytes) throw IOException("歌曲读取量超出限制")
            executeRange(start, end).use { response ->
                if (response.code != 206) throw IOException("WebDAV 不支持分段读取：HTTP ${response.code}")
                val contentRange = response.header("Content-Range")
                    ?.let(CONTENT_RANGE::matchEntire)
                    ?: throw IOException("WebDAV 返回了无效的分段范围")
                val returnedStart = contentRange.groupValues[1].toLongOrNull()
                val returnedEnd = contentRange.groupValues[2].toLongOrNull()
                val returnedSize = contentRange.groupValues[3].toLongOrNull()
                if (returnedStart != start || returnedEnd != end || returnedSize != fileSize)
                    throw IOException("WebDAV 返回的分段范围与文件不符")
                val body = response.body ?: throw IOException("WebDAV 返回空内容")
                val bytes = ByteArray(requested.toInt())
                body.byteStream().use { input ->
                    var filled = 0
                    while (filled < bytes.size) {
                        val count = input.read(bytes, filled, bytes.size - filled)
                        if (count < 0) throw IOException("WebDAV 分段内容不完整")
                        filled += count
                    }
                }
                downloaded += bytes.size
                return bytes
            }
        }

        private fun executeRange(start: Long, end: Long): Response {
            var requestUrl = url
            var sendHeaders = true
            repeat(4) {
                val request = Request.Builder().url(requestUrl)
                    .header("Range", "bytes=$start-$end")
                    .header("Accept-Encoding", "identity")
                    .apply {
                        if (sendHeaders) WebDavAuth.apply(this, headers)
                    }
                    .get().build()
                val response = client.newCall(request).execute()
                if (response.code !in listOf(301, 302, 303, 307, 308)) return response
                val next = response.header("Location")?.let(requestUrl::resolve)
                response.close()
                if (next == null || next.username.isNotEmpty() || next.password.isNotEmpty() ||
                    next.scheme !in listOf("http", "https") ||
                    url.scheme == "https" && next.scheme != "https") {
                    throw IOException("WebDAV 返回了不安全的跳转地址")
                }
                requestUrl = next
                // Signed CDN redirects may use another host; credentials never follow a redirect.
                sendHeaders = false
            }
            throw IOException("WebDAV 跳转次数过多")
        }

        @Synchronized
        override fun close() {
            closed = true
            blocks.clear()
        }

        companion object {
            private const val BLOCK_SIZE = 128L * 1024
            private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
        }
    }
}

data class AudioFileMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: String?,
    val trackNumber: String?,
    val discNumber: String?,
    val durationMs: Long?,
    val bitrate: Long? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val codecMime: String? = null,
)
