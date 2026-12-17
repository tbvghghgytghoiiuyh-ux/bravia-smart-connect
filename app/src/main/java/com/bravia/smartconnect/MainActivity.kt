package com.bravia.smartconnect

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

val Bg = Color(0xFF05070F)
val Panel = Color(0xFF0E1424)
val Neon = Color(0xFF00B4FF)
val Cyan = Color(0xFF00E5FF)
val Dim = Color(0xFF8A96B0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { perms += Manifest.permission.BLUETOOTH_CONNECT; perms += Manifest.permission.BLUETOOTH_SCAN }
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(perms.toTypedArray())
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Neon, secondary = Cyan, background = Bg, surface = Panel)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { App() }
            }
        }
    }
}

class AppState(val ctx: Context, val scope: CoroutineScope) {
    val store = Store(ctx)
    val discovery = Discovery(ctx)
    var device by mutableStateOf<TvDevice?>(null)
    var status by mutableStateOf("Not connected")
    var scanning by mutableStateOf(false)
    var found by mutableStateOf(listOf<TvDevice>())
    var saved by mutableStateOf(store.devices())
    var needPin by mutableStateOf<TvDevice?>(null)
    var toast by mutableStateOf<String?>(null)

    fun buzz() {
        if (!store.haptics) return
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(25, 120)) else @Suppress("DEPRECATION") v.vibrate(25)
        } catch (e: Exception) { }
    }

    fun scan() {
        if (scanning) return
        scanning = true; found = emptyList(); status = "Searching your network…"
        scope.launch {
            val a = discovery.ssdp()
            found = (found + a).distinctBy { it.ip }
            val b = discovery.mdns()
            found = (found + b).distinctBy { it.ip }
            found = (found + discovery.bluetooth()).distinctBy { it.ip }
            scanning = false
            status = if (found.isEmpty()) "No TVs found. Check that your phone and TV are on the same Wi-Fi." else "Found ${found.size} device(s)"
        }
    }

    fun connect(d: TvDevice) {
        if (!d.controllable) { toast = "${d.name} was detected, but only Sony BRAVIA TVs can be controlled in this version."; return }
        status = "Connecting to ${d.name}…"
        scope.launch {
            val info = SonyApi.systemInfo(d)
            val power = SonyApi.powerStatus(d)
            if (power.code == 401 || power.code == 403 || info.code == 401 || info.code == 403 || (d.psk.isBlank() && d.cookie.isBlank() && !power.ok)) {
                val r = SonyApi.register(d, store.clientId, null)
                if (r.ok && r.cookie != null) { finish(d.copy(cookie = r.cookie)); return@launch }
                needPin = d; status = "Enter the PIN shown on your TV"; return@launch
            }
            if (!power.ok && power.code == -1) { status = "Could not reach ${d.ip}"; toast = "TV not reachable. Is it on and on the same Wi-Fi?"; return@launch }
            val mac = info.json()?.optJSONArray("result")?.optJSONObject(0)?.optString("macAddr") ?: d.mac
            finish(d.copy(mac = mac.ifBlank { d.mac }))
        }
    }

    fun submitPin(pin: String) {
        val d = needPin ?: return
        scope.launch {
            val r = SonyApi.register(d, store.clientId, pin)
            if (r.ok) {
                needPin = null
                val dd = d.copy(cookie = r.cookie ?: d.cookie)
                val info = SonyApi.systemInfo(dd)
                val mac = info.json()?.optJSONArray("result")?.optJSONObject(0)?.optString("macAddr") ?: ""
                finish(dd.copy(mac = mac))
            } else toast = "Wrong PIN or pairing timed out. Try again."
        }
    }

    fun connectWithPsk(d: TvDevice, psk: String) { needPin = null; connect(d.copy(psk = psk)) }

    private fun finish(d: TvDevice) {
        store.save(d); saved = store.devices(); device = d; status = "Connected to ${d.name}"
    }

    fun key(name: String) {
        buzz()
        val d = device
        if (store.preferIr || d == null) {
            if (SonyIr.supports(name) && SonyIr.send(ctx, name)) return
            if (d == null) { toast = "Connect to a TV first"; return }
        }
        scope.launch {
            val r = SonyApi.ircc(d, name)
            if (!r.ok) {
                if (SonyIr.supports(name) && SonyIr.send(ctx, name)) return@launch
                status = if (r.code == 403 || r.code == 401) "TV rejected the command — pair again" else "Command failed (${r.code})"
            }
        }
    }

    fun power() {
        buzz()
        val d = device ?: run { if (!SonyIr.send(ctx, "Power")) toast = "Connect to a TV first"; return }
        scope.launch {
            val st = SonyApi.powerStatus(d)
            val on = st.json()?.optJSONArray("result")?.optJSONObject(0)?.optString("status") == "active"
            if (!st.ok) {
                if (d.mac.isNotBlank() && SonyApi.wakeOnLan(d.mac)) { status = "Wake-on-LAN sent"; delay(1500); SonyApi.setPower(d, true) }
                else if (!SonyIr.send(ctx, "Power")) status = "TV unreachable"
                return@launch
            }
            val r = SonyApi.setPower(d, !on)
            if (!r.ok) SonyApi.ircc(d, "Power")
            status = if (on) "Turning off…" else "Turning on…"
        }
    }

    fun autoReconnect() {
        if (!store.autoReconnect) return
        store.last()?.let { d -> device = d; status = "Reconnecting to ${d.name}…"; connect(d) }
    }
}

