package app.yinyu

import android.content.Context
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import android.graphics.BitmapFactory
import android.net.Uri
import android.content.ContentUris
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.data.WebDavCredentialStore
import app.yinyu.core.data.EmbeddedLyricsReader
import app.yinyu.core.data.LocalMusicScanner
import app.yinyu.core.data.SourceEntity
import app.yinyu.core.data.WebDavDraft
import app.yinyu.core.data.WebDavDirectory
import app.yinyu.core.data.WebDavAddResult
import app.yinyu.core.data.WebDavScanProgress
import app.yinyu.core.data.WebDavLibrary
import kotlinx.coroutines.flow.Flow
import app.yinyu.core.model.Track
import app.yinyu.playback.PlaybackCache
import app.yinyu.playback.CacheStats
import app.yinyu.playback.PinDownloads
import app.yinyu.playback.PinTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.FileInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

internal data class LibrarySnapshot(val sources: List<SourceEntity>, val indexed: List<IndexedSong>) {
    val tracks = indexed.map(IndexedSong::track)
}

internal class LibraryViewModel(
    indexedSongs: Flow<List<IndexedSong>>,
    private val dao: LibraryDao,
    private val scanner: LocalMusicScanner,
    webDavProvider: () -> WebDavLibrary,
    private val playbackCache: PlaybackCache,
    pinDownloadsProvider: () -> PinDownloads,
    credentials: WebDavCredentialStore,
    private val context: Context,
) : ViewModel() {
    private val webDav by lazy(webDavProvider)
    private val pinDownloads by lazy(pinDownloadsProvider)
    private val localScanPrefs = context.getSharedPreferences("local-scan-state", Context.MODE_PRIVATE)
    private val lyricsLookup = LyricsLookup()
    private val sourceWriteback by lazy {
        SourceWriteback(context, dao, credentials, playbackCache)
    }
    private val artworkCache = object : LruCache<String, ByteArray>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val thumbnailCache = object : LruCache<String, ImageBitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    // Keep only the current display image. Full-resolution zoom images belong to the viewer.
    private var lastPlayerImage: Pair<String, ImageBitmap>? = null
    private val artworkDisk by lazy { ArtworkDiskCache(context) }
    private val artworkLocks = ConcurrentHashMap<String, Mutex>()
    private val missingArtwork = ConcurrentHashMap<String, Long>()
    private val artworkFetchSlots = Semaphore(2)
    private val thumbnailDecodeSlots = Semaphore(2)
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        override fun onLowMemory() = releaseArtworkMemory()
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                releaseArtworkMemory()
            }
        }
    }

    init { context.registerComponentCallbacks(memoryCallbacks) }

    private fun releaseArtworkMemory() {
        lastPlayerImage = null
        artworkCache.evictAll()
        thumbnailCache.evictAll()
    }

    override fun onCleared() {
        context.unregisterComponentCallbacks(memoryCallbacks)
        super.onCleared()
    }

    private fun artworkKey(track: Track) = listOf(track.cacheKey, track.sizeBytes,
        track.dateModifiedSeconds, track.artworkUri.orEmpty(), track.artworkVersion).joinToString("|")

    fun memoryArtworkThumbnail(track: Track): ImageBitmap? = thumbnailCache.get(artworkKey(track))

    fun memoryPlayerArtwork(track: Track): ImageBitmap? =
        lastPlayerImage?.takeIf { it.first == artworkKey(track) }?.second

    suspend fun playerArtwork(track: Track): ImageBitmap? {
        memoryPlayerArtwork(track)?.let { return it }
        val bytes = artwork(track) ?: return null
        return decodeArtwork(bytes, 1200)?.also { lastPlayerImage = artworkKey(track) to it }
    }

    private suspend fun cachedArtwork(track: Track): ByteArray? {
        val key = artworkKey(track)
        artworkCache.get(key)?.let { return it }
        val diskBytes = withContext(Dispatchers.IO) { artworkDisk.display(track) }
        if (diskBytes != null) {
            artworkCache.put(key, diskBytes)
            return diskBytes
        }
        return null
    }

    suspend fun artworkThumbnail(track: Track, cachedOnly: Boolean): ImageBitmap? {
        val key = artworkKey(track)
        thumbnailCache.get(key)?.let { return it }
        val bytes = (if (cachedOnly) cachedArtwork(track) else artwork(track)) ?: return null
        return thumbnailDecodeSlots.withPermit {
            thumbnailCache.get(key)?.let { return@withPermit it }
            val image = withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                var sample = 1
                while (bounds.outWidth / sample > 160 || bounds.outHeight / sample > 160) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })?.also { it.prepareToDraw() }?.asImageBitmap()
            }
            if (image != null) thumbnailCache.put(key, image)
            image
        }
    }

    suspend fun artwork(track: Track): ByteArray? {
        val key = artworkKey(track)
        cachedArtwork(track)?.let { return it }
        if (System.currentTimeMillis() - (missingArtwork[key] ?: 0L) < 10 * 60_000L) return null
        return artworkLocks.getOrPut(key) { Mutex() }.withLock {
            artworkCache.get(key)?.let { return@withLock it }
            withContext(Dispatchers.IO) { artworkDisk.display(track) }?.let {
                artworkCache.put(key, it)
                return@withLock it
            }
            val original = artworkFetchSlots.withPermit { fetchArtwork(track) }
            val display = original?.let { withContext(Dispatchers.IO) { artworkDisk.save(track, it) } }
            if (display == null) missingArtwork[key] = System.currentTimeMillis()
            else {
                missingArtwork.remove(key)
                artworkCache.put(key, display)
            }
            display
        }
    }

    suspend fun originalArtwork(track: Track): ByteArray? {
        withContext(Dispatchers.IO) { artworkDisk.original(track) }?.let { return it }
        val key = artworkKey(track)
        return artworkLocks.getOrPut(key) { Mutex() }.withLock {
            withContext(Dispatchers.IO) { artworkDisk.original(track) }?.let { return@withLock it }
            fetchArtwork(track)?.also {
                withContext(Dispatchers.IO) { artworkDisk.saveOriginal(track, it) }
            }
        }
    }

    private suspend fun fetchArtwork(track: Track): ByteArray? = try {
            if (track.artworkUri != null) withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(Uri.parse(track.artworkUri))?.use { input ->
                    input.readNBytes(4 * 1024 * 1024 + 1).takeIf { it.size <= 4 * 1024 * 1024 }
                }
            } else if (track.sourceId.startsWith("webdav:")) webDav.readArtwork(track.id)
            else withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    runCatching {
                        retriever.setDataSource(context, Uri.parse(track.uri))
                        retriever.embeddedPicture?.takeIf { it.size <= 4 * 1024 * 1024 }
                    }.getOrNull() ?: localSiblingArtwork(track)
                } finally { retriever.release() }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }

    suspend fun lyrics(track: Track): String? {
        val row = dao.trackById(track.id) ?: return null
        row.overrideLyricsUri?.let { uri ->
            val imported = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                    input.readNBytes(512 * 1024).toString(Charsets.UTF_8).removePrefix("\uFEFF")
                }
            }
            if (!imported.isNullOrBlank()) return imported
        }
        row.cachedLyrics?.takeIf(String::isNotBlank)?.let { return it }
        val embedded = try {
            if (track.sourceId.startsWith("webdav:")) webDav.readEmbeddedLyrics(track.id)
            else readLocalEmbeddedLyrics(track)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        if (!embedded.isNullOrBlank()) {
            dao.setCachedLyrics(track.id, embedded)
            return embedded
        }
        val sidecar = try {
            if (track.sourceId.startsWith("webdav:")) webDav.readSidecarLyrics(track.id)
            else withContext(Dispatchers.IO) { readLocalSidecarLyrics(track) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        if (!sidecar.isNullOrBlank()) {
            dao.setCachedLyrics(track.id, sidecar)
            return sidecar
        }
        val online = try { lyricsLookup.exact(track) } catch (_: Exception) { null }
        if (!online.isNullOrBlank()) dao.setCachedLyrics(track.id, online)
        return online
    }

    private suspend fun readLocalEmbeddedLyrics(track: Track): String? = withContext(Dispatchers.IO) {
        if (track.sizeBytes <= 0) return@withContext null
        context.contentResolver.openFileDescriptor(Uri.parse(track.uri), "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { stream ->
                val channel = stream.channel
                EmbeddedLyricsReader(track.sizeBytes) { position, size ->
                    val buffer = ByteBuffer.allocate(size)
                    while (buffer.hasRemaining()) {
                        val read = channel.read(buffer, position + buffer.position())
                        if (read <= 0) throw IOException("歌词数据不完整")
                    }
                    buffer.array()
                }.read()
            }
        }
    }

    /** Scoped storage may hide non-audio siblings; the manual document picker remains available. */
    private fun localSibling(track: Track, name: String): Uri? {
        val audio = Uri.parse(track.uri)
        val location = context.contentResolver.query(audio,
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: return null
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return context.contentResolver.query(collection,
            arrayOf(MediaStore.Files.FileColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
            arrayOf(location, name), null)?.use { cursor ->
            if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
        }
    }

    private fun readLocalSidecarLyrics(track: Track): String? {
        val displayName = context.contentResolver.query(Uri.parse(track.uri),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: return null
        val base = displayName.substringBeforeLast('.', "")
        if (base.isBlank()) return null
        val uri = localSibling(track, "$base.lrc") ?: return null
        val bytes = context.contentResolver.openInputStream(uri)?.use {
            it.readNBytes(512 * 1024 + 1).takeIf { data -> data.size <= 512 * 1024 }
        } ?: return null
        return when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16BE)
            else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }.takeIf(String::isNotBlank)
    }

    private fun localSiblingArtwork(track: Track): ByteArray? {
        for (name in listOf("cover.jpg", "folder.jpg", "front.jpg", "album.jpg")) {
            val uri = localSibling(track, name) ?: continue
            val bytes = context.contentResolver.openInputStream(uri)?.use {
                it.readNBytes(4 * 1024 * 1024 + 1)
                    .takeIf { data -> data.size <= 4 * 1024 * 1024 }
            }
            if (bytes != null) return bytes
        }
        return null
    }
    /** Null means the first Room result has not arrived. An empty library is a real snapshot. */
    val librarySnapshot: StateFlow<LibrarySnapshot?> = combine(
        dao.observeSources(), indexedSongs,
    ) { sources, indexed -> LibrarySnapshot(sources, indexed) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val tracks: StateFlow<List<Track>> = librarySnapshot
        .map { it?.tracks.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pinTasks: StateFlow<List<PinTask>> = flow { emitAll(pinDownloads.tasks) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _scanState = MutableStateFlow<String?>(null)
    val scanState: StateFlow<String?> = _scanState

    fun scanLocal(ignoreShortAudio: Boolean = false, onlyIfChanged: Boolean = false) {
        viewModelScope.launch {
            val signature = withContext(Dispatchers.IO) {
                runCatching {
                    "${MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL)}:" +
                        MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL)
                }.getOrNull()
            }
            if (onlyIfChanged && signature != null &&
                localScanPrefs.getString("signature", null) == signature &&
                localScanPrefs.getBoolean("ignore-short", false) == ignoreShortAudio) return@launch
            _scanState.value = "正在扫描本地音乐…"
            _scanState.value = try {
                val count = scanner.scan(if (ignoreShortAudio) 60_000 else 0)
                if (signature != null) localScanPrefs.edit()
                    .putString("signature", signature)
                    .putBoolean("ignore-short", ignoreShortAudio).apply()
                "已扫描 $count 首歌曲"
            } catch (error: Exception) {
                "扫描失败：${error.localizedMessage ?: "未知错误"}"
            }
        }
    }

    fun toggleFavorite(id: Long) = viewModelScope.launch { dao.toggleFavorite(id) }

    suspend fun editMetadata(id: Long, title: String, artist: String, album: String,
        syncToSource: Boolean): Result<Unit> = runCatching {
        val trimmedTitle = title.trim()
        val trimmedArtist = artist.trim()
        val trimmedAlbum = album.trim()
        dao.editTrack(id, trimmedTitle, trimmedArtist, trimmedAlbum)
        if (syncToSource) {
            val row = dao.trackById(id) ?: error("歌曲已不存在")
            if (!row.sourceId.startsWith("webdav:"))
                error("本地源文件写回需要系统授权，当前仅保存到 App")
            pinDownloads.cancel(id)
            val selectedLyrics = explicitLyrics(row.overrideLyricsUri)
            sourceWriteback.webDav(id, trimmedTitle, trimmedArtist, trimmedAlbum, selectedLyrics)
        }
    }

    fun writeLocalSource(id: Long, title: String, artist: String, album: String) =
        viewModelScope.launch {
            try {
                val track = tracks.value.firstOrNull { it.id == id }
                    ?: throw IOException("歌曲已不存在")
                val row = dao.trackById(id) ?: throw IOException("歌曲已不存在")
                sourceWriteback.local(id, title, artist, album,
                    explicitLyrics(row.overrideLyricsUri))
                _scanState.value = "已写回本地源文件：$title"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _scanState.value = "App 内修改已保存；本地源文件写回失败：${error.localizedMessage ?: "未知错误"}"
            }
        }

    fun setArtwork(id: Long, uri: String?) = viewModelScope.launch {
        dao.setArtworkUri(id, uri)
        artworkCache.evictAll()
        thumbnailCache.evictAll()
        missingArtwork.clear()
        withContext(Dispatchers.IO) { artworkDisk.invalidate(id) }
    }

    fun setLyricsFile(id: Long, uri: String?) = viewModelScope.launch { dao.setLyricsUri(id, uri) }

    private suspend fun explicitLyrics(uri: String?): String? = withContext(Dispatchers.IO) {
        uri?.let { context.contentResolver.openInputStream(Uri.parse(it))?.use { input ->
            input.readNBytes(512 * 1024 + 1).takeIf { bytes -> bytes.size <= 512 * 1024 }
                ?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF")
        } }
    }
    fun setLyricsOffset(id: Long, offsetMs: Long) = viewModelScope.launch {
        dao.setLyricsOffset(id, offsetMs.coerceIn(-30_000, 30_000))
    }

    suspend fun searchLyrics(query: String): Set<Long> = if (query.isBlank()) emptySet()
        else dao.searchCachedLyrics(query).toSet()

    suspend fun searchOnlineLyrics(query: String): Result<List<LyricsCandidate>> =
        runCatching { lyricsLookup.search(query) }

    fun chooseOnlineLyrics(id: Long, text: String) = viewModelScope.launch {
        val uri = withContext(Dispatchers.IO) {
            File(context.filesDir, "lyrics").apply { mkdirs() }
                .resolve("$id.lrc").apply { writeText(text, Charsets.UTF_8) }
                .let(Uri::fromFile).toString()
        }
        dao.setLyricsUri(id, uri)
    }

    fun togglePinned(id: Long) = viewModelScope.launch {
        val track = dao.trackById(id) ?: return@launch
        try {
            if (track.pinned) {
                playbackCache.unpin(id)
                _scanState.value = "已取消固定缓存：${track.originalTitle}"
            } else if (pinTasks.value.any { it.trackId == id && it.active }) {
                val key = pinDownloads.cancel(id)
                if (dao.trackById(id)?.pinned == true) playbackCache.unpin(id)
                else if (key != null) playbackCache.discardPartial(key)
                _scanState.value = "已取消下载：${track.originalTitle}"
            } else {
                pinDownloads.enqueue(track)
                _scanState.value = "已加入固定缓存下载队列：${track.originalTitle}"
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _scanState.value = "固定缓存失败：${error.localizedMessage ?: "未知错误"}"
        }
    }

    fun clearPinDownload(trackId: Long) = viewModelScope.launch {
        try {
            val key = pinDownloads.cancel(trackId)
            if (key != null) playbackCache.discardPartial(key)
            _scanState.value = "已清除固定下载任务"
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _scanState.value = "清除下载任务失败：${error.localizedMessage ?: "未知错误"}"
        }
    }

    suspend fun addWebDav(
        draft: WebDavDraft,
        onProgress: (WebDavScanProgress) -> Unit,
    ): Result<WebDavAddResult> = try {
        val result = webDav.add(draft) { progress ->
            _scanState.value = progress.asStatus()
            onProgress(progress)
        }
        val summary = if (result.pending)
            "已添加 ${draft.name}；扫描中断，已暂存 ${result.count} 首，点扫描继续"
        else "已添加 ${draft.name}，扫描到 ${result.count} 首歌曲"
        _scanState.value = summary
        Result.success(result)
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    suspend fun browseWebDav(draft: WebDavDraft, directoryUrl: String?,
        existingSourceId: String? = null): Result<List<WebDavDirectory>> =
        try {
            Result.success(webDav.browse(draft, directoryUrl, existingSourceId))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }

    suspend fun updateWebDav(sourceId: String, draft: WebDavDraft): Result<WebDavAddResult> = try {
        val result = webDav.update(sourceId, draft)
        _scanState.value = if (result.pending) "来源已更新；扫描未完成，点扫描继续"
            else "已更新 ${draft.name}，共 ${result.count} 首歌曲"
        Result.success(result)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    suspend fun removeWebDav(sourceId: String): Result<Unit> = try {
        val name = dao.sourceById(sourceId)?.name ?: "WebDAV 来源"
        val trackIds = dao.tracksForSource(sourceId).map { it.id }
        pinDownloads.cancelSource(sourceId, trackIds)
        webDav.remove(sourceId)
        try {
            playbackCache.removeSource(sourceId)
            withContext(Dispatchers.IO) { trackIds.forEach(artworkDisk::invalidate) }
            _scanState.value = "已移除 $name"
        } catch (error: Exception) {
            _scanState.value = "已移除 $name；缓存清理失败：${error.localizedMessage ?: "未知错误"}"
        }
        Result.success(Unit)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    fun scanWebDav() {
        viewModelScope.launch {
            _scanState.value = "正在扫描 WebDAV…"
            val results = webDav.rescanAll { progress -> _scanState.value = progress.asStatus() }
            val summary = if (results.isEmpty()) "尚未添加 WebDAV 来源" else
                results.entries.joinToString("；") { (name, result) ->
                    result.fold(
                        onSuccess = { "$name：${it.count} 首（${if (it.incremental) "增量同步" else "完整扫描"}）" },
                        onFailure = { "$name：${it.localizedMessage ?: "扫描失败"}" },
                    )
                }
            _scanState.value = summary
            try {
                pinDownloads.cancelStale(dao)
                playbackCache.prune()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _scanState.value = "$summary；缓存清理失败：${error.localizedMessage ?: "未知错误"}"
            }
        }
    }

    fun loadMetadataOnTap(trackId: Long) = viewModelScope.launch {
        try {
            webDav.enrichTrack(trackId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _scanState.value = "该歌曲元数据读取失败：${error.localizedMessage ?: "未知错误"}；再次点击可重试"
        }
    }

    suspend fun songDetails(track: Track): SongDetails = withContext(Dispatchers.IO) {
        val row = dao.trackById(track.id)
        val source = dao.sourceById(track.sourceId)?.name ?: "本地音乐"
        var albumArtist = row?.originalAlbumArtist.orEmpty()
        var bitrate: Long? = null
        var sampleRate: Int? = null
        var bitDepth: Int? = null
        var codecMime: String? = null
        var path = Uri.parse(track.uri).path ?: track.uri
        if (track.sourceId.startsWith("webdav:")) {
            runCatching { webDav.readDetailsMetadata(track.id) }.getOrNull()?.let {
                albumArtist = it.albumArtist ?: albumArtist
                bitrate = it.bitrate
                sampleRate = it.sampleRate
                bitDepth = it.bitDepth
                codecMime = it.codecMime
            }
        } else {
            val uri = Uri.parse(track.uri)
            runCatching {
                context.contentResolver.query(uri, arrayOf(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val folder = cursor.getString(0).orEmpty()
                        val name = cursor.getString(1).orEmpty()
                        if (name.isNotBlank()) path = "$folder$name"
                    }
                }
            }
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    albumArtist = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: albumArtist
                    bitrate = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    sampleRate = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                    bitDepth = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()
                } finally { retriever.release() }
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, uri, null)
                    for (index in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(index)
                        val mime = format.getString(MediaFormat.KEY_MIME)
                        if (mime?.startsWith("audio/") == true) {
                            codecMime = mime
                            if (sampleRate == null && format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            break
                        }
                    }
                } finally { extractor.release() }
            }
        }
        SongDetails.from(track, albumArtist, source, path, bitrate, sampleRate, bitDepth, codecMime)
    }

    suspend fun cacheStats(): Result<CacheStats> = try {
        Result.success(playbackCache.stats())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    suspend fun clearNormalCache(): Result<CacheStats> = try {
        Result.success(playbackCache.clearNormal())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    suspend fun setCacheLimits(normalBytes: Long, fixedBytes: Long): Result<CacheStats> = try {
        Result.success(playbackCache.setLimits(normalBytes, fixedBytes))
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private fun WebDavScanProgress.asStatus(): String {
        val folder = directoryUrl.trimEnd('/').substringAfterLast('/')
        return "$sourceName：已扫 $completedDirectories 个目录，待扫 $pendingDirectories 个，发现 $foundTracks 首；当前 $folder"
    }

    companion object {
        fun factory(app: YinYuApplication): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LibraryViewModel(app.indexedSongs, app.database.libraryDao(), app.scanner, { app.webDavLibrary },
                    app.playbackCache, { app.pinDownloads }, app.webDavCredentials,
                    app.applicationContext) as T
        }
    }
}
