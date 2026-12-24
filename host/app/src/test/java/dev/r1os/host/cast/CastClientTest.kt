package dev.r1os.host.cast

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** [CastClient] with a pretend receiver on the other end of a plain socket. */
class CastClientTest {
    private val loop = Executors.newSingleThreadExecutor()
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val said = LinkedBlockingQueue<String>()
    private val heard = LinkedBlockingQueue<Pair<CastMessage, JSONObject>>()
    private lateinit var there: Socket
    private lateinit var client: CastClient

    private val item = CastItem("https://example.com/a.mp3", "audio/mpeg", "Episode", "Podcast", "", 12_500, true)

    private fun start(before: CastClient.() -> Unit = {}) {
        client = CastClient(server.inetAddress, server.localPort, { loop.execute(it) }, object : CastClient.Listener {
            override fun opened() { said += "opened" }
            override fun volume(level: Double) { said += "volume $level" }
            override fun status(s: CastStatus) { said += "${s.state} ${s.position} ${s.duration} ${s.ack}" }
            override fun closed(why: String) { said += "closed" }
        }, connect = { a, p -> Socket(a, p) })
        client.before()
        client.open()
        there = server.accept()
        Thread {
            runCatching {
                while (true) {
                    val m = CastWire.read(there.getInputStream()) ?: break
                    val body = JSONObject(m.payload)
                    if (body.optString("type") != "PING") heard += m to body
                }
            }
        }.start()
        expect("CONNECT")
    }

    @After
    fun end() {
        loop.execute { client.close() }
        loop.shutdown()
        server.close()
    }

    private fun on(f: CastClient.() -> Unit) = loop.execute { client.f() }
    private fun expect(type: String): Pair<CastMessage, JSONObject> {
        val next = heard.poll(3, TimeUnit.SECONDS) ?: throw AssertionError("$type never came")
        assertEquals(type, next.second.getString("type"))
        return next
    }
    private fun told(what: String) = assertEquals(what, said.poll(3, TimeUnit.SECONDS))
    private fun quiet() = assertEquals(null, said.poll(200, TimeUnit.MILLISECONDS))

    private fun say(from: String, namespace: String, body: JSONObject) {
        there.getOutputStream().write(CastWire.encode(CastMessage(from, "sender-0", "urn:x-cast:com.google.cast.$namespace", body.toString())))
    }
    private fun receiver(request: Int, vararg sessions: String) = say("receiver-0", "receiver", JSONObject().put("type", "RECEIVER_STATUS").put("requestId", request).put("status",
        JSONObject().put("volume", JSONObject().put("level", 0.5)).put("applications", JSONArray(sessions.map { JSONObject().put("appId", "CC1AD845").put("sessionId", it).put("transportId", "t-$it") }))))
    private fun media(request: Int, state: String, at: Double = 0.0, id: Int = 1, why: String? = null) = say("t-s", "media", JSONObject().put("type", "MEDIA_STATUS").put("requestId", request).put("status",
        JSONArray().put(JSONObject().put("mediaSessionId", id).put("playerState", state).put("currentTime", at).put("media", JSONObject().put("duration", 60.0)).put("idleReason", why))))
    private val Pair<CastMessage, JSONObject>.id get() = second.getInt("requestId")

    private fun opened() {
        start()
        receiver(expect("GET_STATUS").id)
        told("volume 0.5")
        told("opened")
    }

    private fun playing() {
        opened()
        on { load(item, 1) }
        val launch = expect("LAUNCH")
        assertEquals("CC1AD845", launch.second.getString("appId"))
        receiver(launch.id, "s")
        told("volume 0.5")
        assertEquals("t-s", expect("CONNECT").first.destination)
        val load = expect("LOAD")
        assertEquals(12.5, load.second.getDouble("currentTime"), 0.0)
        assertTrue(load.second.getBoolean("autoplay"))
        assertEquals("https://example.com/a.mp3", load.second.getJSONObject("media").getString("contentId"))
        media(load.id, "PLAYING", 12.5)
        told("playing 12500 60000 1")
    }

    @Test
    fun `launches, loads and plays`() = playing()

    @Test
    fun `a status from before a command doesn't answer it`() {
        playing()
        on { pause(2) }
        val pause = expect("PAUSE")
        media(0, "PLAYING", 13.0)
        told("playing 13000 60000 1")
        media(pause.id, "PAUSED", 13.0)
        told("paused 13000 60000 2")
    }

