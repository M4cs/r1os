package dev.r1os.host.cast

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** What to play. Positions are in milliseconds, as everywhere in Android's media API. */
data class CastItem(val url: String, val type: String, val title: String, val subtitle: String, val artwork: String, val position: Long, val play: Boolean)

/**
 * What the receiver is doing with the item. `state`: loading, playing, buffering, paused, ended, stopped (something else took
 * the receiver, or it closed) or error. `ack` is the last command it had answered by then: a status from before a command
 * says nothing about it.
 */
data class CastStatus(val state: String, val position: Long, val duration: Long, val ack: Int)

/**
 * One connection to a Cast receiver, without Google's Cast SDK (it needs Play Services, which r1os doesn't have): JSON
 * messages over TLS, playing on Google's own Default Media Receiver, which needs no registration. The receiver fetches the
 * media itself; the R1 only says what to do.
 *
 * No Android in here, so it's tested on its own (CastClientTest). Every method, and every call to [on], is on the thread
 * [post] runs things on.
 */
class CastClient(
    private val address: InetAddress,
    private val port: Int,
    private val post: (() -> Unit) -> Unit,
    private val on: Listener,
    private val connect: (InetAddress, Int) -> Socket = ::tls,
) {
    interface Listener {
        /** Connected: it can be told to play. */
        fun opened()
        /** The receiver's volume, 0 to 1. */
        fun volume(level: Double)
        fun status(s: CastStatus)
        /** The connection ended by itself (never after [close]). */
        fun closed(why: String)
    }

    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "r1os-cast-write").apply { isDaemon = true } }
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    private var opened = false
    private var requests = 0
    /** Commands on their way: request id to the caller's `seq`. */
    private val waiting = HashMap<Int, Int>()
    private var ack = 0

    /** The Default Media Receiver, once launched: its session, and where its messages go. */
    var session: String? = null
        private set
    private var transport: String? = null
    /** The item playing, in the receiver's numbering. */
    private var media: Int? = null
    private var loading: Pair<CastItem, Int>? = null
    private var loadRequest = -1
    /** A load let go of before it was answered: its item is stopped once it has a number. */
    private var unwanted = -1
    private var launchRequest = -1
    /** Commands given while the item loads: they go once it has. */
    private val later = ArrayList<() -> Unit>()

    fun open() {
        Thread({
            val why = try {
                val s = connect(address, port)
                socket = s
                if (closed) s.close()
                post {
                    if (closed) return@post
                    send(RECEIVER, CONNECTION, JSONObject().put("type", "CONNECT"))
                    request(RECEIVER, RECEIVER_NS, JSONObject().put("type", "GET_STATUS"))
                }
                writer.scheduleWithFixedDelay({ write(message(RECEIVER, HEARTBEAT, JSONObject().put("type", "PING"))) }, PING_S, PING_S, TimeUnit.SECONDS)
                val input = s.getInputStream()
                while (true) {
                    val m = CastWire.read(input) ?: break
                    post { if (!closed) receive(m) }
                }
                "it hung up"
            } catch (e: RejectedExecutionException) {
                "closed"
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            post {
                if (closed) return@post
                close()
                on.closed(why)
            }
        }, "r1os-cast-read").apply { isDaemon = true }.start()
    }

    /** Hangs up, after what's already said. What's playing there plays on: [quit] first to end it. */
    fun close() {
        if (closed) return
        closed = true
        runCatching { writer.execute { runCatching { socket?.close() } } }
        writer.shutdown()
    }

    // ---- commands ----------------------------------------------------------------------------------

    /** Plays [item], launching the Default Media Receiver if it isn't up. */
    fun load(item: CastItem, seq: Int) {
        media = null
        later.clear()
        loading = item to seq
        loadRequest = -1
        // The new item takes the old one's place by itself.
        unwanted = -1
        if (transport != null) sendLoad()
        else if (launchRequest < 0) launchRequest = request(RECEIVER, RECEIVER_NS, JSONObject().put("type", "LAUNCH").put("appId", APP))
    }

    fun play(seq: Int) = command(seq, "PLAY")
    fun pause(seq: Int) = command(seq, "PAUSE")
    fun seek(position: Long, seq: Int) = command(seq, "SEEK") { put("currentTime", position / 1000.0) }

    /** Stops the item; the receiver's app stays up for the next one. */
    fun unload() {
        val m = media
        val t = transport
        if (loadRequest >= 0) unwanted = loadRequest
        media = null
        loading = null
        loadRequest = -1
        later.clear()
        if (m != null && t != null) request(t, MEDIA, JSONObject().put("type", "STOP").put("mediaSessionId", m))
    }

    /** Ends the receiver's app, if it's the one launched here: the device goes back to its own screen. */
    fun quit() {
        val s = session ?: return
        forget()
        request(RECEIVER, RECEIVER_NS, JSONObject().put("type", "STOP").put("sessionId", s))
    }

    fun setVolume(level: Double) {
        request(RECEIVER, RECEIVER_NS, JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("level", level.coerceIn(0.0, 1.0))))
    }

    /** Before [open], after a lost connection: takes up what the last one was playing, if it's still there ([CastStatus] says either way). */
    fun rejoin(old: String, item: Int, acked: Int) {
        ack = acked
        rejoining = old to item
    }

    /** What [rejoin] needs, while something plays. */
    val playing: Pair<String, Int>? get() = session?.let { s -> media?.let { s to it } }
    private var rejoining: Pair<String, Int>? = null

    private fun command(seq: Int, type: String, more: JSONObject.() -> Unit = {}) {
        if (loading != null) {
            later += { command(seq, type, more) }
            return
        }
        val m = media
        val t = transport
        if (m == null || t == null) {
            ack = seq
            on.status(CastStatus("stopped", 0, 0, ack))
            return
        }
        request(t, MEDIA, JSONObject().put("type", type).put("mediaSessionId", m).apply(more), seq)
    }

    private fun sendLoad() {
        val (item, seq) = loading ?: return
        val t = transport ?: return
        val about = JSONObject().put("metadataType", 0).put("title", item.title).put("subtitle", item.subtitle)
        if (item.artwork.isNotEmpty()) about.put("images", JSONArray().put(JSONObject().put("url", item.artwork)))
        val what = JSONObject().put("contentId", item.url).put("contentType", item.type).put("streamType", "BUFFERED").put("metadata", about)
        loadRequest = request(t, MEDIA, JSONObject().put("type", "LOAD").put("media", what).put("autoplay", item.play).put("currentTime", item.position / 1000.0), seq)
    }

    // ---- what it says --------------------------------------------------------------------------------

    private fun receive(m: CastMessage) {
        val p = runCatching { JSONObject(m.payload) }.getOrNull() ?: return
        val type = p.optString("type")
        when (m.namespace) {
            HEARTBEAT -> if (type == "PING") send(m.source, HEARTBEAT, JSONObject().put("type", "PONG"))
            CONNECTION -> if (type == "CLOSE" && m.source == transport) gone()
            RECEIVER_NS -> receiver(type, p)
            MEDIA -> if (m.source == transport) media(type, p)
        }
    }

    private fun receiver(type: String, p: JSONObject) {
        if (type == "LAUNCH_ERROR") {
            launchRequest = -1
            fail()
            return
        }
        if (type != "RECEIVER_STATUS") return
        val status = p.optJSONObject("status") ?: return
        status.optJSONObject("volume")?.optDouble("level")?.let { if (it.isFinite()) on.volume(it) }
        val apps = status.optJSONArray("applications")
        val app = (0 until (apps?.length() ?: 0)).mapNotNull { apps?.optJSONObject(it) }.firstOrNull { it.optString("appId") == APP }
        if (!opened) {
            opened = true
            val old = rejoining
            rejoining = null
            if (old != null) {
                if (app != null && app.optString("sessionId") == old.first) {
                    join(app)
                    media = old.second
                    transport?.let { request(it, MEDIA, JSONObject().put("type", "GET_STATUS")) }
                } else {
                    on.status(CastStatus("stopped", 0, 0, ack))
                }
            }
            on.opened()
            return
        }
        val answer = launchRequest >= 0 && p.optInt("requestId") == launchRequest
        when {
            launchRequest >= 0 && app != null && app.optString("transportId").isNotEmpty() -> {
                launchRequest = -1
                join(app)
                sendLoad()
            }
            // It answered, and the app isn't up: it won't be.
            answer -> {
                launchRequest = -1
                fail()
            }
            session != null && app?.optString("sessionId") != session -> gone()
        }
    }

    private fun join(app: JSONObject) {
        session = app.optString("sessionId")
        transport = app.optString("transportId").also { send(it, CONNECTION, JSONObject().put("type", "CONNECT")) }
    }

    private fun media(type: String, p: JSONObject) {
        val id = p.optInt("requestId")
        val seq = waiting.remove(id)
        if (id != 0 && id == unwanted) {
            unwanted = -1
            val s = first(p)
            if (type == "MEDIA_STATUS" && s != null) transport?.let { request(it, MEDIA, JSONObject().put("type", "STOP").put("mediaSessionId", s.optInt("mediaSessionId"))) }
            return
        }
        if (loading != null) {
            // Only the load's own answer counts: the rest is still about the item before.
            if (id == 0 || id != loadRequest) return
            loading = null
            loadRequest = -1
            ack = seq ?: ack
            val s = first(p)
            if (type != "MEDIA_STATUS" || s == null) {
                later.clear()
                on.status(CastStatus("error", 0, 0, ack))
                return
            }
            media = s.optInt("mediaSessionId")
            tell(s)
            val go = ArrayList(later)
            later.clear()
            go.forEach { it() }
            return
        }
        if (seq != null) ack = maxOf(ack, seq)
        val mine = media ?: return
        val s = first(p)
        if (type == "MEDIA_STATUS" && s == null) {
            // Nothing's on any more.
            media = null
            on.status(CastStatus("stopped", 0, 0, ack))
            return
        }
        if (type != "MEDIA_STATUS" || s == null) {
            // A command it couldn't do (paused already): what it's really doing says so.
            if (seq != null) transport?.let { request(it, MEDIA, JSONObject().put("type", "GET_STATUS")) }
            return
        }
        val which = s.optInt("mediaSessionId")
        when {
            which == mine -> tell(s)
            // Another phone gave it something else to play.
            which > mine -> {
                media = null
                on.status(CastStatus("stopped", 0, 0, ack))
            }
        }
    }

    private fun first(p: JSONObject): JSONObject? = p.optJSONArray("status")?.optJSONObject(0)

    private fun tell(s: JSONObject) {
        val state = when (s.optString("playerState")) {
            "PLAYING" -> "playing"
            "PAUSED" -> "paused"
            "BUFFERING" -> "buffering"
            "IDLE" -> when (s.optString("idleReason")) {
                "FINISHED" -> "ended"
                "ERROR" -> "error"
                "CANCELLED", "INTERRUPTED" -> "stopped"
                else -> "loading"
            }
            else -> "loading"
        }
        if (state == "ended" || state == "error" || state == "stopped") media = null
        fun ms(seconds: Double) = if (seconds.isNaN() || seconds < 0) 0L else (seconds * 1000).toLong()
        on.status(CastStatus(state, ms(s.optDouble("currentTime")), ms(s.optJSONObject("media")?.optDouble("duration") ?: 0.0), ack))
    }

    private fun fail() {
        val seq = loading?.second ?: return
        loading = null
        later.clear()
        ack = seq
        on.status(CastStatus("error", 0, 0, ack))
    }

    /** Its app closed (someone stopped it, or cast something else). */
    private fun gone() {
        val had = media != null || loading != null
        loading?.let { ack = it.second }
        forget()
        if (had) on.status(CastStatus("stopped", 0, 0, ack))
    }

    private fun forget() {
        session = null
        transport = null
        media = null
        loading = null
        loadRequest = -1
        unwanted = -1
        later.clear()
    }

    // ---- sending -------------------------------------------------------------------------------------

    private fun request(to: String, namespace: String, body: JSONObject, seq: Int? = null): Int {
        val id = ++requests
        if (seq != null) waiting[id] = seq
        send(to, namespace, body.put("requestId", id))
        return id
    }

    private fun message(to: String, namespace: String, body: JSONObject) = CastMessage(SENDER, to, namespace, body.toString())

    private fun send(to: String, namespace: String, body: JSONObject) {
        val m = message(to, namespace, body)
        runCatching { writer.execute { write(m) } }
    }

    private fun write(m: CastMessage) {
        try {
            socket?.getOutputStream()?.run { write(CastWire.encode(m)); flush() }
        } catch (e: IOException) {
            // The reader ends too, and says so.
            runCatching { socket?.close() }
        }
    }

    companion object {
        /** Google's Default Media Receiver. */
        private const val APP = "CC1AD845"
        private const val SENDER = "sender-0"
        private const val RECEIVER = "receiver-0"
        private const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        private const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val RECEIVER_NS = "urn:x-cast:com.google.cast.receiver"
        private const val MEDIA = "urn:x-cast:com.google.cast.media"
        private const val PING_S = 5L
        private const val CONNECT_MS = 5_000
        /** Three pings unanswered: it's gone. */
        private const val SILENCE_MS = 16_000

        /**
         * TLS to a receiver. Each has a certificate it signed itself, so there's nothing to check it against: this keeps
         * others on the Wi-Fi from reading along, and doesn't prove which device it is. Only for Cast, never for the web.
         */
        private fun tls(address: InetAddress, port: Int): Socket {
            val any = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(address, port), CONNECT_MS)
                plain.soTimeout = SILENCE_MS
                val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), SecureRandom()) }
                return context.socketFactory.createSocket(plain, address.hostAddress, port, true)
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e
            }
        }
    }
}
