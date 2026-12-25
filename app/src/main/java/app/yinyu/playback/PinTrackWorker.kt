package app.yinyu.playback

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.yinyu.MainActivity
import app.yinyu.YinYuApplication
import app.yinyu.core.data.playbackCacheKey
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** A foreground WorkManager task that can resume cached byte ranges after process death. */
class PinTrackWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notificationId = 1 + (id.hashCode() and 0x3fffffff)

    override suspend fun doWork(): Result {
        val trackId = inputData.getLong(PinDownloads.TRACK_ID, -1L)
        val cacheKey = inputData.getString(PinDownloads.CACHE_KEY)
        if (trackId <= 0 || cacheKey == null) return failed("下载任务参数无效")
        val app = applicationContext as YinYuApplication
        val track = app.database.libraryDao().trackById(trackId) ?: return failed("歌曲已不存在")
        if (track.playbackCacheKey() != cacheKey) return failed("歌曲文件已变化，请重新固定")
        if (track.pinned) return Result.success()

        val title = track.overrideTitle ?: track.originalTitle
        var lastUpdate = 0L
        return try {
            notifications.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "固定缓存下载", NotificationManager.IMPORTANCE_LOW))
            setForeground(ForegroundInfo(notificationId, notification(title, 0, 0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            setProgressAsync(workDataOf(PinDownloads.CACHED_BYTES to 0L,
                PinDownloads.TOTAL_BYTES to track.sizeBytes))
            app.playbackCache.pin(trackId) { cached, total ->
                val now = System.currentTimeMillis()
                if (now - lastUpdate >= 500 || cached >= total) {
                    lastUpdate = now
                    setProgressAsync(workDataOf(PinDownloads.CACHED_BYTES to cached,
                        PinDownloads.TOTAL_BYTES to total))
                    if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                            applicationContext, Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED) {
                        notifications.notify(notificationId, notification(title, cached, total))
                    }
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            if (runAttemptCount < 3) Result.retry()
            else failed(error.localizedMessage ?: "网络或缓存读取失败")
        } catch (error: Exception) {
            failed(error.localizedMessage ?: "固定缓存失败")
        }
    }

    private fun failed(message: String): Result =
        Result.failure(workDataOf(PinDownloads.ERROR to message))

    private fun notification(title: String, cached: Long, total: Long) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("正在固定：$title")
            .setContentText(if (total > 0) "${cached.coerceAtMost(total) * 100 / total}%" else "准备下载…")
            .setProgress(100, if (total > 0) (cached.coerceAtMost(total) * 100 / total).toInt() else 0,
                total <= 0)
            .setContentIntent(PendingIntent.getActivity(applicationContext, notificationId,
                Intent(applicationContext, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "fixed-cache-downloads"
    }
}
