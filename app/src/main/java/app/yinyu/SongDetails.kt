package app.yinyu

import app.yinyu.core.model.Track
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class SongDetails(val rows: List<Pair<String, String>>) {
    companion object {
        fun from(track: Track, albumArtist: String, source: String, path: String, bitrate: Long?,
                 sampleRate: Int?, bitDepth: Int?, codecMime: String?): SongDetails {
            val extension = track.fileName.substringAfterLast('.', "").uppercase()
            val codec = when {
                codecMime?.contains("flac", true) == true || extension == "FLAC" -> "FLAC"
                codecMime?.contains("opus", true) == true || extension == "OPUS" -> "Opus"
                codecMime?.contains("vorbis", true) == true || extension == "OGG" -> "Vorbis"
                codecMime?.contains("mpeg", true) == true || extension == "MP3" -> "MP3"
                codecMime?.contains("mp4a", true) == true || extension == "AAC" -> "AAC"
                codecMime?.contains("alac", true) == true -> "ALAC"
                codecMime?.contains("wav", true) == true || extension == "WAV" -> "PCM"
                else -> codecMime ?: "未知"
            }
            val duration = track.durationMs.takeIf { it > 0 }?.let {
                "%d:%02d".format(it / 60_000, (it / 1_000) % 60)
            } ?: "未知"
            val modified = track.dateModifiedSeconds.takeIf { it > 0 }?.let {
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .format(Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()))
            } ?: "未知"
            return SongDetails(listOf(
                "标题" to track.title,
                "艺术家" to track.artist.ifBlank { "未知" },
                "专辑" to track.album.ifBlank { "未知" },
                "专辑艺术家" to albumArtist.ifBlank { "未知" },
                "媒体来源" to source,
                "时长" to duration,
                "比特率" to (bitrate?.takeIf { it > 0 }?.let { "${it / 1000} kbps" } ?: "未知"),
                "采样率" to (sampleRate?.takeIf { it > 0 }?.let { "$it Hz" } ?: "未知"),
                "位深" to (bitDepth?.takeIf { it > 0 }?.let { "$it bit" } ?: "未知"),
                "大小" to (track.sizeBytes.takeIf { it > 0 }?.let {
                    "%.1f MiB".format(it / 1_048_576.0)
                } ?: "未知"),
                "格式" to extension.ifBlank { track.mimeType ?: "未知" },
                "路径" to path,
                "编码" to codec,
                "修改时间" to modified,
            ))
        }
    }
}
