package dev.r1os.host.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaController
import android.media.session.MediaSession
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import kotlin.math.roundToInt

/**
 * Playing Android apps' media on a Cast device (a Chromecast, a Nest Hub, a speaker), picked in Settings › Cast. The
 * device fetches the media itself: the R1 only tells it what to play, so it costs little battery.
 *
 * An app takes part through its media session, with nothing to link against (web/src/docs/content/android.md has the
 * contract):
 *
 * - **It says it can,** with [SUPPORTED] in its session's extras.
 * - **r1os tells it** (session commands, which only a controller Android trusts with every app's media can send): [CONNECT]
 *   when its sound should go to the device, [STATUS] as the device plays, and [DISCONNECT] when it's over.
 * - **It asks** with session events: [LOAD], [PLAY], [PAUSE], [SEEK], [UNLOAD]. Each has a `seq`, and a status the last one
 *   the device had answered, so the app can pass over what's older than its last ask.
 *
 * So the app stays in charge of its queue and its place, and the glance screen's controls work as ever. Main thread only.
 *
 * The connection is open only while something's on the device (and for [IDLE_MS] after, or [PAUSED_MS] paused). The CPU and Wi-Fi are held awake
 * only while it plays. The device picked is forgotten when the host restarts: nothing starts in the living room by surprise.
 */
object Cast {
    const val SUPPORTED = "dev.r1os.cast.SUPPORTED"
    const val CONNECT = "dev.r1os.cast.CONNECT"
    const val STATUS = "dev.r1os.cast.STATUS"
    const val DISCONNECT = "dev.r1os.cast.DISCONNECT"
    const val LOAD = "dev.r1os.cast.LOAD"
    const val PLAY = "dev.r1os.cast.PLAY"
    const val PAUSE = "dev.r1os.cast.PAUSE"
    const val SEEK = "dev.r1os.cast.SEEK"
    const val UNLOAD = "dev.r1os.cast.UNLOAD"

    private const val TAG = "r1os"
    private const val IDLE_MS = 30_000L
    /** Paused this long, it's let go of: an open connection has a ping every 5 s. The app loads it again to go on. */
    private const val PAUSED_MS = 10 * 60_000L
    /** An item that hasn't answered by then won't. */
    private const val LOAD_MS = 30_000L
    /** Between tries to get a lost connection back while something plays. */
    private val RETRY_MS = longArrayOf(500, 2_000, 4_000, 8_000, 15_000)
    /** The volume's steps, as the overlay shows it. */
    const val VOLUME_MAX = 20

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var started = false

    /** The device picked, once it has answered. */
    var device: CastDevice? = null
        private set
    /** The one being connected to for the first time. */
    var connecting: CastDevice? = null
        private set
    /** The device's volume, 0 to [VOLUME_MAX], once it has said. */
    var volume: Int? = null
        private set
    /** What the device is doing: [CastStatus]'s states, or "" for nothing. */
    var state = ""
        private set
    /** Something of ours is on it (hold + wheel turns its volume then). */
    val busy get() = device != null && state in setOf("loading", "playing", "buffering", "paused")

