package app.yinyu.core.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.ColumnInfo
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val lastSuccessfulScanMs: Long? = null,
    val baseUrl: String? = null,
    val username: String? = null,
    @ColumnInfo(defaultValue = "1") val includeSubdirectories: Boolean = true,
    @ColumnInfo(defaultValue = "0") val allowInsecureHttp: Boolean = false,
    val syncToken: String? = null,
    @ColumnInfo(defaultValue = "'basic'") val authType: String = "basic",
)

@Entity(
    tableName = "tracks",
    indices = [Index(value = ["sourceId", "uri"], unique = true), Index("sourceId")],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: String,
    val uri: String,
    val mediaStoreId: Long?,
    val originalTitle: String,
    val originalArtist: String,
    val originalAlbum: String,
    @ColumnInfo(defaultValue = "''") val originalFileName: String = "",
    val overrideTitle: String? = null,
    val overrideArtist: String? = null,
    val overrideAlbum: String? = null,
    val durationMs: Long,
    val mimeType: String?,
    val sizeBytes: Long,
    val dateModifiedSeconds: Long,
    @ColumnInfo(defaultValue = "0") val dateAddedSeconds: Long = 0,
    @ColumnInfo(defaultValue = "''") val sidecarArtworkVersion: String = "",
    val etag: String? = null,
    @ColumnInfo(defaultValue = "0") val metadataRead: Boolean = false,
    @ColumnInfo(defaultValue = "''") val originalAlbumArtist: String = "",
    @ColumnInfo(defaultValue = "''") val originalGenre: String = "",
    @ColumnInfo(defaultValue = "''") val originalYear: String = "",
    @ColumnInfo(defaultValue = "''") val originalTrackNumber: String = "",
    @ColumnInfo(defaultValue = "''") val originalDiscNumber: String = "",
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    val overrideArtworkUri: String? = null,
    val overrideLyricsUri: String? = null,
    val cachedLyrics: String? = null,
    @ColumnInfo(defaultValue = "0") val lyricsOffsetMs: Long = 0,
    val favorite: Boolean = false,
    val hidden: Boolean = false,
)

fun TrackEntity.playbackCacheKey(): String =
    "$sourceId|$uri|${etag ?: "$sizeBytes:$dateModifiedSeconds"}"

@Entity(tableName = "dav_scan_sessions")
data class DavScanSessionEntity(
    @PrimaryKey val sourceId: String,
    val rootUrl: String,
    val includeSubdirectories: Boolean,
    val initialSyncToken: String? = null,
)

@Entity(tableName = "dav_scan_directories", primaryKeys = ["sourceId", "url"])
data class DavScanDirectoryEntity(
    val sourceId: String,
    val url: String,
    val completed: Boolean = false,
)