enum class Tab(val label: String, val icon: ImageVector) {
    Remote("Remote", Icons.Default.Home), Touch("Touchpad", Icons.Default.Menu), Keys("Keyboard", Icons.Default.Edit),
    Live("Live TV", Icons.Default.PlayArrow), Devices("Devices", Icons.Default.List), Settings("Settings", Icons.Default.Settings)
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = remember { AppState(ctx, scope) }
    var started by remember { mutableStateOf(s.store.last() != null) }
    var tab by remember { mutableStateOf(Tab.Remote) }
    LaunchedEffect(Unit) { s.autoReconnect() }

    if (!started) { Welcome { started = true; tab = Tab.Devices; s.scan() }; return }

    Scaffold(containerColor = Bg, bottomBar = {
        NavigationBar(containerColor = Panel) {
            Tab.values().forEach { t ->
                NavigationBarItem(selected = tab == t, onClick = { tab = t }, icon = { Icon(t.icon, t.label) },
                    label = { Text(t.label, fontSize = 10.sp) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Bg, indicatorColor = Neon, unselectedIconColor = Dim, unselectedTextColor = Dim, selectedTextColor = Neon))
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Header(s)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    Tab.Remote -> RemoteScreen(s)
                    Tab.Touch -> TouchScreen(s)
                    Tab.Keys -> KeyboardScreen(s)
                    Tab.Live -> LiveScreen(s)
                    Tab.Devices -> DevicesScreen(s) { tab = Tab.Remote }
                    Tab.Settings -> SettingsScreen(s)
                }
            }
        }
    }
    s.needPin?.let { PinDialog(s, it) }
    s.toast?.let { msg ->
        AlertDialog(onDismissRequest = { s.toast = null }, confirmButton = { TextButton({ s.toast = null }) { Text("OK") } },
            text = { Text(msg) }, containerColor = Panel)
    }
}

@Composable
fun Welcome(onStart: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF001A33), Bg))).padding(28.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(110.dp).border(3.dp, Neon, RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.PlayArrow, null, tint = Cyan, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(28.dp))
        Text("BRAVIA SMART CONNECT", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text("ULTIMATE EDITION", color = Neon, fontSize = 14.sp, letterSpacing = 4.sp)
        Spacer(Modifier.height(16.dp))
        Text("Control your Sony BRAVIA TV over Wi-Fi or your phone's IR blaster. Make sure your phone and TV are on the same network.",
            color = Dim, textAlign = TextAlign.Center)
        Spacer(Modifier.height(36.dp))
        Button(onStart, Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp)) { Text("Find my TV", fontSize = 17.sp, color = Bg) }
    }
}

