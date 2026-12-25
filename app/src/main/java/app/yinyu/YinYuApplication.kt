package app.yinyu

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import androidx.room.Room
import app.yinyu.core.data.LibraryDatabase
import app.yinyu.core.data.LocalMusicScanner
import app.yinyu.core.data.WebDavCredentialStore
import app.yinyu.core.data.WebDavLibrary
import app.yinyu.playback.PlaybackCache
import app.yinyu.playback.PinDownloads

class YinYuApplication : Application() {
    val database: LibraryDatabase by lazy {
        Room.databaseBuilder(this, LibraryDatabase::class.java, "yinyu-library.db")
            .addMigrations(
                LibraryDatabase.MIGRATION_1_2,
                LibraryDatabase.MIGRATION_2_3,
                LibraryDatabase.MIGRATION_3_4,
                LibraryDatabase.MIGRATION_4_5,
                LibraryDatabase.MIGRATION_5_6,
                LibraryDatabase.MIGRATION_6_7,
                LibraryDatabase.MIGRATION_7_8,
                LibraryDatabase.MIGRATION_8_9,
                LibraryDatabase.MIGRATION_9_10,
                LibraryDatabase.MIGRATION_10_11,
            )
            .build()
    }
    val scanner: LocalMusicScanner by lazy { LocalMusicScanner(this, database.libraryDao()) }
    val webDavCredentials: WebDavCredentialStore by lazy { WebDavCredentialStore(this) }
    val webDavLibrary: WebDavLibrary by lazy { WebDavLibrary(database.libraryDao(), webDavCredentials) }
    val playbackCache: PlaybackCache by lazy { PlaybackCache(this, database.libraryDao(), webDavCredentials) }
    val pinDownloads: PinDownloads by lazy { PinDownloads(this) }
    val uiPreferences: UiPreferences by lazy { UiPreferences(this) }
    internal val indexedSongs by lazy {
        libraryCatalog(database.libraryDao(), uiPreferences).shareIn(
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)
    }
    internal val playbackQueue: PlaybackQueueCoordinator by lazy {
        PlaybackQueueCoordinator(database.libraryDao(), uiPreferences, indexedSongs)
    }
}
