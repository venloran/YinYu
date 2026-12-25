package app.yinyu

import android.net.Uri
import app.yinyu.core.model.Track

/** What the editor can safely offer before attempting a source-file write. */
internal data class WritebackCapability(
    val supported: Boolean,
    val format: String?,
    val explanation: String,
)

internal fun writebackCapability(track: Track): WritebackCapability {
    val webDav = track.sourceId.startsWith("webdav:")
    val extension = Uri.parse(track.uri).lastPathSegment
        ?.substringAfterLast('.', "")?.lowercase()
    val format = when {
        extension == "mp3" || extension == "flac" -> extension.uppercase()
        !webDav && track.mimeType?.lowercase() in setOf("audio/mpeg", "audio/mp3") -> "MP3"
        !webDav && track.mimeType?.lowercase() in setOf("audio/flac", "audio/x-flac") -> "FLAC"
        else -> null
    }
    if (format == null) return WritebackCapability(false, null,
        "此格式暂不能写回源文件；标题、艺术家、专辑、封面和歌词仍可保存在 App 中。")
    if (track.sizeBytes !in 1..512L * 1024 * 1024) return WritebackCapability(false, format,
        "源文件大小未知或超过 512 MiB，暂不能安全写回；修改仍可保存在 App 中。")
    return WritebackCapability(true, format, if (webDav)
        "$format 可写回标题、艺术家、专辑、所选封面和已导入歌词。操作会下载并校验文件，再上传临时文件替换原件；实际替换安全性取决于 WebDAV 服务端。"
    else "$format 可写回标题、艺术家、专辑、所选封面和已导入歌词。系统会先请求源文件写入授权。")
}
