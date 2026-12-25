package app.yinyu

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.data.WebDavCredentialStore
import app.yinyu.core.data.WebDavPlaybackHttp
import app.yinyu.playback.PlaybackCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Stages, validates, and conditionally replaces a WebDAV MP3/FLAC file. */
internal class SourceWriteback(private val context: Context, private val dao: LibraryDao,
    credentials: WebDavCredentialStore, private val cache: PlaybackCache) {
    private val client = WebDavPlaybackHttp(dao, credentials).client()

    suspend fun local(trackId: Long, title: String, artist: String, album: String,
        lyrics: String?): Unit = withContext(Dispatchers.IO) {
        val track = dao.trackById(trackId) ?: throw IOException("歌曲已不存在")
        require(!track.sourceId.startsWith("webdav:")) { "不是本地歌曲" }
        val uri = Uri.parse(track.uri)
        val extension = uri.lastPathSegment?.substringAfterLast('.', "")
            ?.takeIf { it.lowercase() in setOf("mp3", "flac") }
            ?: track.mimeType?.let { if ("flac" in it) "flac" else if ("mpeg" in it) "mp3" else null }
            ?: throw IOException("目前仅支持 MP3 和 FLAC 安全写回")
        require(track.sizeBytes in 1..512L * 1024 * 1024 &&
            context.cacheDir.usableSpace > track.sizeBytes * 3 + 16L * 1024 * 1024) {
            "源文件过大或本机空间不足，无法安全写回"
        }
        val original = File.createTempFile("yinyu-original-", ".$extension", context.cacheDir)
        val modified = File.createTempFile("yinyu-updated-", ".$extension", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(original).use(input::copyTo)
            } ?: throw IOException("无法读取本地源文件")
            if (track.sizeBytes > 0 && original.length() != track.sizeBytes)
                throw IOException("源文件大小已变化，请先重新扫描")
            val artwork = track.overrideArtworkUri?.let { selected ->
                context.contentResolver.openInputStream(Uri.parse(selected))?.use {
                    it.readNBytes(4 * 1024 * 1024 + 1)
                        .takeIf { bytes -> bytes.size <= 4 * 1024 * 1024 }
                } ?: throw IOException("无法读取所选封面")
            }
            AudioTagWriter.write(original, modified, extension,
                TagChanges(title, artist, album, artwork, lyrics))
            verifyModified(modified, title, artist, album)
            try {
                context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                    modified.inputStream().use { it.copyTo(output) }
                    output.flush()
                } ?: throw IOException("无法写入本地源文件")
                val expected = modified.inputStream().use(::sha256)
                val actual = context.contentResolver.openInputStream(uri)?.use(::sha256)
                    ?: throw IOException("无法校验写回后的本地文件")
                if (!expected.contentEquals(actual)) throw IOException("写回后的文件校验失败")
            } catch (error: Exception) {
                val restored = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                        original.inputStream().use { it.copyTo(output) }
                        output.flush()
                    } ?: throw IOException("无法恢复源文件")
                }.isSuccess
                throw IOException(if (restored) "写回失败，已恢复原文件" else
                    "写回失败且自动恢复未成功，请检查源文件", error)
            }
            dao.updateAfterSourceWrite(trackId, title, artist, album, modified.length())
        } finally {
            original.delete()
            modified.delete()
        }
    }

    suspend fun webDav(trackId: Long, title: String, artist: String, album: String,
        lyrics: String?): Unit = withContext(Dispatchers.IO) {
        val track = dao.trackById(trackId) ?: throw IOException("歌曲已不存在")
        val source = dao.sourceById(track.sourceId)
            ?.takeIf { it.kind == "webdav" } ?: throw IOException("不是 WebDAV 歌曲")
        val url = track.uri.toHttpUrlOrNull() ?: throw IOException("歌曲地址无效")
        val root = source.baseUrl?.toHttpUrlOrNull() ?: throw IOException("来源地址无效")
        require(url.scheme == root.scheme && url.host == root.host && url.port == root.port &&
            url.encodedPath.startsWith(root.encodedPath)) { "歌曲不在来源目录内" }
        require(track.sizeBytes in 1..512L * 1024 * 1024) { "暂只支持 512 MiB 以下的源文件写回" }
        val extension = url.pathSegments.lastOrNull()?.substringAfterLast('.', "").orEmpty()
        require(extension.lowercase() in setOf("mp3", "flac")) {
            "目前仅支持 MP3 和 FLAC 安全写回"
        }
        require(context.cacheDir.usableSpace > track.sizeBytes * 3 + 16L * 1024 * 1024) {
            "本机可用空间不足，无法安全写回"
        }
        val artwork = track.overrideArtworkUri?.let { uri ->
            context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                it.readNBytes(4 * 1024 * 1024 + 1).takeIf { bytes -> bytes.size <= 4 * 1024 * 1024 }
            } ?: throw IOException("无法读取所选封面")
        }
        val original = File.createTempFile("yinyu-original-", ".$extension", context.cacheDir)
        val modified = File.createTempFile("yinyu-updated-", ".$extension", context.cacheDir)
        val tempUrl = url.newBuilder().setPathSegment(url.pathSize - 1,
            ".${url.pathSegments.last()}.yinyu-${UUID.randomUUID()}.tmp").build()
        var remoteTempCreated = false
        try {
            val download = Request.Builder().url(url)
                .apply { track.etag?.let { header("If-Match", it) } }.get().build()
            client.newCall(download).execute().use { response ->
                if (response.code == 412) throw IOException("源文件已变化，请重新扫描后编辑")
                if (!response.isSuccessful) throw IOException("下载源文件失败：HTTP ${response.code}")
                val returnedEtag = response.header("ETag")
                if (track.etag != null && returnedEtag != null && track.etag != returnedEtag)
                    throw IOException("源文件已变化，请重新扫描后编辑")
                val input = response.body?.byteStream() ?: throw IOException("源文件没有内容")
                FileOutputStream(original).use { output -> input.copyTo(output) }
            }
            if (original.length() != track.sizeBytes) throw IOException("源文件大小已变化，请重新扫描")
            AudioTagWriter.write(original, modified, extension,
                TagChanges(title, artist, album, artwork, lyrics))
            verifyModified(modified, title, artist, album)
            val upload = Request.Builder().url(tempUrl)
                .put(modified.asRequestBody()).build()
            client.newCall(upload).execute().use { response ->
                if (!response.isSuccessful) throw IOException("上传临时文件失败：HTTP ${response.code}")
            }
            remoteTempCreated = true
            val check = Request.Builder().url(tempUrl).head().build()
            var checkedByHead = false
            client.newCall(check).execute().use { response ->
                val size = response.header("Content-Length")?.toLongOrNull()
                if (response.isSuccessful && size != null) {
                    if (size != modified.length()) throw IOException("WebDAV 临时文件大小不符")
                    checkedByHead = true
                }
            }
            if (!checkedByHead) {
                // Some WebDAV providers omit Content-Length on HEAD. Verify the staged upload by GET.
                val expected = modified.inputStream().use(::sha256)
                client.newCall(Request.Builder().url(tempUrl).get().build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("无法验证 WebDAV 临时文件")
                    val actual = response.body?.byteStream()?.use(::sha256)
                        ?: throw IOException("WebDAV 临时文件没有内容")
                    if (!expected.contentEquals(actual))
                        throw IOException("WebDAV 临时文件内容校验失败")
                }
            }
            // Detect an external edit immediately before replacing the original.
            val recheck = Request.Builder().url(url).header("Range", "bytes=0-0").get().build()
            client.newCall(recheck).execute().use { response ->
                if (!response.isSuccessful) throw IOException("无法复核源文件状态")
                val etag = response.header("ETag")
                if (track.etag != null && etag != null && track.etag != etag)
                    throw IOException("写回期间源文件被修改，已保留原文件")
                val size = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: response.header("Content-Length")?.toLongOrNull()
                if (size != null && size != track.sizeBytes)
                    throw IOException("写回期间源文件大小变化，已保留原文件")
            }
            val move = Request.Builder().url(tempUrl)
                .header("Destination", url.toString())
                .header("Overwrite", "T")
                .method("MOVE", null).build()
            client.newCall(move).execute().use { response ->
                if (!response.isSuccessful) throw IOException("替换源文件失败：HTTP ${response.code}")
            }
            remoteTempCreated = false
            cache.invalidate(track)
            dao.updateAfterSourceWrite(trackId, title, artist, album, modified.length())
        } finally {
            if (remoteTempCreated) runCatching {
                client.newCall(Request.Builder().url(tempUrl).delete().build()).execute().close()
            }
            original.delete()
            modified.delete()
        }
    }

    private fun verifyModified(file: File, title: String, artist: String, album: String) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val fields = listOf(MediaMetadataRetriever.METADATA_KEY_TITLE to title,
                MediaMetadataRetriever.METADATA_KEY_ARTIST to artist,
                MediaMetadataRetriever.METADATA_KEY_ALBUM to album)
            fields.forEach { (key, expected) ->
                if (expected.isNotBlank() && retriever.extractMetadata(key)?.trim() != expected)
                    throw IOException("新文件的元数据校验失败，未上传")
            }
        } finally { retriever.release() }
    }

    private fun sha256(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest()
    }
}
