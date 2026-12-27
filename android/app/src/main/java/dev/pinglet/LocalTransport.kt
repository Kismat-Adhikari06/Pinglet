package dev.pinglet

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import okhttp3.*
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

interface EventTransport {
    fun send(kind: String, appName: String, title: String, body: String, packageName: String? = null)
}

/** Event transport. TLS terminates only at the QR-pinned Windows peer. */
class LocalTransport(context: Context) : EventTransport {
    // Debug-only lifecycle diagnostics exclude endpoints, credentials and notification contents.
    private val traceLock = Any()
    private val traceLines = ArrayDeque<String>()
    private fun trace(event: String) {
        if ((app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        synchronized(traceLock) {
            if (traceLines.size >= 64) traceLines.removeFirst()
            traceLines.addLast("${android.os.SystemClock.elapsedRealtime()} $event")
            runCatching { java.io.File(app.filesDir, "link-diagnostics.txt").writeText(traceLines.joinToString("\n")) }
        }
    }
    internal fun traceListener(event: String) = trace(event)
    companion object {
        @Volatile private var instance: LocalTransport? = null
        fun get(context: Context): LocalTransport = instance ?: synchronized(this) {
            instance ?: LocalTransport(context.applicationContext).also { instance = it }
        }
    }
    private val app = context.applicationContext
    private val store = PairStore(app)
    private val icons = AppIcons(app)
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var socket: WebSocket? = null
    private var client: OkHttpClient? = null
    private var retry: ScheduledFuture<*>? = null
    private var ackTimeout: ScheduledFuture<*>? = null
    private data class Pending(val json: String, val created: Long, var sentOn: Int = -1)
    private val pending = LinkedHashMap<String, Pending>()
    private var acknowledgments = false
    private var supportsIcons = false
    private var active = false
    private var connected = false
    private var connecting = false
    private var openedAt = 0L
    private var lastUrgentAttempt = 0L
    private var attempt = 0
    private var generation = 0
    private var wifi: Network? = null
    private var candidateUrl: String? = null
    private var lastCandidateAt = 0L
    private val discovery = LanDiscovery(app) { url ->
        worker.execute {
            val pair = store.load()
            val now = android.os.SystemClock.elapsedRealtime()
            if (active && wifi != null && !connected && pair != null &&
                url != pair.optString("url") && now - lastCandidateAt > 30_000) {
                lastCandidateAt = now
                close()
                candidateUrl = url
                connect()
            }
        }
    }
    val status = MutableStateFlow("Disconnected")
    val lastIssue = MutableStateFlow("")
    val captured = MutableStateFlow(0)
    val queued = MutableStateFlow(0)
    fun recordCapture() { captured.update { it + 1 } }
    private var testPending = false
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            worker.execute {
                trace("wifi available")
                if (active && wifi != network) {
                    wifi = network
                    if (!connected && !connecting) restart()
                }
            }
        }
        override fun onLost(network: Network) {
            worker.execute {
                trace("wifi lost")
                if (active && wifi == network) {
                    wifi = findWifi()
                    // A callback can lose visibility of a network while the socket still works.
                    // Let the socket report its own failure before closing it.
                    if (!connected && !connecting) { discovery.stop(); restart() }
                }
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun findWifi(): Network? {
        fun isWifi(n: Network) = connectivity.getNetworkCapabilities(n)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        return connectivity.activeNetwork?.takeIf { isWifi(it) }
            ?: connectivity.allNetworks.firstOrNull { isWifi(it) }
    }
    private fun watchWifi() {
        active = true
        connectivity.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), network)
    }
    fun start() {
        worker.execute {
            if (!active) {
                watchWifi()
                restart()
            }
        }
    }
    fun reconnect() {
        worker.execute {
            if (!active) watchWifi()
            restart()
        }
    }
    fun stop() {
        worker.execute {
            if (active) connectivity.unregisterNetworkCallback(network)
            active = false
            pending.clear()
            wifi = null
            discovery.stop()
            close()
        }
    }
    private fun close() {
        trace("close generation=$generation connected=$connected connecting=$connecting")
        generation++
        retry?.cancel(false); retry = null
        ackTimeout?.cancel(false); ackTimeout = null
        connected = false
        connecting = false
        acknowledgments = false
        supportsIcons = false
        status.value = "Disconnected"
        socket?.cancel(); socket = null
        client?.dispatcher?.executorService?.shutdown()
        client?.connectionPool?.evictAll()
        client = null
    }
    private fun restart() { discovery.stop(); candidateUrl = null; close(); attempt = 0; if (active) connect() }
    private fun connect() {
        if (connected || connecting) return
        val localNetwork = wifi ?: findWifi()?.also { wifi = it }
        val pair = store.load() ?: return
        val endpoint = candidateUrl ?: pair.getString("url")
        status.value = "Connecting"
        connecting = true
        val id = ++generation
        trace("connect generation=$id")
        try {
            val fingerprint = pair.getString("fp")
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                    throw java.security.cert.CertificateException("Client certificate not supported")
                }
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val actual = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                        .joinToString("") { "%02x".format(it) }
                    if (!MessageDigest.isEqual(actual.toByteArray(), fingerprint.toByteArray()))
                        throw java.security.cert.CertificateException("Peer certificate mismatch")
                }
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
            val builder = OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).sslSocketFactory(ssl.socketFactory, trust)
                // The QR pins the complete certificate, including when the LAN IP changes.
                .hostnameVerifier { _, _ -> true }.connectTimeout(10, TimeUnit.SECONDS)
            // Use Android's normal routing when Wi-Fi is already the default network.
            val defaultNetwork = connectivity.activeNetwork
            if (localNetwork != null && defaultNetwork != null && defaultNetwork != localNetwork)
                builder.socketFactory(localNetwork.socketFactory)
            val http = builder.build()
            client = http
            val req = Request.Builder().url(endpoint)
                .header("Authorization", "Bearer " + pair.getString("token")).build()
            socket = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    worker.execute { if (id == generation) {
                        trace("open generation=$id")
                        connecting = false; connected = true
                        openedAt = android.os.SystemClock.elapsedRealtime()
                        status.value = "Connected"; lastIssue.value = ""
                        acknowledgments = response.header("X-Pinglet-Ack") == "1"
                        supportsIcons = response.header("X-Pinglet-Icons") == "1"
                        discovery.stop()
                        if (endpoint != pair.optString("url")) {
                            pair.put("url", endpoint)
                            store.save(pair.toString())
                        }
                        candidateUrl = null
                        flush()
                        if (testPending) { testPending = false; sendTestNow() }
                    } else webSocket.cancel() }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val ack = runCatching { JSONObject(text).getString("ack") }.getOrNull() ?: return
                    worker.execute {
                        if (id == generation) {
                            pending.remove(ack)
                            trace("delivery acknowledged generation=$id")
                            if (pending.isEmpty()) { ackTimeout?.cancel(false); ackTimeout = null }
                        }
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    worker.execute {
                        if (id == generation) {
                            trace("failure generation=$id type=${t.javaClass.simpleName} code=${response?.code ?: 0}")
                            lastIssue.value = when {
                                response?.code == 401 -> "Pairing rejected"
                                t is javax.net.ssl.SSLException -> "TLS connection failed"
                                t is java.net.SocketTimeoutException -> "Network timed out"
                                else -> "Network connection interrupted"
                            }
                            failed()
                        }
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    trace("peer closing generation=$id code=$code")
                    webSocket.close(1000, null)
                    worker.execute { if (id == generation) failed() }
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    trace("closed generation=$id code=$code")
                    worker.execute { if (id == generation) failed() }
                }
            })
        } catch (_: Exception) { failed() }
    }
    private fun failed() {
        if (connected && android.os.SystemClock.elapsedRealtime() - openedAt > 30_000) attempt = 0
        close()
        candidateUrl = null
        status.value = "Waiting to reconnect"
        val pair = store.load()
        if (!active || pair == null) return
        if (wifi != null) discovery.start(pair.getString("fp"))
        val seconds = (2L shl attempt.coerceAtMost(5)).coerceAtMost(60)
        attempt = (attempt + 1).coerceAtMost(6)
        retry = worker.schedule({ if (active) connect() }, seconds * 1000 + Random.nextLong(0, 1000), TimeUnit.MILLISECONDS)
    }
    override fun send(kind: String, appName: String, title: String, body: String, packageName: String?) {
        worker.execute {
            if (!active || store.load() == null) return@execute
            val id = UUID.randomUUID().toString()
            val data = JSONObject().put("v", 1).put("id", id).put("kind", kind)
                .put("app", appName.take(120)).put("title", title.take(240)).put("body", body.take(2000))
            packageName?.let { icons.get(it) }?.let { data.put("icon", it) }
            if (pending.size >= 16) pending.remove(pending.keys.first())
            pending[id] = Pending(data.toString(), android.os.SystemClock.elapsedRealtime())
            trace("event queued")
            val now = android.os.SystemClock.elapsedRealtime()
            if (!connected && !connecting && now - lastUrgentAttempt > 15_000) {
                lastUrgentAttempt = now
                retry?.cancel(false); retry = null
                connect()
            }
            flush()
        }
    }
    private fun flush() {
        if (!connected) return
        val now = android.os.SystemClock.elapsedRealtime()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next().value
            if (now - item.created > 90_000) { iterator.remove(); continue }
            if (item.sentOn == generation) continue
            val payload = if (supportsIcons) item.json else JSONObject(item.json).apply { remove("icon") }.toString()
            if (socket?.send(payload) != true) { failed(); return }
            if (item.sentOn == -1) queued.update { it + 1 }
            item.sentOn = generation
            if (!acknowledgments) iterator.remove()
        }
        if (acknowledgments && pending.isNotEmpty() && ackTimeout == null) {
            val id = generation
            ackTimeout = worker.schedule({
                ackTimeout = null
                if (id == generation && pending.isNotEmpty()) {
                    trace("ack timeout generation=$id")
                    lastIssue.value = "Delivery acknowledgment timed out"
                    failed()
                }
            }, 12, TimeUnit.SECONDS)
        }
    }
    private fun sendTestNow() {
        socket?.send("""{"v":1,"kind":"notification","app":"Pinglet","title":"Synthetic test","body":"Hello from Android."}""")
    }
    fun test() {
        worker.execute {
            if (connected) sendTestNow()
            else if (store.load() != null) { testPending = true; if (!active) { watchWifi(); restart() } }
        }
    }
}