@Composable
fun Header(s: AppState) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (s.device != null && s.status.startsWith("Connected")) Color(0xFF22E39A) else Color(0xFFFF5A6E)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.device?.name ?: "No TV selected", color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(s.status, color = Dim, fontSize = 12.sp, maxLines = 1)
        }
        if (s.discovery.hasIrBlaster()) Text("IR", color = Cyan, fontSize = 12.sp, modifier = Modifier.border(1.dp, Cyan, RoundedCornerShape(6.dp)).padding(6.dp, 2.dp))
    }
}

@Composable
fun RBtn(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, accent: Boolean = false, onClick: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(if (accent) Neon.copy(alpha = 0.18f) else Panel)
        .border(1.dp, if (accent) Neon else Color(0xFF1E2A44), RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(10.dp),
        contentAlignment = Alignment.Center) {
        if (icon != null) Icon(icon, label, tint = if (accent) Neon else Color.White)
        else Text(label, color = if (accent) Neon else Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun RemoteScreen(s: AppState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RBtn("Power", Modifier.weight(1f).height(52.dp), accent = true) { s.power() }
            RBtn("Input", Modifier.weight(1f).height(52.dp)) { s.key("Input") }
            RBtn("Home", Modifier.weight(1f).height(52.dp), Icons.Default.Home) { s.key("Home") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RBtn("Netflix", Modifier.weight(1f).height(44.dp)) { s.key("Netflix") }
            RBtn("YouTube", Modifier.weight(1f).height(44.dp)) { s.key("YouTube") }
            RBtn("Guide", Modifier.weight(1f).height(44.dp)) { s.key("Guide") }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(1.15f), contentAlignment = Alignment.Center) {
            Box(Modifier.size(250.dp).clip(CircleShape).background(Panel).border(2.dp, Neon.copy(alpha = 0.5f), CircleShape))
            RBtn("Up", Modifier.size(70.dp).offset(y = (-88).dp), Icons.Default.KeyboardArrowUp) { s.key("Up") }
            RBtn("Down", Modifier.size(70.dp).offset(y = 88.dp), Icons.Default.KeyboardArrowDown) { s.key("Down") }
            RBtn("Left", Modifier.size(70.dp).offset(x = (-88).dp), Icons.Default.KeyboardArrowLeft) { s.key("Left") }
            RBtn("Right", Modifier.size(70.dp).offset(x = 88.dp), Icons.Default.KeyboardArrowRight) { s.key("Right") }
            RBtn("OK", Modifier.size(84.dp), accent = true) { s.key("Confirm") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RBtn("Back", Modifier.weight(1f).height(48.dp), Icons.Default.ArrowBack) { s.key("Return") }
            RBtn("Options", Modifier.weight(1f).height(48.dp)) { s.key("Options") }
            RBtn("Mute", Modifier.weight(1f).height(48.dp)) { s.key("Mute") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RBtn("VOL +", Modifier.fillMaxWidth().height(52.dp)) { s.key("VolumeUp") }
                RBtn("VOL −", Modifier.fillMaxWidth().height(52.dp)) { s.key("VolumeDown") }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RBtn("CH +", Modifier.fillMaxWidth().height(52.dp)) { s.key("ChannelUp") }
                RBtn("CH −", Modifier.fillMaxWidth().height(52.dp)) { s.key("ChannelDown") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Rewind" to "⏪", "Play" to "▶", "Pause" to "⏸", "Stop" to "⏹", "Forward" to "⏩").forEach { (k, l) ->
                RBtn(l, Modifier.weight(1f).height(46.dp)) { s.key(k) }
            }
        }
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("0")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { n -> RBtn(n, Modifier.weight(1f).height(46.dp)) { s.key("Num$n") } }
            }
        }
    }
}

@Composable
fun TouchScreen(s: AppState) {
    var hint by remember { mutableStateOf("Swipe to move · Tap to select") }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Panel).border(1.dp, Neon.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
            .pointerInput(Unit) { detectTapGestures(onTap = { hint = "Select"; s.key("Confirm") }, onDoubleTap = { hint = "Back"; s.key("Return") }) }
            .pointerInput(Unit) {
                var dx = 0f; var dy = 0f
                detectDragGestures(onDragStart = { dx = 0f; dy = 0f }, onDrag = { _, d ->
                    dx += d.x; dy += d.y
                    val step = 120f
                    if (abs(dx) > step || abs(dy) > step) {
                        val k = if (abs(dx) > abs(dy)) (if (dx > 0) "Right" else "Left") else (if (dy > 0) "Down" else "Up")
                        hint = k; s.key(k); dx = 0f; dy = 0f
                    }
                })
            }, contentAlignment = Alignment.Center) {
            Text(hint, color = Dim)
        }
        Spacer(Modifier.height(8.dp))
        Text("The touchpad moves the TV's focus (Sony TVs don't support a free mouse pointer). Double-tap for Back.", color = Dim, fontSize = 12.sp)
    }
}

