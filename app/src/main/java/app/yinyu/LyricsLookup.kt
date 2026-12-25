package app.yinyu

import app.yinyu.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class LyricsCandidate(val id: Long, val title: String, val artist: String,
    val album: String, val durationSeconds: Int, val text: String)

/** LRCLIB is used only after on-device and sidecar lyrics have been checked. */
class LyricsLookup {
    private val client = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
    private val base = "https://lrclib.net/api/".toHttpUrl()

    suspend fun exact(track: Track): String? = withContext(Dispatchers.IO) {
        if (track.title.isBlank() || track.artist.isBlank()) return@withContext null
        val url = base.newBuilder().addPathSegment("get")
            .addQueryParameter("track_name", track.title)
            .addQueryParameter("artist_name", track.artist)
            .apply {
                if (track.album.isNotBlank()) addQueryParameter("album_name", track.album)
                if (track.durationMs in 1_000..3_600_000)
                    addQueryParameter("duration", (track.durationMs / 1000).toString())
            }.build()
        request(url.toString())?.let(::parse)?.text
    }

    suspend fun search(query: String): List<LyricsCandidate> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val url = base.newBuilder().addPathSegment("search")
            .addQueryParameter("q", query.trim()).build()
        val json = request(url.toString()) ?: return@withContext emptyList()
        val array = JSONArray(json)
        (0 until minOf(array.length(), 20)).mapNotNull { parse(array.optJSONObject(it)) }
    }

    private fun request(url: String): String? {
        val call = Request.Builder().url(url)
            .header("User-Agent", "YinYu/0.13.0 (Android music player)")
            .get().build()
        client.newCall(call).execute().use { response ->
            if (!response.isSuccessful) return null
            val bytes = response.body?.byteStream()?.use { it.readNBytes(1024 * 1024 + 1) }
                ?: return null
            return bytes.takeIf { it.size <= 1024 * 1024 }?.toString(Charsets.UTF_8)
        }
    }

    private fun parse(json: String): LyricsCandidate? = parse(JSONObject(json))
    private fun parse(json: JSONObject?): LyricsCandidate? {
        if (json == null) return null
        val text = json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
            ?: json.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            ?: return null
        return LyricsCandidate(json.optLong("id"), json.optString("trackName"),
            json.optString("artistName"), json.optString("albumName"),
            json.optInt("duration"), text)
    }
}