    private var client: CastClient? = null
    private var ready = false
    /** Asked for before the connection was open. */
    private val pending = ArrayList<(CastClient) -> Unit>()
    private var tries = 0
    private var ack = 0
    /** Whose media is on the device. */
    private var owner: Follower? = null
    private val apps = LinkedHashMap<MediaSession.Token, Follower>()
    private val listeners = mutableListOf<() -> Unit>()
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
    }

    /** [f] runs when anything shown changes; the returned function stops it. */
    fun onChange(f: () -> Unit): () -> Unit {
        listeners += f
        return { listeners -= f }
    }

    private fun changed() = listeners.toList().forEach { it() }

    // ---- picking a device ----------------------------------------------------------------------------

    /** Why the last device picked didn't work, for the page to say. */
    var problem: String? = null
        private set

    fun pick(d: CastDevice) {
        if (device?.id == d.id || !started) return
        stop()
        // The same device again: what it's to play next takes the old item's place.
        farewell?.takeIf { it.device.id == d.id }?.cancel()
        connecting = d
        open(d)
        changed()
    }

    /** Back to the R1: the device stops, and the apps have their sound back, paused. */
    fun stop() {
        val was = device
        // The connection is down: the device plays on, and hears it once it can be reached.
        val left = if (ready) null else again
        end()
        if (was != null && left != null) {
            farewell?.cancel()
            farewell = Farewell(was, left).also { it.go.run() }
        }
    }

    private fun end() {
        val was = device
        client?.quit()
        hangUp()
        problem = null
        connecting = null
        device = null
        volume = null
        owner = null
        set("")
        if (was != null) apps.values.filter { it.supported }.forEach { it.tell(DISCONNECT) }
        changed()
    }

    private fun lost(why: String) {
        end()
        problem = why
        changed()
    }

    private var farewell: Farewell? = null

    /** Ends what a device was playing when its connection was lost, on a connection of its own, in as many tries as any. */
    private class Farewell(val device: CastDevice, private val item: Pair<String, Int>) : CastClient.Listener {
        private var client: CastClient? = null
        private var tries = 0
        val go = Runnable {
            client = CastClient(device.address, device.port, { main.post(it) }, this).also {
                it.rejoin(item.first, item.second, 0)
                it.open()
            }
        }

        override fun opened() {
            client?.quit()
            cancel()
        }
        override fun volume(level: Double) {}
        override fun status(s: CastStatus) {}
        override fun closed(why: String) {
            client = null
            if (tries < RETRY_MS.size) main.postDelayed(go, RETRY_MS[tries++]) else cancel()
        }

        fun cancel() {
            main.removeCallbacks(go)
            client?.close()
            client = null
            if (farewell === this) farewell = null
        }
    }

    // ---- the connection --------------------------------------------------------------------------------

    private fun open(d: CastDevice, rejoin: Pair<String, Int>? = null) {
        main.removeCallbacks(idle)
        ready = false
        lateinit var c: CastClient
        c = CastClient(d.address, d.port, { main.post(it) }, object : CastClient.Listener {
            override fun opened() { if (client === c) onOpened(d, c) }
            override fun volume(level: Double) {
                if (client !== c) return
                this@Cast.volume = (level * VOLUME_MAX).roundToInt().coerceIn(0, VOLUME_MAX)
                changed()
            }
            override fun status(s: CastStatus) { if (client === c) onStatus(s) }
            override fun closed(why: String) { if (client === c) onClosed(d, c, why) }
        })
        client = c
        if (rejoin != null) c.rejoin(rejoin.first, rejoin.second, ack)
        c.open()
    }

    private fun onOpened(d: CastDevice, c: CastClient) {
        ready = true
        tries = 0
        again = null
        val first = device == null
        device = d
        connecting = null
        val go = ArrayList(pending)
        pending.clear()
        go.forEach { it(c) }
        if (first) apps.values.filter { it.supported }.forEach { it.connect(d) }
        rest()
        changed()
    }

    private fun onClosed(d: CastDevice, c: CastClient, why: String) {
        Log.i(TAG, "cast: the connection ended ($why)")
        val playing = c.playing
        client = null
        ready = false
        when {
            // It never answered.
            device == null -> lost("couldn't reach ${d.name}")
            // Nothing on it, or paused: opened again when it's needed.
            pending.isEmpty() && state != "playing" && state != "buffering" -> {
                if (busy) onStatus(CastStatus("stopped", 0, 0, ack))
            }
            tries < RETRY_MS.size -> {
                // Kept for each try: a try that fails has nothing playing of its own.
                if (playing != null) again = playing
                main.postDelayed(retry, RETRY_MS[tries++])
            }
            else -> lost("lost ${d.name}")
        }
    }

    private var again: Pair<String, Int>? = null
    private val retry = Runnable {
        val d = device
        if (d != null && client == null) open(d, again)
    }

    private fun hangUp() {
        main.removeCallbacks(idle)
        main.removeCallbacks(retry)
        main.removeCallbacks(late)
        pending.clear()
        client?.close()
        client = null
        ready = false
        tries = 0
        again = null
        ack = 0
    }

    /** Runs [f] on the open connection, opening one first if there's none. */
    private fun ask(f: (CastClient) -> Unit) {
        val d = device ?: return
        val c = client
        if (c != null && ready) f(c)
        else {
            pending += f
            // One on its way, or a retry waiting its turn, runs it.
            if (c == null && !main.hasCallbacks(retry)) open(d)
        }
    }

    /** Takes our item off the device: now, or first thing once a lost connection is back (it would be taken up again otherwise). */
    private fun unload() {
        pending.clear()
        if (ready) client?.unload()
        else if (client != null || main.hasCallbacks(retry)) pending += { it.unload() }
    }

    /**
     * Nothing on the device, or it's paused: its app closes and the connection ends in a while (an episode's end is often
     * another's start).
     */
    private fun rest() {
        main.removeCallbacks(idle)
        if (!busy) main.postDelayed(idle, IDLE_MS)
        else if (state == "paused") main.postDelayed(idle, PAUSED_MS)
    }

    private val idle = Runnable {
        if (state == "paused") onStatus(CastStatus("stopped", 0, 0, ack))
        if (!busy && device != null) {
            hold(false)
            client?.quit()
            hangUp()
        }
    }

    // ---- what's on it ----------------------------------------------------------------------------------

    private fun onStatus(s: CastStatus) {
        ack = s.ack
        main.removeCallbacks(late)
        if (s.state == "loading") main.postDelayed(late, LOAD_MS)
        val to = owner
        set(s.state)
        to?.tell(STATUS, Bundle().apply {
            putString("state", s.state)
            putLong("position", s.position)
            putLong("duration", s.duration)
            putInt("seq", s.ack)
        })
        rest()
    }

    private val late = Runnable {
        if (state == "loading") {
            unload()
            onStatus(CastStatus("error", 0, 0, owner?.seq ?: ack))
        }
    }

    private fun set(s: String) {
        val now = if (s == "ended" || s == "stopped" || s == "error") "" else s
        // At an item's end the app needs the CPU to find the next: held until then, or until [idle].
        if (s != "ended") hold(now == "playing" || now == "buffering" || now == "loading")
        if (now == state) return
        state = now
        changed()
    }

    private fun hold(on: Boolean) {
        if (on == (cpu != null)) return
        if (on) {
            cpu = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "r1os:cast").apply { acquire() }
            @Suppress("DEPRECATION")
            wifi = app.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "r1os:cast").apply { acquire() }
            CastService.start(app)
        } else {
            cpu?.release()
            cpu = null
            wifi?.release()
            wifi = null
            CastService.stop(app)
        }
    }

    /** The device's volume, in the overlay's steps. */
    fun setVolume(level: Int) {
        val v = level.coerceIn(0, VOLUME_MAX)
        volume = v
        ask { it.setVolume(v.toDouble() / VOLUME_MAX) }
    }

    // ---- the apps --------------------------------------------------------------------------------------

    /** The media sessions there are now (MediaSessions hears of each change). */
    fun follow(list: List<MediaController>) {
        if (!started) return
        val now = list.associateBy { it.sessionToken }
        for ((token, f) in apps.toList()) {
            if (token in now) continue
            runCatching { f.controller.unregisterCallback(f) }
            apps.remove(token)
            // The app's gone, or finished: so is what it had on.
            if (owner === f) leave()
        }
        for ((token, c) in now) {
            if (token in apps) continue
            val f = Follower(c)
            apps[token] = f
            c.registerCallback(f, main)
            device?.let { if (f.supported) f.connect(it) }
        }
        changed()
    }

    private fun leave() {
        owner = null
        unload()
        // Still to be said, once the connection's back: awake until then, or until [idle].
        set(if (pending.isEmpty()) "" else "ended")
        rest()
    }

    private fun asked(f: Follower, event: String, args: Bundle) {
        if (device == null) return
        val seq = args.getInt("seq")
        if (event == LOAD) {
            val url = args.getString("url").orEmpty()
            f.seq = seq
            // The device fetches it over the network: a file or a content:// link means nothing there.
            if (Uri.parse(url).scheme?.lowercase() !in setOf("http", "https")) {
                f.tell(STATUS, Bundle().apply { putString("state", "error"); putInt("seq", seq) })
                return
            }
            val item = CastItem(
                url, args.getString("type") ?: "audio/mpeg", args.getString("title").orEmpty(), args.getString("subtitle").orEmpty(),
                args.getString("artwork").orEmpty(), args.getLong("position"), args.getBoolean("play", true),
            )
            // One device, one app: the other has to ask again.
            owner?.takeIf { it !== f }?.let { it.tell(STATUS, Bundle().apply { putString("state", "stopped"); putInt("seq", it.seq) }) }
            owner = f
            pending.clear()
            main.removeCallbacks(late)
            main.postDelayed(late, LOAD_MS)
            set("loading")
            ask { it.load(item, seq) }
            return
        }
        if (f !== owner) return
        f.seq = seq
        when (event) {
            PLAY -> ask { it.play(seq) }
            PAUSE -> ask { it.pause(seq) }
            SEEK -> { val to = args.getLong("position"); ask { it.seek(to, seq) } }
            UNLOAD -> leave()
        }
    }

    /** One app's media session. */
    private class Follower(val controller: MediaController) : MediaController.Callback() {
        var supported = able(controller.extras)
            private set
        var seq = 0

        private fun able(extras: Bundle?) = extras?.getBoolean(SUPPORTED) == true

        fun connect(d: CastDevice) = tell(CONNECT, Bundle().apply { putString("device", d.name) })

        fun tell(command: String, args: Bundle? = null) {
            runCatching { controller.sendCommand(command, args, null) }.onFailure { Log.w(TAG, "cast: ${controller.packageName}", it) }
        }

        override fun onExtrasChanged(extras: Bundle?) {
            val now = able(extras)
            if (now == supported) return
            supported = now
            if (now) device?.let { connect(it) }
            changed()
        }

        override fun onSessionEvent(event: String, extras: Bundle?) {
            if (supported && event.startsWith("dev.r1os.cast.")) asked(this, event, extras ?: Bundle())
        }
    }
}

/**
 * Keeps the host in the foreground while a Cast device plays, so Android lets it use the network with the screen off. Its
 * notification has nowhere to show (the R1 has no status bar, ADR-0014).
 */
class CastService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Casting", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(Cast.device?.name ?: "Casting")
            .setOngoing(true)
            .build()
        try {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: RuntimeException) {
            Log.w("r1os", "cast service: not in the foreground", e)
            stopSelf()
        }
        up = true
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        up = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "cast"
        private const val ID = 3
        /** Android ends the process if a service asked for goes before it was in the foreground: it's stopped after. */
        private var wanted = false
        private var up = false

        fun start(context: Context) {
            wanted = true
            runCatching { context.startForegroundService(Intent(context, CastService::class.java)) }
                .onFailure { Log.w("r1os", "cast service: start", it) }
        }

        fun stop(context: Context) {
            wanted = false
            if (up) runCatching { context.stopService(Intent(context, CastService::class.java)) }
        }
    }
}
