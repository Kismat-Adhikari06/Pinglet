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
    fun send(kind: String, appName: String, title: String, body: String)
}

/** Event transport. TLS terminates only at the QR-pinned Windows peer. */
class LocalTransport(context: Context) : EventTransport {
    companion object {
        @Volatile private var instance: LocalTransport? = null
        fun get(context: Context): LocalTransport = instance ?: synchronized(this) {
            instance ?: LocalTransport(context.applicationContext).also { instance = it }
        }
    }
    private val app = context.applicationContext
    private val store = PairStore(app)
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var socket: WebSocket? = null
    private var client: OkHttpClient? = null
    private var retry: ScheduledFuture<*>? = null
    private var active = false
    private var connected = false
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
    val captured = MutableStateFlow(0)
    val queued = MutableStateFlow(0)
    fun recordCapture() { captured.update { it + 1 } }
    private var testPending = false
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            worker.execute { if (active && wifi != network) { wifi = network; restart() } }
        }
        override fun onLost(network: Network) {
            worker.execute { if (wifi == network) { wifi = null; discovery.stop(); close() } }
        }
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
            }
            restart()
        }
    }
    fun stop() {
        worker.execute {
            if (active) connectivity.unregisterNetworkCallback(network)
            active = false
            wifi = null
            discovery.stop()
            close()
        }
    }
    private fun close() {
        generation++
        retry?.cancel(false); retry = null
        connected = false
        status.value = "Disconnected"
        socket?.cancel(); socket = null
        client?.dispatcher?.executorService?.shutdown()
        client?.connectionPool?.evictAll()
        client = null
    }
    private fun restart() { discovery.stop(); candidateUrl = null; close(); attempt = 0; if (active) connect() }
    private fun connect() {
        val localNetwork = wifi ?: return
        val pair = store.load() ?: return
        val endpoint = candidateUrl ?: pair.getString("url")
        status.value = "Connecting"
        val id = ++generation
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
            val http = OkHttpClient.Builder().socketFactory(localNetwork.socketFactory)
                .followRedirects(false).followSslRedirects(false).sslSocketFactory(ssl.socketFactory, trust)
                // The QR pins the complete certificate, including when the LAN IP changes.
                .hostnameVerifier { _, _ -> true }.connectTimeout(10, TimeUnit.SECONDS)
                .build()
            client = http
            val req = Request.Builder().url(endpoint)
                .header("Authorization", "Bearer " + pair.getString("token")).build()
            socket = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    worker.execute { if (id == generation) {
                        connected = true; attempt = 0; status.value = "Connected"
                        discovery.stop()
                        if (endpoint != pair.optString("url")) {
                            pair.put("url", endpoint)
                            store.save(pair.toString())
                        }
                        candidateUrl = null
                        if (testPending) { testPending = false; sendTestNow() }
                    } else webSocket.cancel() }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    worker.execute { if (id == generation) failed() }
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    worker.execute { if (id == generation) failed() }
                }
            })
        } catch (_: Exception) { failed() }
    }
    private fun failed() {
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
    override fun send(kind: String, appName: String, title: String, body: String) {
        val data = JSONObject().put("v", 1).put("kind", kind)
            .put("app", appName.take(120)).put("title", title.take(240)).put("body", body.take(2000)).toString()
        worker.execute {
            if (connected && socket?.send(data) == true) queued.update { it + 1 }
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