@Entity(tableName = "dav_scan_tracks", primaryKeys = ["sourceId", "uri"])
data class DavScanTrackEntity(
    val sourceId: String,
    val uri: String,
    val title: String,
    val artist: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val dateModifiedSeconds: Long,
    val etag: String?,
    @ColumnInfo(defaultValue = "''") val sidecarArtworkVersion: String = "",
) {
    fun asTrack(): TrackEntity = TrackEntity(
        sourceId = sourceId,
        uri = uri,
        mediaStoreId = null,
        originalTitle = title,
        originalArtist = artist,
        originalAlbum = "",
        originalFileName = android.net.Uri.parse(uri).lastPathSegment.orEmpty(),
        durationMs = 0,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        dateModifiedSeconds = dateModifiedSeconds,
        dateAddedSeconds = System.currentTimeMillis() / 1000,
        etag = etag,
        sidecarArtworkVersion = sidecarArtworkVersion,
    )
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM sources ORDER BY name COLLATE NOCASE")
    fun observeSources(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources WHERE kind = 'webdav'")
    suspend fun webDavSources(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE id = :id LIMIT 1")
    suspend fun sourceById(id: String): SourceEntity?

    @Query("SELECT * FROM tracks WHERE hidden = 0 ORDER BY COALESCE(overrideTitle, originalTitle) COLLATE NOCASE")
    fun observeVisibleTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE sourceId = :sourceId")
    suspend fun tracksForSource(sourceId: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun trackById(id: Long): TrackEntity?

    @Query("SELECT sizeBytes FROM tracks WHERE uri = :uri AND sizeBytes > 0 LIMIT 1")
    suspend fun knownSizeForUri(uri: String): Long?

    @Query("SELECT * FROM tracks WHERE pinned = 1")
    suspend fun pinnedTracks(): List<TrackEntity>

    @Query("SELECT * FROM dav_scan_sessions WHERE sourceId = :sourceId LIMIT 1")
    suspend fun davScanSession(sourceId: String): DavScanSessionEntity?

    @Query("SELECT * FROM dav_scan_directories WHERE sourceId = :sourceId AND completed = 0 ORDER BY url LIMIT 1")
    suspend fun nextDavScanDirectory(sourceId: String): DavScanDirectoryEntity?

    @Query("SELECT COUNT(*) FROM dav_scan_directories WHERE sourceId = :sourceId AND completed = 1")
    suspend fun completedDavDirectories(sourceId: String): Int

    @Query("SELECT COUNT(*) FROM dav_scan_directories WHERE sourceId = :sourceId AND completed = 0")
    suspend fun pendingDavDirectories(sourceId: String): Int

    @Query("SELECT COUNT(*) FROM dav_scan_tracks WHERE sourceId = :sourceId")
    suspend fun stagedDavTrackCount(sourceId: String): Int

    @Query("SELECT * FROM dav_scan_tracks WHERE sourceId = :sourceId")
    suspend fun stagedDavTracks(sourceId: String): List<DavScanTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDavScanSession(session: DavScanSessionEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDavScanDirectories(directories: List<DavScanDirectoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDavScanTracks(tracks: List<DavScanTrackEntity>)

    @Query("UPDATE dav_scan_directories SET completed = 1 WHERE sourceId = :sourceId AND url = :url")
    suspend fun markDavDirectoryComplete(sourceId: String, url: String)

    @Query("DELETE FROM dav_scan_sessions WHERE sourceId = :sourceId")
    suspend fun deleteDavScanSession(sourceId: String)

    @Query("DELETE FROM dav_scan_directories WHERE sourceId = :sourceId")
    suspend fun deleteDavScanDirectories(sourceId: String)

    @Query("DELETE FROM dav_scan_tracks WHERE sourceId = :sourceId")
    suspend fun deleteDavScanTracks(sourceId: String)

    @Query("UPDATE dav_scan_sessions SET initialSyncToken = :token WHERE sourceId = :sourceId")
    suspend fun setDavScanInitialToken(sourceId: String, token: String?)

    @Transaction
    suspend fun beginDavScan(source: SourceEntity) {
        deleteDavScanSession(source.id)
        deleteDavScanDirectories(source.id)
        deleteDavScanTracks(source.id)
        upsertDavScanSession(
            DavScanSessionEntity(source.id, requireNotNull(source.baseUrl), source.includeSubdirectories)
        )
        insertDavScanDirectories(listOf(DavScanDirectoryEntity(source.id, requireNotNull(source.baseUrl))))
    }

    @Transaction
    suspend fun completeDavDirectory(
        sourceId: String,
        url: String,
        children: List<DavScanDirectoryEntity>,
        tracks: List<DavScanTrackEntity>,
    ) {
        if (children.isNotEmpty()) insertDavScanDirectories(children)
        if (tracks.isNotEmpty()) upsertDavScanTracks(tracks)
        markDavDirectoryComplete(sourceId, url)
    }

    @Transaction
    suspend fun commitDavScan(source: SourceEntity): Int {
        val token = davScanSession(source.id)?.initialSyncToken
        val tracks = stagedDavTracks(source.id).map(DavScanTrackEntity::asTrack)
        replaceCompletedScan(source.copy(lastSuccessfulScanMs = System.currentTimeMillis(),
            syncToken = token), tracks)
        deleteDavScanSession(source.id)
        deleteDavScanDirectories(source.id)
        deleteDavScanTracks(source.id)
        return tracks.size
    }

    @Transaction
    suspend fun removeWebDavSource(sourceId: String) {
        deleteDavScanSession(sourceId)
        deleteDavScanDirectories(sourceId)
        deleteDavScanTracks(sourceId)
        deleteTracksForSource(sourceId)
        deleteSource(sourceId)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSource(source: SourceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun deleteTracks(ids: List<Long>)

    @Query("DELETE FROM tracks WHERE sourceId = :sourceId")
    suspend fun deleteTracksForSource(sourceId: String)

    @Query("DELETE FROM sources WHERE id = :sourceId")
    suspend fun deleteSource(sourceId: String)

    @Query("UPDATE tracks SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: Long)

    @Query("UPDATE tracks SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE tracks SET hidden = 1 WHERE id = :id")
    suspend fun hideTrack(id: Long)

    @Query("UPDATE tracks SET overrideTitle = :title, overrideArtist = :artist, overrideAlbum = :album WHERE id = :id")
    suspend fun editTrack(id: Long, title: String?, artist: String?, album: String?)

    @Query("UPDATE tracks SET overrideArtworkUri = :uri WHERE id = :id")
    suspend fun setArtworkUri(id: Long, uri: String?)

    @Query("UPDATE tracks SET overrideLyricsUri = :uri, cachedLyrics = NULL WHERE id = :id")
    suspend fun setLyricsUri(id: Long, uri: String?)

    @Query("UPDATE tracks SET cachedLyrics = :text WHERE id = :id")
    suspend fun setCachedLyrics(id: Long, text: String?)

    @Query("UPDATE tracks SET lyricsOffsetMs = :offsetMs WHERE id = :id")
    suspend fun setLyricsOffset(id: Long, offsetMs: Long)

    @Query("SELECT id FROM tracks WHERE hidden = 0 AND cachedLyrics LIKE '%' || :query || '%' LIMIT 1000")
    suspend fun searchCachedLyrics(query: String): List<Long>

    @Query("""UPDATE tracks SET originalTitle = :title, originalArtist = :artist,
        originalAlbum = :album, originalAlbumArtist = :albumArtist, originalGenre = :genre,
        originalYear = :year, originalTrackNumber = :trackNumber, originalDiscNumber = :discNumber,
        durationMs = :durationMs, metadataRead = 1 WHERE id = :id""")
    suspend fun updateFileMetadata(
        id: Long,
        title: String,
        artist: String,
        album: String,
        albumArtist: String,
        genre: String,
        year: String,
        trackNumber: String,
        discNumber: String,
        durationMs: Long,
    )

    @Query("""UPDATE tracks SET originalTitle = :title, originalArtist = :artist,
        originalAlbum = :album, sizeBytes = :sizeBytes, dateModifiedSeconds = :modifiedSeconds,
        etag = NULL, metadataRead = 1, pinned = 0 WHERE id = :id""")
    suspend fun updateAfterSourceWrite(id: Long, title: String, artist: String,
        album: String, sizeBytes: Long, modifiedSeconds: Long = System.currentTimeMillis() / 1000)

    @Transaction
    suspend fun applyDavSync(
        source: SourceEntity,
        token: String,
        changed: List<TrackEntity>,
        deletedUrls: List<String>,
    ): Int {
        val previous = tracksForSource(source.id)
        val previousByUri = previous.associateBy(TrackEntity::uri)
        val removedIds = previous.asSequence().filter { track ->
            deletedUrls.any { deleted ->
                track.uri == deleted || track.uri.startsWith(deleted.trimEnd('/') + "/")
            }
        }.map(TrackEntity::id).toList()
        if (removedIds.isNotEmpty()) deleteTracks(removedIds)
        val changedRows = changed.filterNot { track ->
            deletedUrls.any { deleted ->
                track.uri == deleted || track.uri.startsWith(deleted.trimEnd('/') + "/")
            }
        }.map { fresh ->
            val old = previousByUri[fresh.uri]
            if (old == null) fresh else fresh.copy(
                id = old.id,
                favorite = old.favorite,
                hidden = old.hidden,
                overrideTitle = old.overrideTitle,
                overrideArtist = old.overrideArtist,
                overrideAlbum = old.overrideAlbum,
                overrideArtworkUri = old.overrideArtworkUri,
                overrideLyricsUri = old.overrideLyricsUri,
                cachedLyrics = old.cachedLyrics,
                lyricsOffsetMs = old.lyricsOffsetMs,
                dateAddedSeconds = old.dateAddedSeconds.takeIf { it > 0 } ?: fresh.dateAddedSeconds,
                sidecarArtworkVersion = if (fresh.sidecarArtworkVersion.isNotEmpty())
                    fresh.sidecarArtworkVersion else old.sidecarArtworkVersion,
            )
        }
        if (changedRows.isNotEmpty()) upsertTracks(changedRows)
        upsertSource(source.copy(syncToken = token, lastSuccessfulScanMs = System.currentTimeMillis()))
        return previous.size - removedIds.size + changedRows.count { it.id == 0L }
    }

    @Transaction
    suspend fun replaceCompletedScan(source: SourceEntity, scanned: List<TrackEntity>) {
        val previous = tracksForSource(source.id)
        val byMediaId = previous.mapNotNull { old -> old.mediaStoreId?.let { it to old } }.toMap()
        val byUri = previous.associateBy { it.uri }
        val merged = scanned.map { fresh ->
            val old = fresh.mediaStoreId?.let(byMediaId::get) ?: byUri[fresh.uri]
            val sameRemoteFile = old != null && source.kind == "webdav" &&
                old.sizeBytes == fresh.sizeBytes &&
                old.dateModifiedSeconds == fresh.dateModifiedSeconds &&
                (fresh.etag != null && fresh.etag == old.etag ||
                    fresh.etag == null && fresh.dateModifiedSeconds > 0)
            val keepMetadata = sameRemoteFile && old?.metadataRead == true
            if (old == null) fresh else fresh.copy(
                id = old.id,
                favorite = old.favorite,
                pinned = if (sameRemoteFile) old.pinned else false,
                hidden = old.hidden,
                overrideTitle = old.overrideTitle,
                overrideArtist = old.overrideArtist,
                overrideAlbum = old.overrideAlbum,
                overrideArtworkUri = old.overrideArtworkUri,
                overrideLyricsUri = old.overrideLyricsUri,
                cachedLyrics = old.cachedLyrics,
                lyricsOffsetMs = old.lyricsOffsetMs,
                dateAddedSeconds = old.dateAddedSeconds.takeIf { it > 0 } ?: fresh.dateAddedSeconds,
                originalTitle = if (keepMetadata) old.originalTitle else fresh.originalTitle,
                originalArtist = if (keepMetadata) old.originalArtist else fresh.originalArtist,
                originalAlbum = if (keepMetadata) old.originalAlbum else fresh.originalAlbum,
                originalAlbumArtist = if (keepMetadata) old.originalAlbumArtist else fresh.originalAlbumArtist,
                originalGenre = if (keepMetadata) old.originalGenre else fresh.originalGenre,
                originalYear = if (keepMetadata) old.originalYear else fresh.originalYear,
                originalTrackNumber = if (keepMetadata) old.originalTrackNumber else fresh.originalTrackNumber,
                originalDiscNumber = if (keepMetadata) old.originalDiscNumber else fresh.originalDiscNumber,
                durationMs = if (keepMetadata) old.durationMs else fresh.durationMs,
                metadataRead = keepMetadata,
            )
        }
        upsertSource(source)
        if (merged.isNotEmpty()) upsertTracks(merged)
        val seenIds = merged.map { it.id }.filter { it != 0L }.toSet()
        val removed = previous.map { it.id }.filterNot(seenIds::contains)
        if (removed.isNotEmpty()) deleteTracks(removed)
    }
}

@Database(
    entities = [SourceEntity::class, TrackEntity::class, DavScanSessionEntity::class,
        DavScanDirectoryEntity::class, DavScanTrackEntity::class],
    version = 11,
    exportSchema = true,
)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sources ADD COLUMN baseUrl TEXT")
                db.execSQL("ALTER TABLE sources ADD COLUMN username TEXT")
                db.execSQL("ALTER TABLE sources ADD COLUMN includeSubdirectories INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE sources ADD COLUMN allowInsecureHttp INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN etag TEXT")
                db.execSQL("ALTER TABLE tracks ADD COLUMN metadataRead INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalAlbumArtist TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalGenre TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalYear TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalTrackNumber TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalDiscNumber TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS dav_scan_sessions (sourceId TEXT NOT NULL PRIMARY KEY, rootUrl TEXT NOT NULL, includeSubdirectories INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS dav_scan_directories (sourceId TEXT NOT NULL, url TEXT NOT NULL, completed INTEGER NOT NULL, PRIMARY KEY(sourceId, url))")
                db.execSQL("CREATE TABLE IF NOT EXISTS dav_scan_tracks (sourceId TEXT NOT NULL, uri TEXT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, mimeType TEXT, sizeBytes INTEGER NOT NULL, dateModifiedSeconds INTEGER NOT NULL, etag TEXT, PRIMARY KEY(sourceId, uri))")
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sources ADD COLUMN syncToken TEXT")
                db.execSQL("ALTER TABLE dav_scan_sessions ADD COLUMN initialSyncToken TEXT")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN overrideArtworkUri TEXT")
                db.execSQL("ALTER TABLE tracks ADD COLUMN overrideLyricsUri TEXT")
                db.execSQL("ALTER TABLE tracks ADD COLUMN cachedLyrics TEXT")
                db.execSQL("ALTER TABLE tracks ADD COLUMN lyricsOffsetMs INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sources ADD COLUMN authType TEXT NOT NULL DEFAULT 'basic'")
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN originalFileName TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN dateAddedSeconds INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN sidecarArtworkVersion TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE dav_scan_tracks ADD COLUMN sidecarArtworkVersion TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
