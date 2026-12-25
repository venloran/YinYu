package app.yinyu.core.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A failed MediaStore query never reconciles the database, so an offline/error state cannot erase a library. */
class LocalMusicScanner(private val context: Context, private val dao: LibraryDao) {
    private val scanMutex = Mutex()

    suspend fun scan(minDurationMs: Long = 0): Int = scanMutex.withLock { withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
        )
        val songs = mutableListOf<TrackEntity>()
        val cursor = context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?",
            arrayOf(minDurationMs.coerceAtLeast(0).toString()),
            null,
        ) ?: error("MediaStore returned no cursor; local scan was not committed")
        cursor.use {
            val id = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val title = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val displayName = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val artist = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val album = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val duration = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val mime = it.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val size = it.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modified = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val added = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            while (it.moveToNext()) {
                val mediaId = it.getLong(id)
                val uri = ContentUris.withAppendedId(collection, mediaId).toString()
                val name = it.getString(title)?.takeUnless(String::isBlank) ?: "未知曲目"
                songs += TrackEntity(
                    sourceId = LOCAL_SOURCE_ID,
                    uri = uri,
                    mediaStoreId = mediaId,
                    originalTitle = name,
                    originalArtist = it.getString(artist)?.takeUnless { value -> value == "<unknown>" }.orEmpty(),
                    originalAlbum = it.getString(album)?.takeUnless { value -> value == "<unknown>" }.orEmpty(),
                    originalFileName = it.getString(displayName).orEmpty(),
                    durationMs = it.getLong(duration),
                    mimeType = it.getString(mime),
                    sizeBytes = it.getLong(size),
                    dateModifiedSeconds = it.getLong(modified),
                    dateAddedSeconds = it.getLong(added),
                )
            }
        }
        dao.replaceCompletedScan(
            SourceEntity(LOCAL_SOURCE_ID, "本地音乐", "local", System.currentTimeMillis()),
            songs,
        )
        songs.size
    } }

    companion object { const val LOCAL_SOURCE_ID = "local:mediastore" }
}
