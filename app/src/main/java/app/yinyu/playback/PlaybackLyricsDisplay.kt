package app.yinyu.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.exoplayer.ExoPlayer
import app.yinyu.LyricsLookup
import app.yinyu.LyricLine
import app.yinyu.YinYuApplication
import app.yinyu.parseLyrics
import app.yinyu.activeLyricIndex
import app.yinyu.core.data.EmbeddedLyricsReader
import app.yinyu.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer

/** Optional floating and notification lyrics, driven by the foreground playback service. */
internal class PlaybackLyricsDisplay(private val context: Context, private val player: ExoPlayer) {
    private val app = context.applicationContext as YinYuApplication
    private val dao = app.database.libraryDao()
    private val prefs = context.getSharedPreferences("ui-options", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val windows = context.getSystemService(WindowManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var overlay: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var songId: Long? = null
    private var lyrics: String? = null
    private var parsedLyrics: List<LyricLine> = emptyList()
    private var offsetMs = 0L
    private var title = ""
    private var libraryDurationMs = 0L
    private var lastDisplay = ""
    private var lastOptions: List<Boolean> = emptyList()
    private var lookupJob: Job? = null
    private var lastCacheCheckMs = 0L
    private val glasses = GlassesLink(context, ::onGlassesControl)

    private fun onGlassesControl(cmd: Char): String {
        if (player.currentMediaItem == null) return "empty"
        val ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED
        val idle = player.playbackState == androidx.media3.common.Player.STATE_IDLE
        when (cmd) {
            'T' -> {
                if (player.playWhenReady && !ended && !idle) {
                    player.pause()
                    return "paused"
                }
                if (ended) player.seekToDefaultPosition()
                if (idle) player.prepare()
                player.play()
                return "playing"
            }
            'N' -> {
                if (!player.hasNextMediaItem()) return "last"
                player.seekToNextMediaItem()
                return "next"
            }
            'P' -> {
                if (player.currentMediaItemIndex <= 0 || !player.hasPreviousMediaItem()) return "first"
                player.seekToPreviousMediaItem()
                return "previous"
            }
            else -> return "failed"
        }
    }

    init {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,
            "歌词显示", NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            while (true) {
                try { update() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { glasses.idle(); clear() }
                delay(if (glasses.connected) 125L else 500L)
            }
        }
    }

    private fun phoneEnabled() = prefs.getBoolean("desktop-lyrics", false) ||
        prefs.getBoolean("notification-lyrics", false) ||
        prefs.getBoolean("lockscreen-lyrics", false)

    private fun update() {
        val currentId = player.currentMediaItem?.mediaId?.toLongOrNull()
        glasses.enable(prefs.getBoolean("glasses-lyrics", false))
        val phone = phoneEnabled()
        if ((!phone && !glasses.connected) || currentId == null) {
            glasses.idle()
            songId = null
            lookupJob?.cancel()
            lookupJob = null
            if (lastDisplay.isNotBlank() || overlay != null) clear()
            return
        }
        if (songId != currentId) {
            if (lastDisplay.isNotBlank() || overlay != null) clear()
            songId = currentId
            libraryDurationMs = 0L
            lyrics = null
            parsedLyrics = emptyList()
            title = player.mediaMetadata.title?.toString().orEmpty()
            lastDisplay = ""
            lookupJob?.cancel()
            lookupJob = scope.launch {
                try { load(currentId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { Unit }
            }
        }
        if (lyrics == null && SystemClock.elapsedRealtime() - lastCacheCheckMs > 5_000) {
            lastCacheCheckMs = SystemClock.elapsedRealtime()
            scope.launch {
                val row = dao.trackById(currentId)
                val cached = row?.cachedLyrics
                if (songId == currentId && !cached.isNullOrBlank()) {
                    offsetMs = row?.lyricsOffsetMs ?: 0L
                    lyrics = cached
                    parsedLyrics = parseLyrics(cached, offsetMs)
                }
            }
        }
        val position = player.currentPosition.coerceAtLeast(0L)
        val active = activeLyricIndex(parsedLyrics, position)
        if (glasses.connected) {
            val timed = parsedLyrics.firstOrNull()?.timeMs != null
            val current = parsedLyrics.getOrNull(active)?.text.orEmpty()
            val next = if (timed) parsedLyrics.getOrNull(active + 1)?.text.orEmpty() else ""
            val phase = when {
                player.playbackState == androidx.media3.common.Player.STATE_ENDED -> "end"
                !player.playWhenReady -> "pause"
                !player.isPlaying -> "buffer"
                current.isNotBlank() -> "play"
                timed -> "intro"
                lookupJob?.isActive == true -> "loading"
                else -> "untimed"
            }
            val duration = player.duration.takeIf { it > 0L } ?: libraryDurationMs
            val progress = when {
                phase == "end" -> 1000
                duration <= 0L -> -1
                else -> (1000.0 * position / duration).toInt().coerceIn(0, 1000)
            }
            glasses.publish(phase, title, current, next, progress)
        }
        if (!phone) {
            if (lastDisplay.isNotBlank() || overlay != null) clear()
            return
        }
        val line = if (active >= 0) parsedLyrics.getOrNull(active)?.text else
            parsedLyrics.firstOrNull { it.timeMs == null }?.text
        val display = line?.takeIf(String::isNotBlank) ?: title
        if (!player.isPlaying || display.isBlank()) {
            if (lastDisplay.isNotBlank() || overlay != null) clear()
            return
        }
        val options = listOf(prefs.getBoolean("desktop-lyrics", false),
            prefs.getBoolean("notification-lyrics", false),
            prefs.getBoolean("lockscreen-lyrics", false),
            Settings.canDrawOverlays(context),
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        if (display != lastDisplay || options != lastOptions) {
            lastDisplay = display
            lastOptions = options
            showOverlay(display)
            showNotification(display)
        }
    }

    private suspend fun load(id: Long) {
        val row = dao.trackById(id) ?: return
        if (songId != id) return
        libraryDurationMs = row.durationMs
        title = row.overrideTitle ?: row.originalTitle
        offsetMs = row.lyricsOffsetMs
        val imported = row.overrideLyricsUri?.let { uri -> withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                it.readNBytes(512 * 1024 + 1).takeIf { bytes -> bytes.size <= 512 * 1024 }
                    ?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF")
            } }.getOrNull()
        } }
        val stored = imported ?: row.cachedLyrics
        if (!stored.isNullOrBlank()) {
            if (songId == id) {
                lyrics = stored
                parsedLyrics = parseLyrics(stored, offsetMs)
            }
            return
        }
        val found = try {
            if (row.sourceId.startsWith("webdav:"))
                app.webDavLibrary.readEmbeddedLyrics(id)
                    ?: app.webDavLibrary.readSidecarLyrics(id)
            else withContext(Dispatchers.IO) {
                if (row.sizeBytes <= 0) null else
                    context.contentResolver.openFileDescriptor(Uri.parse(row.uri), "r")?.use { fd ->
                        FileInputStream(fd.fileDescriptor).use { stream ->
                            val channel = stream.channel
                            EmbeddedLyricsReader(row.sizeBytes) { position, size ->
                                val buffer = ByteBuffer.allocate(size)
                                while (buffer.hasRemaining()) {
                                    if (channel.read(buffer, position + buffer.position()) <= 0)
                                        error("歌词数据不完整")
                                }
                                buffer.array()
                            }.read()
                        }
                    }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        val result = found ?: if (!phoneEnabled()) null else try {
            LyricsLookup().exact(Track(row.id, row.sourceId, row.uri, title,
                row.overrideArtist ?: row.originalArtist, row.overrideAlbum ?: row.originalAlbum,
                row.durationMs, row.mimeType, row.sizeBytes, row.favorite, row.pinned, ""))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (songId == id && !result.isNullOrBlank()) {
            lyrics = result
            parsedLyrics = parseLyrics(result, offsetMs)
            dao.setCachedLyrics(id, result)
        }
    }

    private fun showOverlay(line: String) {
        if (!prefs.getBoolean("desktop-lyrics", false) || !Settings.canDrawOverlays(context)) {
            removeOverlay(); return
        }
        if (overlay == null) {
            val view = TextView(context).apply {
                textSize = 18f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(20, 14, 20, 14)
                background = GradientDrawable().apply {
                    setColor(0xCC202020.toInt())
                    cornerRadius = 24f
                }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP; y = (96 * context.resources.displayMetrics.density).toInt() }
            try {
                windows.addView(view, params)
                overlay = view
                overlayParams = params
            } catch (_: Exception) { return }
        }
        overlay?.text = line
    }

    private fun wantsNotification() = prefs.getBoolean("notification-lyrics", false) ||
        prefs.getBoolean("lockscreen-lyrics", false)

    private fun showNotification(line: String) {
        if (!wantsNotification() || Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
            notifications.cancel(NOTIFICATION_ID)
            return
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(line)
            .setStyle(Notification.BigTextStyle().bigText(line))
            .setOnlyAlertOnce(true)
            .setVisibility(if (prefs.getBoolean("lockscreen-lyrics", false))
                Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
            .build()
        notifications.notify(NOTIFICATION_ID, notification)
    }

    private fun removeOverlay() {
        overlay?.let { runCatching { windows.removeView(it) } }
        overlay = null
        overlayParams = null
    }

    private fun clear() {
        lastDisplay = ""
        lastOptions = emptyList()
        removeOverlay()
        notifications.cancel(NOTIFICATION_ID)
    }

    fun release() {
        glasses.close()
        lookupJob?.cancel()
        scope.cancel()
        clear()
    }

    companion object {
        private const val CHANNEL = "yinyu-lyrics"
        private const val NOTIFICATION_ID = 1028
    }
}
