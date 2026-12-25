package app.yinyu.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.yinyu.YinYuApplication

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var lyricsDisplay: PlaybackLyricsDisplay? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as YinYuApplication
        val dataSource = app.playbackCache.dataSourceFactory()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        session = MediaSession.Builder(this, player).build()
        app.playbackQueue.attach(player)
        lyricsDisplay = PlaybackLyricsDisplay(this, player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        (application as YinYuApplication).playbackQueue.detach()
        lyricsDisplay?.release()
        lyricsDisplay = null
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