@Composable
fun KeyboardScreen(s: AppState) {
    var text by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Type on your phone and send it to a search or text box open on the TV.", color = Dim)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Text for TV") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send(s, text) }))
        Button({ send(s, text) }, Modifier.fillMaxWidth().height(50.dp)) { Text("Send to TV", color = Bg) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RBtn("Enter", Modifier.weight(1f).height(46.dp)) { s.key("Confirm") }
            RBtn("Back", Modifier.weight(1f).height(46.dp)) { s.key("Return") }
            RBtn("Clear", Modifier.weight(1f).height(46.dp)) { text = "" }
        }
    }
}

private fun send(s: AppState, text: String) {
    val d = s.device ?: run { s.toast = "Connect to a TV first"; return }
    s.scope.launch {
        val r = SonyApi.sendText(d, text)
        s.status = if (r.ok) "Text sent" else "Open a text field on the TV first"
    }
}

@Composable
fun LiveScreen(s: AppState) {
    var info by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var msg by remember { mutableStateOf("Loading…") }
    LaunchedEffect(s.device) {
        while (true) {
            val d = s.device
            if (d == null) { msg = "Connect to a TV to see what's playing."; info = emptyList() }
            else {
                val p = SonyApi.playing(d).json()?.optJSONArray("result")?.optJSONObject(0)
                val v = SonyApi.volume(d).json()?.optJSONArray("result")?.optJSONArray(0)?.optJSONObject(0)
                val pw = SonyApi.powerStatus(d).json()?.optJSONArray("result")?.optJSONObject(0)?.optString("status")
                val list = mutableListOf<Pair<String, String>>()
                pw?.let { list += "Power" to (if (it == "active") "On" else "Standby") }
                p?.let { o ->
                    listOf("title" to "Programme", "dispNum" to "Channel", "source" to "Source", "programTitle" to "Show", "uri" to "Input")
                        .forEach { (k, l) -> o.optString(k).takeIf { it.isNotBlank() }?.let { list += l to it } }
                }
                v?.let { list += "Volume" to "${it.optInt("volume")}${if (it.optBoolean("mute")) " (muted)" else ""}" }
                info = list
                msg = if (list.isEmpty()) "The TV didn't report what's playing (apps like Netflix don't share this)." else ""
            }
            delay(5000)
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Now on TV", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (msg.isNotBlank()) Text(msg, color = Dim)
        info.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(14.dp)) {
                Text(k, color = Dim, modifier = Modifier.width(100.dp)); Text(v, color = Color.White)
            }
        }
        Text("Shows live channel and status info. Sony TVs don't stream the picture to phones.", color = Dim, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RBtn("CH −", Modifier.weight(1f).height(48.dp)) { s.key("ChannelDown") }
            RBtn("CH +", Modifier.weight(1f).height(48.dp)) { s.key("ChannelUp") }
        }
    }
}

