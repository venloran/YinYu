package app.yinyu.playback

import android.content.Context
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import kotlin.concurrent.thread

internal object GlassesPairing {
    @Synchronized fun pin(context: Context, reset: Boolean = false): String {
        val prefs = context.getSharedPreferences("ui-options", Context.MODE_PRIVATE)
        if (!reset) prefs.getString("glasses-pin", null)?.let { return it }
        val code = (10000000 + SecureRandom().nextInt(90000000)).toString()
        prefs.edit().putString("glasses-pin", code).apply()
        return code
    }
}

/** A paired reader on IPv4 loopback can also control this player's queue. */
internal class GlassesLink(private val context: Context, private val control: (Char) -> String) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val random = SecureRandom()
    @Volatile private var worker: Thread? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var peer: Socket? = null
    private data class Snapshot(val text: String, val progress: Int)
    @Volatile private var frame = IDLE
    @Volatile var connected = false
        private set
    private var last: List<String> = emptyList()
    private var pin = ""
    private var restartAt = 0L
    fun publish(phase: String, title: String, current: String, next: String, progress: Int) {
        val lines = listOf(phase, title.take(180), current.take(300), next.take(300))
        val same = last == lines
        if (same && frame.progress == progress) return
        frame = Snapshot(if (same) frame.text else JSONArray(lines).toString(), progress)
        last = lines
    }
    fun idle() { last = emptyList(); frame = IDLE }
    fun enable(on: Boolean) {
        if (!on) { if (worker != null) close(); return }
        val code = GlassesPairing.pin(context)
        if (code != pin) { close(); pin = code }
        if (worker?.isAlive == true || android.os.SystemClock.elapsedRealtime() < restartAt) return
        restartAt = android.os.SystemClock.elapsedRealtime() + 3000L
        val owner = thread(start=false, isDaemon=true, name="YinYu glasses") {
            try {
                ServerSocket().use { listener ->
                    listener.reuseAddress = true
                    listener.bind(InetSocketAddress("127.0.0.1", 43719), 2)
                    listener.soTimeout = 1200
                    if (!active()) return@thread
                    server = listener
                    while (active()) {
                        val s = try { listener.accept() } catch (_: java.net.SocketTimeoutException) { continue }
                        if (!active()) { s.close(); break }
                        peer = s
                        try { s.use { stream(it,code) } } catch (_: Exception) { }
                        finally { if (active()) { connected=false; peer=null } }
                    }
                }
            } catch (_: Exception) { }
        }
        worker = owner
        owner.start()
    }
    private fun active() = worker === Thread.currentThread()
    private fun stream(s: Socket, code: String) {
        s.tcpNoDelay = true
        s.soTimeout = 3500
        val out = s.getOutputStream().bufferedWriter(Charsets.UTF_8)
        fun send(value: String) { out.write(value); out.write(10); out.flush() }
        val nonce = ByteArray(20).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        send(nonce)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(code.toByteArray(), "HmacSHA256"))
        val input = s.getInputStream()
        val proof = input.readNBytes(32)
        if (!active() || !MessageDigest.isEqual(proof,mac.doFinal(nonce.toByteArray()))) {
            if (active()) { Thread.sleep(850); send("denied") }
            return
        }
        connected = true
        val replies = java.util.concurrent.ConcurrentLinkedQueue<String>()
        var controls = false
        var wantsProgress = false
        var previousProgress = -2
        var lastCommand = -1000L
        val settings = context.getSharedPreferences("ui-options", Context.MODE_PRIVATE)
        var previous = ""
        var tick = 0
        while (active()) {
            // Single-byte commands are only read after the pairing check. Never replay on reconnect.
            val queued = input.available()
            if (queued > 16) return
            repeat(queued) {
                val cmd = input.read().toChar()
                if (cmd == '?' && !controls) {
                    controls = true
                    send("!ready")
                } else if (cmd == '%' && controls) {
                    // Only v04 readers opt in. Older ones still receive four-field lyrics.
                    wantsProgress = true
                } else if (controls && cmd in "TNP") {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastCommand >= 160) {
                        lastCommand = now
                        main.post {
                            if (peer === s && !s.isClosed && connected &&
                                settings.getBoolean("glasses-lyrics", false) &&
                                settings.getString("glasses-pin", null) == code &&
                                android.os.SystemClock.elapsedRealtime() - now < 1000) {
                                replies.offer(runCatching { control(cmd) }.getOrDefault("failed"))
                            }
                        }
                    }
                }
            }
            replies.poll()?.let { send("!" + it) }
            val data = frame
            if (data.text != previous || tick >= 50) { send(data.text); previous=data.text; tick=0 }
            if (wantsProgress && data.progress != previousProgress) {
                send("!p" + data.progress)
                previousProgress = data.progress
            }
            Thread.sleep(50)
            tick++
        }
    }
    fun close() {
        val old = worker
        worker = null
        connected = false
        runCatching { server?.close() }
        runCatching { peer?.close() }
        old?.interrupt()
        server=null; peer=null; idle()
    }
    companion object { private val IDLE = Snapshot("[\"idle\",\"\",\"\",\"\"]", -1) }
}
