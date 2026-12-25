package app.yinyu.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.data.TrackEntity
import app.yinyu.core.data.WebDavCredentialStore
import app.yinyu.core.data.WebDavPlaybackHttp
import app.yinyu.core.data.playbackCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.TreeSet

data class CacheStats(
    val normalBytes: Long,
    val fixedBytes: Long,
    val fixedTrackCount: Int,
    val normalLimitBytes: Long,
    val fixedLimitBytes: Long,
)

/** One cache owner for the app process. Fixed files persist until the user removes them. */
@OptIn(UnstableApi::class)
class PlaybackCache(
    private val context: Context,
    private val dao: LibraryDao,
    private val credentials: WebDavCredentialStore,
) {
    private val mutex = Mutex()
    private val downloads by lazy { PinDownloads(context) }
    private val settings by lazy { context.getSharedPreferences("playback-cache", Context.MODE_PRIVATE) }
    private val normalEvictor by lazy {
        AdjustableLruCacheEvictor(settings.getLong("normal-limit", DEFAULT_NORMAL_LIMIT_BYTES))
    }
    private val databaseProvider by lazy { StandaloneDatabaseProvider(context) }
    private val normalCache by lazy {
        SimpleCache(
            context.cacheDir.resolve("webdav-stream"),
            normalEvictor,
            databaseProvider,
        )
    }
    private val fixedCache by lazy {
        SimpleCache(context.noBackupFilesDir.resolve("webdav-fixed"), NoOpCacheEvictor(), databaseProvider)
    }
    private val upstream by lazy {
        OkHttpDataSource.Factory(WebDavPlaybackHttp(dao, credentials).client())
    }
    private val normalFactory by lazy { cacheFactory(normalCache) }
    private val fixedPlaybackFactory by lazy {
        CacheDataSource.Factory()
            .setCache(fixedCache)
            .setUpstreamDataSourceFactory(normalFactory)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
    private val fixedDownloadFactory by lazy {
        CacheDataSource.Factory()
            .setCache(fixedCache)
            .setUpstreamDataSourceFactory(normalFactory)
    }

    fun dataSourceFactory(): DataSource.Factory = DefaultDataSource.Factory(
        context,
        DataSource.Factory { SelectingHttpSource(normalFactory, fixedPlaybackFactory, dao) },
    )

    suspend fun pin(trackId: Long, onProgress: (Long, Long) -> Unit) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val track = dao.trackById(trackId) ?: throw IllegalStateException("歌曲已不存在")
            if (!track.sourceId.startsWith("webdav:")) throw IllegalStateException("本地歌曲无需固定缓存")
            if (track.pinned) return@withContext
            if (track.sizeBytes <= 0) throw IllegalStateException("无法获取文件大小，暂不能固定缓存")
            val fixedLimit = settings.getLong("fixed-limit", DEFAULT_FIXED_LIMIT_BYTES)
            if (track.sizeBytes > fixedLimit) throw IllegalStateException("歌曲超过固定缓存上限")
            pruneFixedCache()
            val key = track.playbackCacheKey()
            val alreadyCached = fixedCache.getCachedBytes(key, 0, track.sizeBytes)
            val needed = track.sizeBytes - alreadyCached
            if (needed > fixedLimit - fixedCache.cacheSpace) {
                throw IllegalStateException("固定缓存空间不足，请调高上限或取消其他歌曲的固定")
            }
            val spec = DataSpec.Builder()
                .setUri(track.uri)
                .setKey(key)
                .setLength(track.sizeBytes)
                .build()
            val writer = CacheWriter(
                fixedDownloadFactory.createDataSourceForDownloading(),
                spec,
                null,
                CacheWriter.ProgressListener { _, cached, _ ->
                    onProgress(cached, track.sizeBytes)
                },
            )
            val cancellationWatcher = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    writer.cancel()
                }
            }
            try {
                writer.cache()
                if (fixedCache.getCachedBytes(key, 0, track.sizeBytes) != track.sizeBytes) {
                    throw IOException("固定缓存未下载完整")
                }
                if (dao.trackById(track.id)?.playbackCacheKey() != key) {
                    throw IllegalStateException("歌曲在下载期间发生变化，请重试")
                }
                dao.setPinned(track.id, true)
            } finally {
                cancellationWatcher.cancel()
            }
        }
    }

    suspend fun unpin(trackId: Long) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val track = dao.trackById(trackId) ?: return@withContext
            dao.setPinned(trackId, false)
            fixedCache.removeResource(track.playbackCacheKey())
        }
    }

    suspend fun discardPartial(cacheKey: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (dao.pinnedTracks().none { it.playbackCacheKey() == cacheKey }) {
                fixedCache.removeResource(cacheKey)
            }
        }
    }

    suspend fun prune() = mutex.withLock { withContext(Dispatchers.IO) { pruneFixedCache() } }

    suspend fun stats(): CacheStats = withContext(Dispatchers.IO) { currentStats() }

    suspend fun clearNormal(): CacheStats = mutex.withLock {
        withContext(Dispatchers.IO) {
            normalCache.keys.toList().forEach(normalCache::removeResource)
            currentStats()
        }
    }

    suspend fun setLimits(normalBytes: Long, fixedBytes: Long): CacheStats = mutex.withLock {
        withContext(Dispatchers.IO) {
            require(normalBytes in LIMIT_OPTIONS && fixedBytes in LIMIT_OPTIONS) { "请选择有效的缓存上限" }
            pruneFixedCache()
            if (fixedBytes < fixedCache.cacheSpace) {
                throw IOException("现有固定歌曲超过所选上限，请先取消部分歌曲的固定")
            }
            if (!settings.edit()
                    .putLong("normal-limit", normalBytes)
                    .putLong("fixed-limit", fixedBytes)
                    .commit()) throw IOException("保存缓存设置失败")
            normalEvictor.setLimit(normalCache, normalBytes)
            currentStats()
        }
    }

    private suspend fun currentStats(): CacheStats = CacheStats(
        normalBytes = normalCache.cacheSpace,
        fixedBytes = fixedCache.cacheSpace,
        fixedTrackCount = dao.pinnedTracks().size,
        normalLimitBytes = settings.getLong("normal-limit", DEFAULT_NORMAL_LIMIT_BYTES),
        fixedLimitBytes = settings.getLong("fixed-limit", DEFAULT_FIXED_LIMIT_BYTES),
    )

    suspend fun removeSource(sourceId: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val prefix = "$sourceId|"
            normalCache.keys.filter { it.startsWith(prefix) }.forEach(normalCache::removeResource)
            fixedCache.keys.filter { it.startsWith(prefix) }.forEach(fixedCache::removeResource)
        }
    }

    suspend fun invalidate(track: TrackEntity) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val key = track.playbackCacheKey()
            normalCache.removeResource(key)
            fixedCache.removeResource(key)
        }
    }

    private suspend fun pruneFixedCache() {
        val valid = HashSet(downloads.retainedCacheKeys(dao))
        for (track in dao.pinnedTracks()) {
            val key = track.playbackCacheKey()
            if (track.sizeBytes > 0 && fixedCache.getCachedBytes(key, 0, track.sizeBytes) == track.sizeBytes) {
                valid += key
            } else {
                dao.setPinned(track.id, false)
            }
        }
        for (key in fixedCache.keys) {
            if (key !in valid) fixedCache.removeResource(key)
        }
    }

    private fun cacheFactory(cache: SimpleCache): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private class SelectingHttpSource(
        private val normal: CacheDataSource.Factory,
        private val fixed: CacheDataSource.Factory,
        private val dao: LibraryDao,
    ) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var delegate: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            delegate?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val isFixed = dataSpec.key?.let { key ->
                runBlocking { dao.pinnedTracks().any { it.playbackCacheKey() == key } }
            } ?: false
            val source = (if (isFixed) fixed else normal).createDataSource()
            listeners.forEach(source::addTransferListener)
            delegate = source
            val openedLength = source.open(dataSpec)
            if (openedLength != C.LENGTH_UNSET.toLong()) return openedLength
            // Some WebDAV servers omit Content-Length even though PROPFIND supplied the file size.
            // FLAC needs a known stream length to expose seeking when it has no seek table.
            val knownSize = runBlocking { dao.knownSizeForUri(dataSpec.uri.toString()) }
                ?: return openedLength
            return (knownSize - dataSpec.position).takeIf { it >= 0 } ?: openedLength
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            requireNotNull(delegate).read(buffer, offset, length)

        override fun getUri(): Uri? = delegate?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            delegate?.responseHeaders ?: emptyMap()

        override fun close() {
            delegate?.close()
            delegate = null
        }
    }

    companion object {
        const val DEFAULT_NORMAL_LIMIT_BYTES = 1L shl 30
        const val DEFAULT_FIXED_LIMIT_BYTES = 1L shl 30
        val LIMIT_OPTIONS = listOf(256L, 512L, 1024L, 2048L, 4096L).map { it shl 20 }
    }
}

/** LRU eviction with an adjustable cap; cache callbacks and changes share SimpleCache's lock. */
@OptIn(UnstableApi::class)
private class AdjustableLruCacheEvictor(initialLimit: Long) : CacheEvictor {
    private var limit = initialLimit
    private var cachedBytes = 0L
    private val spans = TreeSet<CacheSpan> { left, right ->
        compareValues(left.lastTouchTimestamp, right.lastTouchTimestamp)
            .takeIf { it != 0 } ?: left.compareTo(right)
    }

    fun setLimit(cache: Cache, bytes: Long) = synchronized(cache) {
        limit = bytes
        trim(cache, 0)
    }

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) trim(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spans.add(span)
        cachedBytes += span.length
        trim(cache, 0)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        spans.remove(span)
        cachedBytes -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    private fun trim(cache: Cache, incomingBytes: Long) {
        while (cachedBytes + incomingBytes > limit && spans.isNotEmpty()) {
            cache.removeSpan(spans.first())
        }
    }
}