@Composable
fun DevicesScreen(s: AppState, onConnected: () -> Unit) {
    var manual by remember { mutableStateOf("") }
    val usb = remember { s.discovery.usbDevices() }
    LaunchedEffect(s.device, s.status) { if (s.status.startsWith("Connected")) onConnected() }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Button({ s.scan() }, Modifier.fillMaxWidth().height(50.dp), enabled = !s.scanning) {
                if (s.scanning) { CircularProgressIndicator(Modifier.size(20.dp), color = Bg, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Searching…", color = Bg) }
                else { Icon(Icons.Default.Search, null, tint = Bg); Spacer(Modifier.width(8.dp)); Text("Scan for TVs", color = Bg) }
            }
        }
        if (s.found.isNotEmpty()) item { Section("Found on your network") }
        items(s.found) { d -> DeviceRow(d, null) { s.connect(d) } }
        if (s.saved.isNotEmpty()) item { Section("Saved TVs") }
        items(s.saved) { d -> DeviceRow(d, { s.store.remove(d.ip); s.saved = s.store.devices() }) { s.connect(d) } }
        item {
            Section("Add by IP address")
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(manual, { manual = it }, Modifier.weight(1f), placeholder = { Text("192.168.1.50") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Spacer(Modifier.width(8.dp))
                Button({ if (manual.isNotBlank()) s.connect(TvDevice(manual.trim(), "BRAVIA (${manual.trim()})")) }) { Text("Connect", color = Bg) }
            }
        }
        item {
            Section("USB IR blaster")
            Text(if (usb.isEmpty()) "No USB devices attached." else usb.joinToString("\n"), color = Dim, fontSize = 13.sp)
            Text(if (s.discovery.hasIrBlaster()) "Built-in IR blaster detected — remote keys work without Wi-Fi." else "No built-in IR blaster on this phone.", color = Dim, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun Section(t: String) { Text(t.uppercase(), color = Neon, fontSize = 12.sp, letterSpacing = 2.sp, modifier = Modifier.padding(top = 12.dp)) }

@Composable
fun DeviceRow(d: TvDevice, onDelete: (() -> Unit)?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(d.name, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(listOf(d.brand, d.model, d.ip, d.via).filter { it.isNotBlank() }.joinToString(" · "), color = Dim, fontSize = 12.sp)
            if (!d.controllable) Text("Detected only — not controllable yet", color = Color(0xFFFFB020), fontSize = 11.sp)
        }
        if (onDelete != null) IconButton(onDelete) { Icon(Icons.Default.Delete, "Remove", tint = Dim) }
    }
}

@Composable
fun SettingsScreen(s: AppState) {
    var auto by remember { mutableStateOf(s.store.autoReconnect) }
    var hap by remember { mutableStateOf(s.store.haptics) }
    var ir by remember { mutableStateOf(s.store.preferIr) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Toggle("Auto-reconnect to last TV", auto) { auto = it; s.store.autoReconnect = it }
        Toggle("Vibrate on key press", hap) { hap = it; s.store.haptics = it }
        Toggle("Prefer IR blaster over Wi-Fi", ir) { ir = it; s.store.preferIr = it }
        Section("Connection help")
        Text("1. Connect phone and TV to the same Wi-Fi.\n2. On the TV: Settings → Network → Home network → IP control → Authentication: \"Normal and Pre-Shared Key\" and turn on Remote start.\n3. Scan, pick your TV, and enter the 4-digit PIN it shows (only once).\n4. Or set a Pre-Shared Key on the TV and enter it when asked.",
            color = Dim, fontSize = 13.sp)
        Section("About")
        Text("Bravia Smart Connect — Ultimate Edition 1.0.0", color = Dim, fontSize = 13.sp)
    }
}

@Composable
fun Toggle(label: String, v: Boolean, on: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, modifier = Modifier.weight(1f)); Switch(v, on)
    }
}

@Composable
fun PinDialog(s: AppState, d: TvDevice) {
    var pin by remember { mutableStateOf("") }
    var psk by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { s.needPin = null }, containerColor = Panel,
        title = { Text(if (psk) "Pre-Shared Key" else "Enter TV PIN") },
        text = {
            Column {
                Text(if (psk) "Type the Pre-Shared Key set on your TV." else "A 4-digit PIN is shown on ${d.name}.", color = Dim)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(pin, { pin = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (psk) KeyboardType.Password else KeyboardType.NumberPassword))
                TextButton({ psk = !psk; pin = "" }) { Text(if (psk) "Use PIN instead" else "Use Pre-Shared Key instead") }
            }
        },
        confirmButton = { Button({ if (psk) s.connectWithPsk(d, pin) else s.submitPin(pin) }) { Text("Pair", color = Bg) } },
        dismissButton = { TextButton({ s.needPin = null }) { Text("Cancel") } })
}
