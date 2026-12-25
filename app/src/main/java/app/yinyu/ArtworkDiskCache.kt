package app.yinyu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.yinyu.core.model.Track
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** Display art survives process restarts. Large originals are a separate bounded cache. */
internal class ArtworkDiskCache(context: Context) {
    private val displayDir = File(context.filesDir, "artwork-display-v1").apply { mkdirs() }
    private val originalDir = File(context.cacheDir, "artwork-original-v1").apply { mkdirs() }

    private fun stem(track: Track): String {
        val fingerprint = listOf(track.sourceId, track.uri, track.cacheKey,
            track.sizeBytes, track.dateModifiedSeconds, track.artworkUri.orEmpty(),
            track.artworkVersion)
            .joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(fingerprint.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "${track.id}-$digest"
    }

    fun display(track: Track): ByteArray? = read(File(displayDir, "${stem(track)}.webp"))

    fun original(track: Track): ByteArray? = read(File(originalDir, "${stem(track)}.img"))

    fun save(track: Track, original: ByteArray): ByteArray? {
        val display = downsample(original) ?: return null
        val name = stem(track)
        write(File(displayDir, "$name.webp"), display)
        displayDir.listFiles()?.filter { it.name.startsWith("${track.id}-") && it.name != "$name.webp" }
            ?.forEach(File::delete)
        write(File(originalDir, "$name.img"), original)
        originalDir.listFiles()?.filter { it.name.startsWith("${track.id}-") && it.name != "$name.img" }
            ?.forEach(File::delete)
        trimOriginals()
        return display
    }

    fun saveOriginal(track: Track, bytes: ByteArray) {
        write(File(originalDir, "${stem(track)}.img"), bytes)
        trimOriginals()
    }

    fun invalidate(trackId: Long) {
        displayDir.listFiles()?.filter { it.name.startsWith("$trackId-") }?.forEach(File::delete)
        originalDir.listFiles()?.filter { it.name.startsWith("$trackId-") }?.forEach(File::delete)
    }

    private fun read(file: File): ByteArray? = runCatching {
        file.takeIf { it.isFile && it.length() in 1..(4L * 1024 * 1024) }
            ?.readBytes()?.also { file.setLastModified(System.currentTimeMillis()) }
    }.getOrNull()

    private fun write(file: File, bytes: ByteArray) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        runCatching {
            temp.outputStream().use { it.write(bytes) }
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }.onFailure { temp.delete() }
    }

    private fun downsample(bytes: ByteArray): ByteArray? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (options.outWidth / sample > 1200 || options.outHeight / sample > 1200) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return try {
            ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, output)
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private fun trimOriginals() {
        val files = originalDir.listFiles()?.filter(File::isFile)?.sortedBy(File::lastModified) ?: return
        var bytes = files.sumOf(File::length)
        for (file in files) {
            if (bytes <= 256L * 1024 * 1024) break
            bytes -= file.length()
            file.delete()
        }
    }
}
