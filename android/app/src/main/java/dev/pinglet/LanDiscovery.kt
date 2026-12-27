package dev.pinglet

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ext.SdkExtensions
import java.net.Inet4Address

/** Short discovery windows while disconnected. The TLS pin authenticates the result. */
class LanDiscovery(context: Context, private val found: (String) -> Unit) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private var generation = 0
    private var resolving = false
    @Synchronized fun start(fingerprint: String) {
        if (listener != null) return
        val id = ++generation
        val expected = "Pinglet-" + fingerprint.take(16)
        val callback = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) { stop(id) }
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            @Suppress("DEPRECATION")
            override fun onServiceFound(info: NsdServiceInfo) {
                synchronized(this@LanDiscovery) {
                    if (id != generation || resolving || info.serviceName != expected) return
                    resolving = true
                    try {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(service: NsdServiceInfo, error: Int) {
                                synchronized(this@LanDiscovery) { if (id == generation) resolving = false }
                            }
                            override fun onServiceResolved(service: NsdServiceInfo) {
                                synchronized(this@LanDiscovery) {
                                    if (id != generation) return
                                    resolving = false
                                    val host = service.host as? Inet4Address ?: return
                                    if (service.port == 47831) found("wss://${host.hostAddress}:47831/ws")
                                }
                            }
                        })
                    } catch (_: RuntimeException) { resolving = false }
                }
            }
        }
        try {
            val needsLock = Build.VERSION.SDK_INT < 33 ||
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) < 7
            if (needsLock) {
                val wifi = app.getSystemService(WifiManager::class.java)
                lock = wifi.createMulticastLock("Pinglet discovery").apply { setReferenceCounted(false); acquire() }
            }
            listener = callback
            nsd.discoverServices("_pinglet._tcp.", NsdManager.PROTOCOL_DNS_SD, callback)
            handler.postDelayed({ stop(id) }, 15_000)
        } catch (_: RuntimeException) { stop(id) }
    }
    @Synchronized private fun stop(id: Int) { if (id == generation) stop() }
    @Synchronized fun stop() {
        generation++
        val current = listener
        listener = null
        resolving = false
        if (current != null) try { nsd.stopServiceDiscovery(current) } catch (_: RuntimeException) {}
        lock?.let { if (it.isHeld) it.release() }
        lock = null
    }
}
