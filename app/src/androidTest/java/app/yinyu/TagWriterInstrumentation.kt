package app.yinyu

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.content.Context
import android.content.ContextWrapper
import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yinyu.playback.PlaybackService
import app.yinyu.core.model.Track
import app.yinyu.core.data.playbackCacheKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Binary regression check that never touches the user's music library. */
class TagWriterInstrumentation : Instrumentation() {
    private var lyricsLayoutOnly = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        lyricsLayoutOnly = arguments?.getString("check") == "lyricsLayout"
        start()
    }

    override fun onStart() {
        val report = Bundle()
        try {
            if (lyricsLayoutOnly) {
                checkLyricsParsing()
                checkLyricsLayout()
                report.putString("result", "Lyric parsing, second row, tap, seek, translation and end padding passed")
                finish(0, report)
                return
            }
            val folder = targetContext.cacheDir.resolve("tag-writer-check")
            folder.mkdirs()
            val image = ByteArrayOutputStream().also {
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }.toByteArray()
            checkMp3(folder, image)
            checkFlac(folder, image)
            checkMalformedFile(folder)
            checkLyricsParsing()
            checkPinyinSearch()
            checkArtworkPersistence(image)
            checkWritebackCapabilities()
            checkRollingQueue()
            checkServiceQueue()
            checkCoverGestures()
            report.putString("result", "Tag, lyric, search, artwork, queue, and cover gesture checks passed")
            finish(0, report)
        } catch (error: Throwable) {
            report.putString("error", error.stackTraceToString())
            finish(-1, report)
        }
    }

    private fun checkMp3(folder: File, image: ByteArray) {
        val original = folder.resolve("original.mp3")
        val output = folder.resolve("updated.mp3")
        val extra = "TXXX".toByteArray() + byteArrayOf(0, 0, 0, 2, 0, 0, 0, 65)
        val audio = byteArrayOf(-1, -5, -112, 100, 12, 34, 56)
        val header = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, extra.size.toByte())
        original.writeBytes(header + extra + audio)
        AudioTagWriter.write(original, output, "mp3", TagChanges("New Title", "New Artist",
            "New Album", image, "[00:01.00] Hello"))
        val bytes = output.readBytes()
        check(bytes.copyOfRange(0, 3).contentEquals("ID3".toByteArray()))
        check(bytes.toString(Charsets.ISO_8859_1).contains("TXXX"))
        check(bytes.toString(Charsets.ISO_8859_1).contains("TIT2"))
        check(bytes.toString(Charsets.ISO_8859_1).contains("APIC"))
        check(bytes.takeLast(audio.size).toByteArray().contentEquals(audio))
        check(original.readBytes().contentEquals(header + extra + audio))
        original.delete(); output.delete()
    }

    private fun checkFlac(folder: File, image: ByteArray) {
        val original = folder.resolve("original.flac")
        val output = folder.resolve("updated.flac")
        val comments = ByteArrayOutputStream().apply {
            writeLe32(this, 4); write("Test".toByteArray())
            writeLe32(this, 1)
            val value = "GENRE=Rock".toByteArray()
            writeLe32(this, value.size); write(value)
        }.toByteArray()
        val audio = byteArrayOf(-1, -8, 12, 34, 56, 78)
        original.writeBytes("fLaC".toByteArray() + byteArrayOf(0, 0, 0, 34) +
            ByteArray(34) + byteArrayOf(-124, 0, 0, comments.size.toByte()) + comments + audio)
        val before = original.readBytes()
        AudioTagWriter.write(original, output, "flac", TagChanges("New Title", "New Artist",
            "New Album", image, "[00:01.00] Hello"))
        val bytes = output.readBytes()
        check(bytes.toString(Charsets.UTF_8).contains("GENRE=Rock"))
        check(bytes.toString(Charsets.UTF_8).contains("TITLE=New Title"))
        check(bytes.takeLast(audio.size).toByteArray().contentEquals(audio))
        check(original.readBytes().contentEquals(before))
        original.delete(); output.delete()
    }

    private fun writeLe32(output: ByteArrayOutputStream, number: Int) {
        output.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(number).array())
    }

    private fun checkMalformedFile(folder: File) {
        val original = folder.resolve("invalid.flac")
        val output = folder.resolve("invalid-output.flac")
        original.writeBytes("not-a-flac".toByteArray())
        val before = original.readBytes()
        check(runCatching { AudioTagWriter.write(original, output, "flac",
            TagChanges("A", "B", "C", null, null)) }.isFailure)
        check(original.readBytes().contentEquals(before))
        original.delete(); output.delete()
    }

    private fun checkLyricsParsing() {
        val lines = parseLyrics("[00:01.00]原文\n[00:01.00]Translation\n[00:02.00]<00:02.00>A<00:02.50>B")
        check(lines.size == 2)
        check(lines[0].timeMs == 1_000L && lines[0].translation == "Translation")
        check(lines[1].segments.size == 2)
        check(activeLyricIndex(emptyList(), 0) == -1)
        check(activeLyricIndex(parseLyrics("无时间戳"), 2_000) == -1)
        check(activeLyricIndex(lines, 999) == -1)
        check(activeLyricIndex(lines, 1_000) == 0)
        check(activeLyricIndex(lines, 1_999) == 0)
        check(activeLyricIndex(lines, 2_000) == 1)
        check(activeLyricIndex(lines, Long.MAX_VALUE) == 1)
        check(activeLyricIndex(listOf(lines[0], lines[0], lines[1]), 1_000) == 1)
        val inline = parseLyrics("[00:13.00]And all the fears you hold so dear 那些你深埋心底的恐惧")
        check(inline.single().text == "And all the fears you hold so dear")
        check(inline.single().translation == "那些你深埋心底的恐惧")
    }

    private fun checkLyricsLayout() {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val rows = List(12) { index ->
            LyricLine(index * 1000L, if (index == 4) "Long test row ".repeat(5) else "Row $index",
                if (index == 4 || index == 5) "测试译文 $index" else null)
        }
        val state = LazyListState()
        val active = mutableIntStateOf(0)
        val mode = mutableStateOf("both")
        val lines = mutableStateOf(rows)
        fun assertSlot(index: Int) {
            var layout = ""
            repeat(100) {
                var ready = false
                runOnMainSync {
                    val visible = state.layoutInfo.visibleItemsInfo.filter { it.offset + it.size > 0 }
                    layout = "active=${active.intValue}, first=${state.firstVisibleItemIndex}, " +
                        "offset=${state.firstVisibleItemScrollOffset}, scrolling=${state.isScrollInProgress}, " +
                        "rows=" + visible.take(3).joinToString { "${it.index}@${it.offset}+${it.size}" }
                    ready = !state.isScrollInProgress && active.intValue == index &&
                        state.layoutInfo.totalItemsCount == lines.value.size + 1 &&
                        state.firstVisibleItemScrollOffset <= 2 &&
                        visible.getOrNull(0)?.index == index && visible.getOrNull(1)?.index == index + 1
                }
                if (ready) return
                Thread.sleep(40)
            }
            error("Current lyric $index did not reach slot two. $layout")
        }
        try {
            runOnMainSync {
                activity.setContent {
                    YinYuTheme(false) {
                        LyricsPane(lines.value, true, active.intValue, { active.intValue * 1000L },
                            UiOptions(lyricsTranslation = mode.value, lyricsFontSp = 24),
                            interactive = true, listState = state) { active.intValue = (it / 1000L).toInt() }
                    }
                }
            }
            waitForIdleSync()
            assertSlot(0)
            runOnMainSync { active.intValue = 1 }
            assertSlot(1)
            val point = IntArray(2)
            runOnMainSync {
                val content = activity.findViewById<android.view.View>(android.R.id.content)
                content.getLocationOnScreen(point)
                point[0] += content.width / 2
                val info = state.layoutInfo
                val next = info.visibleItemsInfo.first { it.index == 3 }
                point[1] += next.offset - info.viewportStartOffset + next.size / 2
            }
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                    point[0].toFloat(), point[1].toFloat(), 0)
                try { sendPointerSync(event) } finally { event.recycle() }
            }
            assertSlot(2)
            runOnMainSync { active.intValue = 5 }
            assertSlot(5)
            runOnMainSync { active.intValue = 11 }
            assertSlot(11)
            runOnMainSync { mode.value = "translation"; active.intValue = 5 }
            assertSlot(5)
            runOnMainSync { active.intValue = 0 }
            assertSlot(0)
            runOnMainSync { lines.value = rows.take(1) }
            waitForIdleSync()
            assertSlot(0)
            runOnMainSync { lines.value = listOf(LyricLine(null, "Untimed")); active.intValue = -1 }
            waitUntil { state.layoutInfo.totalItemsCount == 1 }
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun checkPinyinSearch() {
        val track = Track(1, "local:test", "", "爱如潮水", "张信哲", "专辑", 0,
            null, 0, false, false, "")
        val indexed = SongIndex.create(track)
        check(indexed.letter == 'A')
        check(SongIndex.matches(indexed, "arcs"))
        check(SongIndex.matches(indexed, "zhangxinzhe"))
        check(!SongIndex.matches(indexed, "恰好"))
        check(!SongIndex.matches(indexed, "unrelated"))
    }

    private fun checkArtworkPersistence(image: ByteArray) {
        val track = Track(-1_909_202L, "local:test", "content://artwork-check/1", "Art",
            "Artist", "Album", 0, "audio/mpeg", 123, false, false, "cache-a",
            dateModifiedSeconds = 10)
        val cache = ArtworkDiskCache(targetContext)
        cache.invalidate(track.id)
        try {
            check(cache.save(track, image) != null)
            val reopened = ArtworkDiskCache(targetContext)
            check(reopened.display(track)?.isNotEmpty() == true)
            check(reopened.original(track)?.contentEquals(image) == true)
            check(reopened.display(track.copy(dateModifiedSeconds = 11)) == null)
            check(reopened.display(track.copy(artworkVersion = "changed-cover")) == null)
        } finally {
            cache.invalidate(track.id)
        }
    }

    private fun checkWritebackCapabilities() {
        val local = Track(-2, "local:test", "content://media/external/audio/media/2",
            "Title", "Artist", "Album", 0, "audio/mpeg", 1024,
            false, false, "cache-b")
        check(writebackCapability(local).supported)
        check(writebackCapability(local.copy(mimeType = "audio/mp4")).supported.not())
        check(writebackCapability(local.copy(sizeBytes = 0)).supported.not())
        val remote = local.copy(sourceId = "webdav:test", uri = "https://example.com/song.flac",
            mimeType = null)
        check(writebackCapability(remote).format == "FLAC")
        check(writebackCapability(remote.copy(uri = "https://example.com/song.m4a")).supported.not())
    }

    /** Exercises tap, long press and swipe on the same cover, catching gesture interception. */
    private fun checkCoverGestures() {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var taps = 0
        var lyricsMode = false
        var longPresses = 0
        var dragDistance = 0f
        try {
            runOnMainSync {
                activity.setContent {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CoverArtwork(null, 220.dp, "Test", onTap = {
                            taps++
                            lyricsMode = !lyricsMode
                        },
                            onLongPress = { longPresses++ },
                            modifier = Modifier.swipeDownToClose(
                                onDrag = { dragDistance += it }, onEnd = { _, _ -> }))
                    }
                }
            }
            waitForIdleSync()
            val content = activity.findViewById<android.view.View>(android.R.id.content)
            val origin = IntArray(2)
            content.getLocationOnScreen(origin)
            val x = origin[0] + content.width / 2f
            val y = origin[1] + content.height / 2f

            fun event(action: Int, downAt: Long, eventAt: Long, eventY: Float) {
                val motion = MotionEvent.obtain(downAt, eventAt, action, x, eventY, 0)
                try { sendPointerSync(motion) } finally { motion.recycle() }
            }
            fun tap() {
                val now = SystemClock.uptimeMillis()
                event(MotionEvent.ACTION_DOWN, now, now, y)
                event(MotionEvent.ACTION_UP, now, now + 40, y)
                waitForIdleSync()
            }
            tap()
            check(lyricsMode)
            tap()
            check(!lyricsMode && taps == 2 && longPresses == 0 && dragDistance == 0f)

            val longStart = SystemClock.uptimeMillis()
            event(MotionEvent.ACTION_DOWN, longStart, longStart, y)
            Thread.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 120)
            event(MotionEvent.ACTION_UP, longStart, SystemClock.uptimeMillis(), y)
            waitForIdleSync()
            check(longPresses == 1 && taps == 2)

            val dragStart = SystemClock.uptimeMillis()
            event(MotionEvent.ACTION_DOWN, dragStart, dragStart, y - 50)
            repeat(8) { index ->
                event(MotionEvent.ACTION_MOVE, dragStart, SystemClock.uptimeMillis(),
                    y - 50 + (index + 1) * 18f)
            }
            event(MotionEvent.ACTION_UP, dragStart, SystemClock.uptimeMillis(), y + 94)
            waitForIdleSync()
            check(dragDistance > 0f && taps == 2)
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun checkRollingQueue() {
        val app = targetContext.applicationContext as YinYuApplication
        val rows = runBlocking { app.database.libraryDao().observeVisibleTracks().first() }
        if (rows.isEmpty()) return
        val isolatedContext = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String?, mode: Int) =
                super.getSharedPreferences("instrumentation-queue-options", Context.MODE_PRIVATE)
        }
        val preferences = UiPreferences(isolatedContext)
        val manager = PlaybackQueueCoordinator(app.database.libraryDao(), preferences)
        lateinit var player: ExoPlayer
        runOnMainSync {
            player = ExoPlayer.Builder(targetContext).build()
            manager.attach(player)
        }
        val target = minOf(100, rows.size)
        try {
            waitUntil { player.mediaItemCount == target }
            runOnMainSync {
                check(player.playbackState == Player.STATE_IDLE) // Opening the library must not fetch audio.
            }
            val row = rows.last()
            val track = Track(row.id, row.sourceId, row.uri,
                row.overrideTitle ?: row.originalTitle,
                row.overrideArtist ?: row.originalArtist,
                row.overrideAlbum ?: row.originalAlbum,
                row.durationMs, row.mimeType, row.sizeBytes, row.favorite, row.pinned,
                row.playbackCacheKey())
            runOnMainSync { manager.queueNext(track) }
            waitUntil { player.mediaItemCount == target }
            runOnMainSync {
                check(player.getMediaItemAt(1).mediaId == track.id.toString())
                check(player.getMediaItemAt(1).mediaMetadata.extras?.getBoolean("yinyu.queued") == true)
            }
            if (target > 2) {
                runOnMainSync { player.seekToNextMediaItem() }
                waitUntil { player.mediaItemCount == target && player.currentMediaItemIndex == 0 }
            }
            if (rows.size > target) {
                var firstTail = ""
                runOnMainSync { firstTail = player.getMediaItemAt(target - 1).mediaId }
                repeat(target + 5) {
                    runOnMainSync { player.seekToNextMediaItem() }
                    waitUntil { player.mediaItemCount == target && player.currentMediaItemIndex == 0 }
                }
                runOnMainSync {
                    check(player.getMediaItemAt(target - 1).mediaId != firstTail)
                }
            }
            preferences.update(preferences.options.value.copy(playbackMode = "random"))
            waitUntil { player.mediaItemCount == target && player.repeatMode == Player.REPEAT_MODE_ALL }
            check(UiPreferences(isolatedContext).options.value.playbackMode == "random")
            if (target > 2) {
                runOnMainSync {
                    val before = player.currentMediaItem?.mediaId
                    player.seekToNextMediaItem()
                    check(player.currentMediaItem?.mediaId != before)
                    player.seekToPreviousMediaItem()
                    check(player.currentMediaItem?.mediaId == before)
                }
            }
        } finally {
            runOnMainSync { manager.detach(); player.release() }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        repeat(100) {
            var done = false
            runOnMainSync { done = condition() }
            if (done) return
            Thread.sleep(50)
        }
        error("未在 5 秒内达到预期状态")
    }

    private fun checkServiceQueue() {
        val app = targetContext.applicationContext as YinYuApplication
        val count = runBlocking { app.database.libraryDao().observeVisibleTracks().first().size }
        if (count == 0) return
        val token = SessionToken(targetContext,
            ComponentName(targetContext, PlaybackService::class.java))
        val future = MediaController.Builder(targetContext, token).buildAsync()
        try {
            val controller = future.get(10, TimeUnit.SECONDS)
            waitUntil { controller.mediaItemCount == minOf(100, count) }
            runOnMainSync { check(controller.playbackState == Player.STATE_IDLE) }
        } finally {
            runOnMainSync { MediaController.releaseFuture(future) }
        }
    }
}
