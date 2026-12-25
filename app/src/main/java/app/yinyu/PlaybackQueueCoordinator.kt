package app.yinyu

import androidx.media3.common.Player
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Owns the rolling playback window while the activity is closed. All Player calls run on main. */
internal class PlaybackQueueCoordinator(
    dao: LibraryDao,
    private val preferences: UiPreferences,
    private val indexedSongs: Flow<List<IndexedSong>> = libraryCatalog(dao, preferences),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: Player? = null
    private var catalogJob: Job? = null
    private var positionJob: Job? = null
    private var catalog: List<Track> = emptyList()
    private var mode = "sequential"
    private var updating = false
    private var maintenancePosted = false
    private var pendingPlay: Track? = null
    private val pendingQueued = mutableListOf<Track>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                player.currentMediaItem?.mediaId?.toLongOrNull()?.let(preferences::rememberPlayedTrack)
            }
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_TIMELINE_CHANGED)) postMaintenance()
            if (!updating && (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY))) savePosition(player)
        }
    }

    fun attach(active: Player) {
        if (player === active) return
        detach()
        player = active
        active.addListener(listener)
        positionJob = scope.launch {
            while (isActive) {
                delay(2_000)
                savePosition(active)
            }
        }
        catalogJob = scope.launch {
            val modes = preferences.options.map { it.playbackMode }.distinctUntilChanged()
            combine(indexedSongs, modes) { songs, newMode -> songs to newMode }.collect { (songs, newMode) ->
                val changedOrder = songs.size != catalog.size ||
                    songs.indices.any { songs[it].track.id != catalog[it].id }
                val changedMode = mode != newMode
                catalog = songs.map(IndexedSong::track)
                mode = newMode
                applyRepeatMode(active)
                maintain(rebuild = changedOrder || changedMode)
                pendingPlay?.let { pendingPlay = null; playNow(it) }
                if (pendingQueued.isNotEmpty()) {
                    val waiting = pendingQueued.toList()
                    pendingQueued.clear()
                    waiting.forEach(::queueNext)
                }
            }
        }
    }

    fun detach() {
        player?.let(::savePosition)
        positionJob?.cancel()
        positionJob = null
        catalogJob?.cancel()
        catalogJob = null
        player?.removeListener(listener)
        player = null
        maintenancePosted = false
    }

    fun playNow(track: Track) {
        val active = player ?: run { pendingPlay = track; return }
        if (active.currentMediaItem?.mediaId == track.id.toString()) {
            active.seekTo(0)
            preferences.rememberPosition(track.id, 0L)
            active.play()
            return
        }
        if (active.mediaItemCount == 0) {
            active.setMediaItem(track.toMediaItem())
            active.prepare()
        } else {
            val insertAt = (active.currentMediaItemIndex + 1).coerceIn(0, active.mediaItemCount)
            active.addMediaItem(insertAt, track.toMediaItem())
            active.seekToDefaultPosition(insertAt)
        }
        preferences.rememberPlayedTrack(track.id)
        if (active.playbackState == Player.STATE_IDLE) active.prepare()
        active.play()
        maintain(rebuild = true)
    }

    fun queueNext(track: Track) {
        val active = player ?: run { pendingQueued += track; return }
        if (active.mediaItemCount == 0 || active.currentMediaItem == null) {
            active.setMediaItem(track.toMediaItem())
            active.prepare()
            active.play()
            preferences.rememberPlayedTrack(track.id)
            postMaintenance()
            return
        }
        var insertAt = (active.currentMediaItemIndex + 1).coerceIn(0, active.mediaItemCount)
        while (insertAt < active.mediaItemCount && active.getMediaItemAt(insertAt).isManuallyQueued()) {
            insertAt++
        }
        active.addMediaItem(insertAt, track.toMediaItem(queued = true))
        val duplicate = (insertAt + 1 until active.mediaItemCount).firstOrNull { index ->
            active.getMediaItemAt(index).mediaId == track.id.toString() &&
                !active.getMediaItemAt(index).isManuallyQueued()
        }
        if (duplicate != null) active.removeMediaItem(duplicate)
        postMaintenance()
    }

    private fun postMaintenance() {
        if (maintenancePosted || updating) return
        maintenancePosted = true
        scope.launch {
            kotlinx.coroutines.yield()
            maintenancePosted = false
            maintain(rebuild = false)
        }
    }

    private fun maintain(rebuild: Boolean) {
        val active = player ?: return
        if (updating || catalog.isEmpty()) return
        updating = true
        try {
            val limit = minOf(100, catalog.size)
            if (active.mediaItemCount == 0) {
                val start = catalog.indexOfFirst { it.id == preferences.lastPlayedTrackId.value }
                    .takeIf { it >= 0 } ?: 0
                val ordered = if (mode == "random") catalog.shuffled()
                    .let { shuffled ->
                        val remembered = catalog[start]
                        listOf(remembered) + shuffled.filterNot { it.id == remembered.id }
                    }
                else (0 until limit).map { catalog[(start + it) % catalog.size] }
                val resume = preferences.resumePositionFor(ordered.first().id)
                active.setMediaItems(ordered.take(limit).map(Track::toMediaItem))
                if (resume > 0L) active.seekTo(resume)
                return
            }
            // Keep recent played items in their actual order. Random mode only chooses future
            // items; the Previous button must walk this history, never wrap to an unseen item.
            val currentIndex = active.currentMediaItemIndex
            if (currentIndex > 24) active.removeMediaItems(0, currentIndex - 24)
            val current = active.currentMediaItemIndex
            if (rebuild && active.mediaItemCount > current + 1) {
                val manual = (current + 1 until active.mediaItemCount).map(active::getMediaItemAt)
                    .filter { it.isManuallyQueued() }.take(limit - 1)
                active.removeMediaItems(current + 1, active.mediaItemCount)
                if (manual.isNotEmpty()) active.addMediaItems(manual)
            }
            while (active.mediaItemCount > limit) {
                val playingIndex = active.currentMediaItemIndex
                val removable = (active.mediaItemCount - 1 downTo playingIndex + 1)
                    .firstOrNull { !active.getMediaItemAt(it).isManuallyQueued() }
                    ?: (0 until playingIndex).firstOrNull()
                    ?: active.mediaItemCount - 1
                active.removeMediaItem(removable)
            }
            while (active.mediaItemCount < limit) {
                val used = (0 until active.mediaItemCount)
                    .mapTo(HashSet()) { active.getMediaItemAt(it).mediaId }
                val next = if (mode == "random") {
                    catalog.filterNot { it.id.toString() in used }.randomOrNull()
                } else {
                    val lastAutomatic = (active.mediaItemCount - 1 downTo 0)
                        .firstOrNull { !active.getMediaItemAt(it).isManuallyQueued() }
                        ?.let { active.getMediaItemAt(it).mediaId.toLongOrNull() }
                    val start = catalog.indexOfFirst { it.id == lastAutomatic }.coerceAtLeast(0)
                    (1..catalog.size).map { catalog[(start + it) % catalog.size] }
                        .firstOrNull { it.id.toString() !in used }
                } ?: break
                active.addMediaItem(next.toMediaItem())
            }
        } finally {
            updating = false
        }
    }

    private fun applyRepeatMode(active: Player) {
        active.shuffleModeEnabled = false // Random order is materialized in the queue.
        active.repeatMode = if (mode == "one" || catalog.size <= 1) Player.REPEAT_MODE_ONE
            else Player.REPEAT_MODE_ALL
    }

    private fun savePosition(active: Player) {
        val id = active.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (active.playbackState != Player.STATE_ENDED) {
            preferences.rememberPosition(id, active.currentPosition)
        }
    }

    private fun androidx.media3.common.MediaItem.isManuallyQueued(): Boolean =
        mediaMetadata.extras?.getBoolean("yinyu.queued") == true
}
