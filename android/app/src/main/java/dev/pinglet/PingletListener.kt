package dev.pinglet

import android.Manifest
import android.app.Notification
import androidx.core.app.NotificationCompat
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

class PingletListener : NotificationListenerService() {
    private lateinit var transport: LocalTransport
    private lateinit var events: EventTransport
    private var callback: TelephonyCallback? = null
    private val seen = LinkedHashMap<String, Int>()
    override fun onCreate() {
        super.onCreate()
        transport = LocalTransport.get(this)
        events = transport
    }
    override fun onListenerConnected() {
        transport.traceListener("listener connected")
        current = this
        registerCalls()
        if (!linkEnabled()) return
        // The system can rebind the listener after the foreground service was stopped.
        // Restore the transport and catch recent notifications posted during that gap.
        transport.start()
        val recent = runCatching { activeNotifications }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        recent.filter { it.postTime in (now - 120_000)..now }
            .sortedBy { it.postTime }.forEach { handleNotification(it) }
    }
    companion object {
        @Volatile private var current: PingletListener? = null
        fun refreshCallPermission() { current?.registerCalls() }
    }
    private fun registerCalls() {
        if (callback != null || checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                if (state == TelephonyManager.CALL_STATE_RINGING)
                    events.send("call", "Phone", "Incoming call", "A cellular call is ringing.")
            }
        }
        try {
            getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, cb)
            callback = cb
        } catch (_: SecurityException) { }
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        transport.traceListener("listener callback")
        handleNotification(sbn)
    }
    private fun linkEnabled(): Boolean {
        val store = PairStore(this)
        return store.linkEnabled() && store.hasPair()
    }
    private fun handleNotification(sbn: StatusBarNotification) {
        if (!linkEnabled()) return
        if (sbn.packageName == packageName || sbn.packageName in PairStore(this).blocked()) {
            transport.traceListener("listener skipped by app filter")
            return
        }
        val notification = sbn.notification
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString() ?: ""
        val message = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
                ?.messages?.lastOrNull()?.text?.toString()
        }.getOrNull()
        val body = message ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n") ?: ""
        if (NotificationPolicy.isProgress(notification.category,
                extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0),
                extras.getInt(Notification.EXTRA_PROGRESS, 0),
                extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false), title, body)) {
            transport.traceListener("listener skipped progress")
            return
        }
        transport.recordCapture()
        val hash = 31 * title.hashCode() + body.hashCode()
        if (seen[sbn.key] == hash) return
        seen[sbn.key] = hash
        if (seen.size > 256) seen.remove(seen.keys.first())
        // A notification can arrive after Android recreated this listener process.
        // Queue start before send on the transport's serial worker.
        transport.start()
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }
            .getOrDefault(sbn.packageName)
        events.send("notification", label, title.ifBlank { label }, body, sbn.packageName)
    }
    private fun cleanup(clearSeen: Boolean = true) {
        callback?.let { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(it) }
        callback = null
        if (clearSeen) seen.clear()
    }
    override fun onListenerDisconnected() { transport.traceListener("listener disconnected"); current = null; cleanup(false) }
    override fun onDestroy() { if (current === this) current = null; cleanup(); super.onDestroy() }
}
