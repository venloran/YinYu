package app.yinyu.playback

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.data.TrackEntity
import app.yinyu.core.data.playbackCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class PinTask(
    val trackId: Long,
    val state: WorkInfo.State,
    val cachedBytes: Long,
    val totalBytes: Long,
    val error: String?,
) {
    val active: Boolean get() = state == WorkInfo.State.ENQUEUED ||
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.BLOCKED

    val status: String get() = when (state) {
        WorkInfo.State.RUNNING -> if (totalBytes > 0)
            "下载中 ${cachedBytes.coerceAtMost(totalBytes) * 100 / totalBytes}%" else "下载中"
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "等待下载"
        WorkInfo.State.FAILED -> "下载失败"
        else -> ""
    }
}

/** WorkManager owns the durable queue; request IDs select the latest task for each song. */
class PinDownloads(context: Context) {
    private val workManager = WorkManager.getInstance(context)
    private val preferences = context.getSharedPreferences("pin-downloads", Context.MODE_PRIVATE)
    private val actions = Mutex()

    val tasks: Flow<List<PinTask>> = workManager.getWorkInfosByTagFlow(TAG).map { infos ->
        infos.mapNotNull { info ->
            val trackId = trackId(info)
            if (trackId <= 0 || preferences.getString(requestKey(trackId), null) != info.id.toString()) {
                return@mapNotNull null
            }
            if (info.state !in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING,
                    WorkInfo.State.BLOCKED, WorkInfo.State.FAILED)) return@mapNotNull null
            PinTask(
                trackId = trackId,
                state = info.state,
                cachedBytes = info.progress.getLong(CACHED_BYTES, 0L),
                totalBytes = info.progress.getLong(TOTAL_BYTES, 0L),
                error = info.outputData.getString(ERROR),
            )
        }
    }

    suspend fun enqueue(track: TrackEntity) = actions.withLock { withContext(Dispatchers.IO) {
        val request = OneTimeWorkRequestBuilder<PinTrackWorker>()
            .setInputData(workDataOf(TRACK_ID to track.id, CACHE_KEY to track.playbackCacheKey()))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG)
            .addTag(trackTag(track.id))
            .addTag(sourceTag(track.sourceId))
            .build()
        check(preferences.edit()
            .putString(requestKey(track.id), request.id.toString())
            .putString(cacheKeyKey(track.id), track.playbackCacheKey())
            .commit()) {
            "无法保存下载任务"
        }
        try {
            workManager.enqueueUniqueWork(workName(track.id), ExistingWorkPolicy.REPLACE, request)
                .result.get()
        } catch (error: Exception) {
            preferences.edit().remove(requestKey(track.id)).remove(cacheKeyKey(track.id)).commit()
            throw error
        }
    } }

    suspend fun cancel(trackId: Long): String? = actions.withLock { withContext(Dispatchers.IO) {
        val requestId = preferences.getString(requestKey(trackId), null)
        val key = if (requestId == null) null else preferences.getString(cacheKeyKey(trackId), null)
        workManager.cancelUniqueWork(workName(trackId)).result.get()
        preferences.edit().remove(requestKey(trackId)).remove(cacheKeyKey(trackId)).commit()
        key
    } }

    suspend fun cancelSource(sourceId: String, trackIds: List<Long>) = actions.withLock { withContext(Dispatchers.IO) {
        workManager.cancelAllWorkByTag(sourceTag(sourceId)).result.get()
        val editor = preferences.edit()
        trackIds.forEach { editor.remove(requestKey(it)).remove(cacheKeyKey(it)) }
        editor.commit()
    } }

    suspend fun cancelStale(dao: LibraryDao) = actions.withLock { withContext(Dispatchers.IO) {
        val editor = preferences.edit()
        for (info in workManager.getWorkInfosByTag(TAG).get()) {
            val trackId = trackId(info)
            if (trackId <= 0 || preferences.getString(requestKey(trackId), null) != info.id.toString()) continue
            val track = dao.trackById(trackId)
            if (track == null || track.playbackCacheKey() != preferences.getString(cacheKeyKey(trackId), null)) {
                workManager.cancelWorkById(info.id).result.get()
                editor.remove(requestKey(trackId)).remove(cacheKeyKey(trackId))
            }
        }
        editor.commit()
    } }

    suspend fun retainedCacheKeys(dao: LibraryDao): Set<String> = withContext(Dispatchers.IO) {
        val keys = HashSet<String>()
        for (info in workManager.getWorkInfosByTag(TAG).get()) {
            if (info.state !in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING,
                    WorkInfo.State.BLOCKED, WorkInfo.State.FAILED)) continue
            val trackId = trackId(info)
            if (trackId <= 0 || preferences.getString(requestKey(trackId), null) != info.id.toString()) continue
            val key = preferences.getString(cacheKeyKey(trackId), null) ?: continue
            if (dao.trackById(trackId)?.playbackCacheKey() == key) keys += key
        }
        keys
    }

    private fun trackId(info: WorkInfo): Long = info.tags.firstOrNull { it.startsWith("track:") }
        ?.removePrefix("track:")?.toLongOrNull() ?: -1L

    companion object {
        const val TAG = "fixed-cache-download"
        const val TRACK_ID = "track-id"
        const val CACHE_KEY = "cache-key"
        const val CACHED_BYTES = "cached-bytes"
        const val TOTAL_BYTES = "total-bytes"
        const val ERROR = "error"
        private fun requestKey(trackId: Long) = "request-$trackId"
        private fun cacheKeyKey(trackId: Long) = "cache-key-$trackId"
        private fun workName(trackId: Long) = "fixed-cache-$trackId"
        private fun trackTag(trackId: Long) = "track:$trackId"
        private fun sourceTag(sourceId: String) = "fixed-source-$sourceId"
    }
}
