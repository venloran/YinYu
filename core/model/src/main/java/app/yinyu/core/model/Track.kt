package app.yinyu.core.model

data class Track(
    val id: Long,
    val sourceId: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String?,
    val sizeBytes: Long,
    val favorite: Boolean,
    val pinned: Boolean,
    val cacheKey: String,
    val artworkUri: String? = null,
    val lyricsOffsetMs: Long = 0,
    val fileName: String = "",
    val dateModifiedSeconds: Long = 0,
    val dateAddedSeconds: Long = 0,
    val artworkVersion: String = "",
)
