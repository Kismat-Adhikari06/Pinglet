package dev.pinglet

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.net.URI

class MainActivity : ComponentActivity() {
    private lateinit var store: PairStore
    private lateinit var transport: LocalTransport
    private var message by mutableStateOf("")
    private var listenerEnabled by mutableStateOf(false)
    private var pairingSaved by mutableStateOf(false)
    private var linkEnabled by mutableStateOf(true)
    private val scan = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@registerForActivityResult
        val valid = runCatching {
            val json = JSONObject(contents)
            val uri = URI(json.getString("url"))
            require(json.getInt("v") == 1 && uri.scheme == "wss" && uri.port == 47831 && uri.path == "/ws")
            require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null)
            require(uri.host.matches(Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")))
            require(json.getString("fp").matches(Regex("[0-9a-f]{64}")))
            require(json.getString("token").matches(Regex("[0-9a-f]{64}")))
            store.save(json.toString())
            pairingSaved = true
            store.setLinkEnabled(true)
            linkEnabled = true
            if (!BackgroundLink.start(this, reconnect = true)) message = "Open Pinglet to resume the background link."
        }.isSuccess
        message = if (valid) "Pairing saved. Check connection status." else "Invalid Pinglet QR code."
    }
    private val phonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) PingletListener.refreshCallPermission()
        message = if (granted) "Call alerts enabled." else "Phone permission denied."
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PairStore(this)
        pairingSaved = store.load() != null
        linkEnabled = store.linkEnabled()
        transport = LocalTransport.get(this)
        setContent {
            val status by transport.status.collectAsState()
            val issue by transport.lastIssue.collectAsState()
            val captured by transport.captured.collectAsState()
            val queued by transport.queued.collectAsState()
            var chooseApps by remember { mutableStateOf(false) }
            var blocked by remember { mutableStateOf(store.blocked()) }
            val apps = remember {
                packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .filter { it.activityInfo.packageName != packageName }
                    .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                    .distinctBy { it.first }.sortedBy { it.second.lowercase() }
            }
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFF7ED8D1))
                else lightColorScheme(primary = Color(0xFF126E73), background = Color(0xFFF1F5F9), surface = Color.White)
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        item {
                            Column {
                                Text("Pinglet", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                                Text("Local notification bridge", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        item {
                            val connected = status == "Connected"
                            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(
                                containerColor = if (connected) Color(0xFFCCF3E4) else Color(0xFFE2E8F0))) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(if (connected) "●  Connected to Windows" else "●  Not connected",
                                        color = if (connected) Color(0xFF116346) else Color(0xFF475569),
                                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                                    Text(if (!pairingSaved) "Scan a Windows pairing code to get started."
                                        else if (connected) "Your encrypted local link is active."
                                        else "Connection status: $status", color = Color(0xFF334155))
                                    if (!connected && issue.isNotEmpty()) Text(issue, color = Color(0xFF475569),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            Card(shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Device pairing", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                    Button(modifier = Modifier.fillMaxWidth(), onClick = {
                                        scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan the Windows Pinglet QR code").setBeepEnabled(false))
                                    }) { Text(if (pairingSaved) "Pair again" else "Pair with Windows") }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = {
                                            if (linkEnabled) { transport.test(); message = "Synthetic test requested." }
                                            else message = "Resume the background link first."
                                        }) { Text("Send test") }
                                        if (pairingSaved) OutlinedButton(onClick = {
                                            store.clear(); BackgroundLink.stop(this@MainActivity); transport.stop()
                                            pairingSaved = false; message = "Pairing removed."
                                        }) { Text("Forget") }
                                    }
                                    if (pairingSaved) {
                                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                            linkEnabled = !linkEnabled
                                            store.setLinkEnabled(linkEnabled)
                                            if (linkEnabled) {
                                                if (!BackgroundLink.start(this@MainActivity)) message = "Unable to start background link."
                                            } else {
                                                BackgroundLink.stop(this@MainActivity); transport.stop()
                                            }
                                        }) { Text(if (linkEnabled) "Pause background link" else "Resume background link") }
                                        Text("A quiet Android notification keeps the background link active.",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            Card(shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Notification access", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                    Text(if (listenerEnabled) "Enabled" else "Permission required")
                                    Text("Captured this session: $captured · Queued for Windows: $queued",
                                        style = MaterialTheme.typography.bodySmall)
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                    }) { Text("Notification access settings") }
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                        phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                                    }) { Text("Enable cellular call alerts") }
                                }
                            }
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Forwarding apps", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                Text("All apps are enabled by default. Uncheck apps to stop forwarding them.")
                                OutlinedButton(onClick = { chooseApps = !chooseApps }) { Text(if (chooseApps) "Hide apps" else "Choose apps") }
                            }
                        }
                        if (chooseApps) items(apps, key = { it.first }) { (pkg, label) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = pkg !in blocked, onCheckedChange = { checked ->
                                    blocked = if (checked) blocked - pkg else blocked + pkg
                                    store.setBlocked(blocked)
                                })
                                Text(label)
                            }
                        }
                    }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        listenerEnabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.split(':')?.any { it.startsWith("$packageName/") } == true
        if (pairingSaved && linkEnabled && !BackgroundLink.start(this))
            message = "Unable to start background link. Try Resume background link."
    }
}
