package app.yinyu

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class UiOptions(
    val defaultSource: String = "first_webdav",
    val lyricsCentered: Boolean = true,
    val lyricsFontSp: Int = 20,
    val lyricsBold: Boolean = false,
    val lyricsTranslation: String = "both",
    val webdavWritePolicy: String = "ask",
    val desktopLyrics: Boolean = false,
    val glassesLyrics: Boolean = false,
    val notificationLyrics: Boolean = false,
    val lockscreenLyrics: Boolean = false,
    val themeMode: String = "system",
    val playerBackground: String = "plain",
    val sortMode: String = "title",
    val sortDescending: Boolean = false,
    val ignoreShortAudio: Boolean = false,
    val playbackMode: String = "sequential",
)

/** Small device-local display settings; values are applied as soon as they change. */
class UiPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("ui-options", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val options: StateFlow<UiOptions> = mutable
    private val lastPlayed = MutableStateFlow(prefs.getLong("last-played-track", -1L).takeIf { it > 0 })
    val lastPlayedTrackId: StateFlow<Long?> = lastPlayed

    fun rememberPlayedTrack(id: Long) {
        if (id <= 0 || lastPlayed.value == id) return
        lastPlayed.value = id
        prefs.edit().putLong("last-played-track", id)
            .putLong("last-played-position", 0L).apply()
    }

    fun rememberPosition(id: Long, positionMs: Long) {
        if (id <= 0 || lastPlayed.value != id) return
        prefs.edit().putLong("last-played-position", positionMs.coerceAtLeast(0L)).apply()
    }

    fun resumePositionFor(id: Long): Long =
        if (lastPlayed.value == id) prefs.getLong("last-played-position", 0L).coerceAtLeast(0L)
        else 0L

    private fun read() = UiOptions(
        defaultSource = prefs.getString("default-source", "first_webdav") ?: "first_webdav",
        lyricsCentered = prefs.getBoolean("lyrics-centered", true),
        lyricsFontSp = prefs.getInt("lyrics-font-sp", 20).coerceIn(14, 32),
        lyricsBold = prefs.getBoolean("lyrics-bold", false),
        lyricsTranslation = prefs.getString("lyrics-translation", "both") ?: "both",
        webdavWritePolicy = prefs.getString("webdav-write-policy", "ask") ?: "ask",
        desktopLyrics = prefs.getBoolean("desktop-lyrics", false),
        glassesLyrics = prefs.getBoolean("glasses-lyrics", false),
        notificationLyrics = prefs.getBoolean("notification-lyrics", false),
        lockscreenLyrics = prefs.getBoolean("lockscreen-lyrics", false),
        themeMode = prefs.getString("theme-mode", "system") ?: "system",
        playerBackground = prefs.getString("player-background", "plain") ?: "plain",
        sortMode = prefs.getString("sort-mode", "title") ?: "title",
        sortDescending = prefs.getBoolean("sort-descending", false),
        ignoreShortAudio = prefs.getBoolean("ignore-short-audio", false),
        playbackMode = prefs.getString("playback-mode", "sequential") ?: "sequential",
    )

    fun update(value: UiOptions) {
        prefs.edit()
            .putString("default-source", value.defaultSource)
            .putBoolean("lyrics-centered", value.lyricsCentered)
            .putInt("lyrics-font-sp", value.lyricsFontSp)
            .putBoolean("lyrics-bold", value.lyricsBold)
            .putString("lyrics-translation", value.lyricsTranslation)
            .putString("webdav-write-policy", value.webdavWritePolicy)
            .putBoolean("desktop-lyrics", value.desktopLyrics)
            .putBoolean("glasses-lyrics", value.glassesLyrics)
            .putBoolean("notification-lyrics", value.notificationLyrics)
            .putBoolean("lockscreen-lyrics", value.lockscreenLyrics)
            .putString("theme-mode", value.themeMode)
            .putString("player-background", value.playerBackground)
            .putString("sort-mode", value.sortMode)
            .putBoolean("sort-descending", value.sortDescending)
            .putBoolean("ignore-short-audio", value.ignoreShortAudio)
            .putString("playback-mode", value.playbackMode)
            .apply()
        mutable.value = value
    }
}