    @Test
    fun `the item before says nothing about the next`() {
        playing()
        on { load(item, 2); seek(30_000, 3) }
        val load = expect("LOAD")
        media(0, "IDLE", why = "INTERRUPTED")
        quiet()
        media(load.id, "PLAYING", id = 2)
        told("playing 0 60000 2")
        val seek = expect("SEEK")
        assertEquals(2, seek.second.getInt("mediaSessionId"))
        assertEquals(30.0, seek.second.getDouble("currentTime"), 0.0)
    }

    @Test
    fun `ends, and has nothing to pause after`() {
        playing()
        media(0, "IDLE", why = "FINISHED")
        told("ended 0 60000 1")
        on { pause(2) }
        told("stopped 0 0 2")
    }

    @Test
    fun `an item that can't load is an error`() {
        playing()
        on { load(item, 2) }
        say("t-s", "media", JSONObject().put("type", "LOAD_FAILED").put("requestId", expect("LOAD").id))
        told("error 0 0 2")
    }

    @Test
    fun `a receiver that won't launch is an error`() {
        opened()
        on { load(item, 1) }
        say("receiver-0", "receiver", JSONObject().put("type", "LAUNCH_ERROR").put("requestId", expect("LAUNCH").id))
        told("error 0 0 1")
    }

    @Test
    fun `another app on the receiver stops it`() {
        playing()
        receiver(0)
        told("volume 0.5")
        told("stopped 0 0 1")
    }

    @Test
    fun `another phone's item stops it`() {
        playing()
        media(0, "PLAYING", id = 5)
        told("stopped 0 0 1")
    }

    @Test
    fun `a command refused is followed by the truth`() {
        playing()
        on { play(2) }
        say("t-s", "media", JSONObject().put("type", "INVALID_PLAYER_STATE").put("requestId", expect("PLAY").id))
        media(expect("GET_STATUS").id, "PLAYING", 20.0)
        told("playing 20000 60000 2")
    }

    @Test
    fun `takes up what was playing after a lost connection`() {
        start { rejoin("s", 1, 4) }
        receiver(expect("GET_STATUS").id, "s")
        told("volume 0.5")
        told("opened")
        expect("CONNECT")
        media(expect("GET_STATUS").id, "PLAYING", 40.0)
        told("playing 40000 60000 4")
    }

    @Test
    fun `says so when it's gone after a lost connection`() {
        start { rejoin("s", 1, 4) }
        receiver(expect("GET_STATUS").id, "other")
        told("volume 0.5")
        told("stopped 0 0 4")
    }

    @Test
    fun `an item let go of while it loads is stopped once it has loaded`() {
        playing()
        on { load(item, 2) }
        val load = expect("LOAD")
        on { unload() }
        media(load.id, "PLAYING", id = 2)
        assertEquals(2, expect("STOP").second.getInt("mediaSessionId"))
        quiet()
    }

    @Test
    fun `an item let go of for another isn't stopped`() {
        playing()
        on { load(item, 2) }
        val first = expect("LOAD")
        on { unload(); load(item, 3) }
        val second = expect("LOAD")
        media(first.id, "PLAYING", id = 2)
        quiet()
        media(second.id, "PLAYING", id = 3)
        told("playing 0 60000 3")
        assertEquals(null, heard.poll(200, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `can end what was playing after a lost connection`() {
        start { rejoin("s", 1, 4) }
        receiver(expect("GET_STATUS").id, "s")
        told("volume 0.5")
        told("opened")
        on { unload() }
        expect("CONNECT")
        val status = expect("GET_STATUS")
        assertEquals(1, expect("STOP").second.getInt("mediaSessionId"))
        media(status.id, "PLAYING", 40.0)
        quiet()
    }

    @Test
    fun `a volume that isn't a number is passed over`() {
        opened()
        say("receiver-0", "receiver", JSONObject().put("type", "RECEIVER_STATUS").put("requestId", 0).put("status", JSONObject().put("volume", JSONObject().put("level", JSONObject.NULL))))
        receiver(0)
        told("volume 0.5")
    }

    @Test
    fun `answers pings, and hears the receiver hang up`() {
        opened()
        say("receiver-0", "tp.heartbeat", JSONObject().put("type", "PING"))
        expect("PONG")
        there.close()
        told("closed")
    }

    @Test
    fun `quitting ends only the app it launched`() {
        playing()
        on { quit() }
        assertEquals("s", expect("STOP").second.getString("sessionId"))
        on { quit() }
        assertEquals(null, heard.poll(200, TimeUnit.MILLISECONDS))
    }
}
