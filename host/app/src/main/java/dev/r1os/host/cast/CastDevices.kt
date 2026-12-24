package dev.r1os.host.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress

/** A Cast receiver on this Wi-Fi. `screen`: it has one (a TV, a Nest Hub), not only a speaker. */
data class CastDevice(val id: String, val name: String, val model: String, val address: InetAddress, val port: Int, val screen: Boolean)

/**
 * The Cast receivers on this Wi-Fi, found with Android's own mDNS (NsdManager). It looks only while Settings › Cast is on
 * screen, for 12 s at a time, as Bluetooth does (battery first). Main thread only.
 */
object CastDevices {
    private const val TAG = "r1os"
    private const val TYPE = "_googlecast._tcp"
    private const val SCAN_MS = 12_000L

    private val main = Handler(Looper.getMainLooper())
    private var nsd: NsdManager? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val found = LinkedHashMap<String, CastDevice>()
    /** Android resolves one at a time. */
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var changed: () -> Unit = {}

    val scanning get() = listener != null
    val all: List<CastDevice> get() = found.values.sortedBy { it.name.lowercase() }

    /** Looks for 12 s; [onChange] runs when something's found, and when it stops looking. */
    fun scan(context: Context, onChange: () -> Unit) {
        stop()
        changed = onChange
        found.clear()
        val m = nsd ?: context.applicationContext.getSystemService(NsdManager::class.java)?.also { nsd = it } ?: return
        val l = object : NsdManager.DiscoveryListener {
            private fun mine(f: () -> Unit) = main.post { if (listener === this) f() }
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                Log.w(TAG, "cast: can't look for devices ($error)")
                mine { listener = null; changed() }
            }
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { mine { queue += info; next() } }
            override fun onServiceLost(info: NsdServiceInfo) {
                mine { if (found.values.removeAll { it.id == info.serviceName }) changed() }
            }
        }
        listener = l
        runCatching { m.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure {
            Log.w(TAG, "cast: can't look for devices", it)
            listener = null
        }
        main.postDelayed(end, SCAN_MS)
        changed()
    }

    private val end = Runnable { stop(); changed() }

    fun stop() {
        main.removeCallbacks(end)
        queue.clear()
        val l = listener ?: return
        listener = null
        runCatching { nsd?.stopServiceDiscovery(l) }
    }

    @Suppress("DEPRECATION") // its replacement (API 34) keeps watching each one, which this doesn't need
    private fun next() {
        if (resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        val done = { d: CastDevice? ->
            main.post {
                resolving = false
                if (d != null && scanning) { found[d.id] = d; changed() }
                next()
            }
        }
        runCatching {
            nsd?.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, error: Int) { done(null) }
                override fun onServiceResolved(i: NsdServiceInfo) { done(device(i)) }
            })
        }.onFailure { done(null) }
    }

    private fun device(i: NsdServiceInfo): CastDevice? {
        val at = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses.let { all -> all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() }
            else @Suppress("DEPRECATION") i.host
        // Its TXT record: fn is the name you gave it, md its model, ca what it can do (1: it has a screen).
        fun txt(key: String) = i.attributes[key]?.let { String(it) }.orEmpty()
        val can = txt("ca").toIntOrNull() ?: 0
        return CastDevice(i.serviceName, txt("fn").ifEmpty { i.serviceName }, txt("md"), at ?: return null, i.port, can and 1 != 0)
    }
}
