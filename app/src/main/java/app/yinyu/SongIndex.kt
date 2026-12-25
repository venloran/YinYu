package app.yinyu

import android.icu.text.Transliterator
import android.net.Uri
import app.yinyu.core.data.LibraryDao
import app.yinyu.core.data.TrackEntity
import app.yinyu.core.data.playbackCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import app.yinyu.core.model.Track
import java.text.Normalizer

internal data class IndexedSong(val track: Track, val titleKey: String,
    val searchText: String, val initials: String, val letter: Char,
    val artistKey: String, val fileNameKey: String)

internal object SongIndex {
    private val accents = Regex("\\p{Mn}+")
    private val delimiters = Regex("[^a-z0-9]+")
    private val hanToLatin = ThreadLocal.withInitial {
        Transliterator.getInstance("Han-Latin; Latin-ASCII")
    }

    fun create(track: Track): IndexedSong {
        val title = romanize(track.title)
        val artist = romanize(track.artist)
        val fileName = romanize(track.fileName)
        val searchable = listOf(track.title, track.artist, track.album)
        val roman = listOf(title, artist, romanize(track.album))
        val key = title.replace(" ", "")
        val initials = roman.joinToString(" ") { words ->
            words.split(' ').filter(String::isNotBlank).joinToString("") { it.first().toString() }
        }
        return IndexedSong(track, key,
            (searchable + roman + roman.map { it.replace(" ", "") }).joinToString(" ")
                .lowercase(), initials, letterOf(key), artist.replace(" ", ""),
            fileName.replace(" ", ""))
    }

    fun matcher(input: String): (IndexedSong) -> Boolean {
        val query = input.trim()
        if (query.isEmpty()) return { true }
        val normalized = fold(query)
        return { matches(it, query, normalized) }
    }

    fun matches(song: IndexedSong, query: String): Boolean = matcher(query)(song)

    private fun matches(song: IndexedSong, query: String, normalized: String): Boolean {
        if (song.searchText.contains(query, ignoreCase = true)) return true
        if (normalized.isEmpty()) return false
        if (song.searchText.contains(normalized) || song.initials.contains(normalized)) return true
        if (normalized.length < 4) return false
        return song.searchText.split(' ').any { token ->
            token.length >= 3 && editDistanceAtMost(token, normalized, if (normalized.length > 5) 2 else 1)
        }
    }

    private fun romanize(value: String): String = when {
        value.isBlank() -> ""
        value.all { it.code < 128 } -> fold(value)
        else -> fold(hanToLatin.get().transliterate(value))
    }
    fun letterOf(value: String): Char = value.firstOrNull()?.uppercaseChar()
        ?.takeIf { it in 'A'..'Z' } ?: '#'
    private fun fold(value: String): String = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(accents, "").replace(delimiters, " ").trim()

    private fun editDistanceAtMost(a: String, b: String, limit: Int): Boolean {
        if (kotlin.math.abs(a.length - b.length) > limit) return false
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            var minimum = next[0]
            for (j in b.indices) {
                next[j + 1] = minOf(previous[j + 1] + 1, next[j] + 1,
                    previous[j] + if (a[i] == b[j]) 0 else 1)
                minimum = minOf(minimum, next[j + 1])
            }
            if (minimum > limit) return false
            previous = next
        }
        return previous[b.length] <= limit
    }
}

private fun TrackEntity.toLibraryTrack() = Track(
    id = id, sourceId = sourceId, uri = uri,
    title = overrideTitle ?: originalTitle,
    artist = overrideArtist ?: originalArtist,
    album = overrideAlbum ?: originalAlbum,
    durationMs = durationMs, mimeType = mimeType, sizeBytes = sizeBytes,
    favorite = favorite, pinned = pinned, cacheKey = playbackCacheKey(),
    artworkUri = overrideArtworkUri, lyricsOffsetMs = lyricsOffsetMs,
    fileName = originalFileName.ifBlank { Uri.parse(uri).lastPathSegment.orEmpty() },
    dateModifiedSeconds = dateModifiedSeconds, dateAddedSeconds = dateAddedSeconds,
    artworkVersion = sidecarArtworkVersion,
)

// One collector owns the incremental index. The UI and playback service share its sorted output.
internal fun libraryCatalog(dao: LibraryDao, preferences: UiPreferences): Flow<List<IndexedSong>> {
    val indexed = flow {
        val cache = mutableMapOf<Long, IndexedSong>()
        dao.observeVisibleTracks().collect { rows ->
            val current = rows.map { row ->
                val track = row.toLibraryTrack()
                val previous = cache[track.id]
                val result = when {
                    previous == null -> SongIndex.create(track)
                    previous.track == track -> previous
                    previous.track.title == track.title && previous.track.artist == track.artist &&
                        previous.track.album == track.album && previous.track.fileName == track.fileName ->
                        previous.copy(track = track)
                    else -> SongIndex.create(track)
                }
                cache[track.id] = result
                result
            }
            if (cache.size > current.size) cache.keys.retainAll(current.mapTo(HashSet()) { it.track.id })
            emit(current)
        }
    }
    val sort = preferences.options.map { it.sortMode to it.sortDescending }.distinctUntilChanged()
    return combine(indexed, sort) { songs, (sortMode, descending) ->
        val comparator: Comparator<IndexedSong> = when (sortMode) {
            "filename" -> compareBy<IndexedSong> { SongIndex.letterOf(it.fileNameKey) == '#' }
                .thenBy { it.fileNameKey }
            "artist" -> compareBy<IndexedSong> { SongIndex.letterOf(it.artistKey) == '#' }
                .thenBy { it.artistKey }.thenBy { it.titleKey }
            "size" -> compareBy<IndexedSong> { it.track.sizeBytes }.thenBy { it.titleKey }
            "duration" -> compareBy<IndexedSong> { it.track.durationMs }.thenBy { it.titleKey }
            "modified" -> compareBy<IndexedSong> { it.track.dateModifiedSeconds }.thenBy { it.titleKey }
            "added" -> compareBy<IndexedSong> { it.track.dateAddedSeconds }.thenBy { it.titleKey }
            else -> compareBy<IndexedSong> { it.letter == '#' }.thenBy { it.titleKey }
        }
        val sorted = songs.sortedWith(comparator.thenBy { it.track.id })
        if (descending) sorted.asReversed() else sorted
    }.flowOn(Dispatchers.Default)
}
