package dev.trinity.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.trinity.TrinityApp
import dev.trinity.cluster.CLUSTER_PORT
import dev.trinity.cluster.Discovery
import dev.trinity.cluster.PairInvite
import dev.trinity.core.DeviceProbe
import dev.trinity.core.Role
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelKind
import dev.trinity.service.TrinityService
import dev.trinity.voice.wakeword.WakeWordCatalog
import kotlinx.coroutines.launch

/**
 * First-run setup (spec §4): create or join a system, name the device, pick a room, configure the
 * personality, choose the inference method, grant permissions; adding more phones follows from the
 * home screen ("Add device").
 */
@Composable
fun Onboarding(onDone: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by rt.store.config.collectAsState()
    // a system already exists (app closed on the last page): continue with the final page
    var step by rememberSaveable { mutableStateOf(if (rt.store.current.systemId.isNotEmpty()) 5 else 0) }
    var mode by rememberSaveable { mutableStateOf("create") }
    var deviceName by rememberSaveable { mutableStateOf(cfg.deviceName.ifBlank { DeviceProbe.modelName() }) }
    var room by rememberSaveable { mutableStateOf(cfg.room) }
    var systemName by rememberSaveable { mutableStateOf("Home") }
    var assistant by rememberSaveable { mutableStateOf("Trinity") }
    var lang by rememberSaveable { mutableStateOf("de") }
    var wake by rememberSaveable { mutableStateOf("hey_jarvis") }
    var voiceId by rememberSaveable { mutableStateOf("de_DE-kerstin-low") }
    val ram = remember { DeviceProbe.memInfoMb(ctx).first }
    var llm by rememberSaveable { mutableStateOf(ModelCatalog.defaultLlmFor(ram)) }
    var computeHere by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun saveDevice() = rt.store.updateAsync { it.copy(deviceName = deviceName.trim().ifBlank { DeviceProbe.modelName() }, room = room.trim()) }

    when (step) {
        0 -> Page("Welcome to Trinity") {
            Eyes(dev.trinity.voice.EyeState.IDLE, 0f, Accent, Modifier.fillMaxWidth().height(160.dp))
            Hint("One assistant, one personality, on all your old phones. Everything runs locally on your devices.")
            PrimaryButton("Create a new Trinity system") { mode = "create"; step = 20 }
            SecondaryButton("Join an existing system") { mode = "join"; step = 20 }
            UpdateBanner()
        }
        20 -> NetworkStep(onBack = { step = 0 }) { step = 1 }
        5 -> ReadyStep { rt.scope.launch(kotlinx.coroutines.Dispatchers.Main) { rt.store.update { it.copy(onboarded = true) }; onDone() } }
        1 -> Page("This device", onBack = { step = 20 }) {
            OutlinedTextField(deviceName, { deviceName = it }, label = { Text("Device name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(room, { room = it }, label = { Text("Room (e.g. Kitchen)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row { listOf("Living room", "Kitchen", "Bedroom", "Office").forEach { r -> Text(r, color = Accent, modifier = Modifier.padding(end = 12.dp).clickable { room = r }) } }
            if (mode == "create") OutlinedTextField(systemName, { systemName = it }, label = { Text("Name of your Trinity system") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            PrimaryButton("Next", enabled = deviceName.isNotBlank()) { saveDevice(); step = if (mode == "create") 2 else 10 }
        }
        2 -> Page("Personality", onBack = { step = 1 }) {
            Section("Name") {
                OutlinedTextField(assistant, { assistant = it }, label = { Text("Assistant name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row { listOf("Trinity", "Nova", "EVE", "Luna").forEach { n -> Text(n, color = Accent, modifier = Modifier.padding(end = 12.dp).clickable { assistant = n }) } }
                Hint("The displayed name is separate from the wake word: a wake word needs a trained model.")
            }
            Section("Language") {
                Choice(listOf("de" to "Deutsch", "en" to "English"), lang) { lang = it; voiceId = ModelCatalog.defaultVoice(it) }
            }
            Section("Wake word (runs locally)") {
                Choice(WakeWordCatalog.list(ctx).map { it.id to it.phrase }, wake) { wake = it }
                Hint("\"Hey Trinity\" is being trained as a custom microWakeWord model; until then pick one of these. Push-to-talk: tap the eyes.")
            }
            Section("Voice (Piper, local)") {
                Choice(ModelCatalog.of(ModelKind.TTS).filter { it.language == lang }.map { it.id to it.title }, voiceId) { voiceId = it }
            }
            PrimaryButton("Next") { step = 3 }
        }
        3 -> Page("Intelligence", onBack = { step = if (mode == "create") 2 else 10 }) {
            Hint("This phone has ${mb(ram)} RAM, CPU build ${DeviceProbe.cpuVariant}, ${DeviceProbe.cores()} cores.")
            SwitchRow("This phone computes answers", computeHere, "Off: it only listens and speaks; answers come from the other Trinity phones.") { computeHere = it }
            if (computeHere) Section("Local model (llama.cpp, GGUF)") {
                Choice(ModelCatalog.of(ModelKind.LLM).map { it.id to "${it.title} · ${mb(it.sizeBytes / 1048576)}" }, llm) { llm = it }
                Hint("Recommended for this phone: ${ModelCatalog.byId(ModelCatalog.defaultLlmFor(ram))?.title}. Downloaded once over Wi-Fi and checked with SHA-256.")
            }
            PrimaryButton("Next") { step = 4 }
        }
        4 -> PermissionsStep(onBack = { step = 3 }, busy = busy, error = error) {
            busy = true; error = null
            // Runs in the app scope: finishing onboarding removes this screen (and its coroutine scope).
            rt.scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                val wanted = if (computeHere) setOf(Role.VOICE_SATELLITE, Role.INFERENCE_WORKER, Role.COORDINATOR, Role.STANDALONE, Role.API_HOST)
                else setOf(Role.VOICE_SATELLITE, Role.STANDALONE)
                rt.store.update { it.copy(wantedRoles = wanted) }
                if (mode == "create") {
                    rt.store.update { it.copy(system = it.system.copy(assistantName = assistant.trim().ifBlank { "Trinity" }, language = lang, wakeWord = wake, voiceId = voiceId, llmModelId = llm)) }
                    rt.cluster.createSystem(systemName.trim().ifBlank { "Home" })
                } else if (computeHere) {
                    // joined devices keep the shared settings; only the local model choice is per device
                    rt.store.update { it.copy(system = it.system.copy(llmModelId = llm)) }
                }
                val sys = rt.store.current.system
                listOfNotNull(ModelCatalog.byId(sys.sttModelId), ModelCatalog.byId(sys.voiceId), if (computeHere) ModelCatalog.byId(sys.llmModelId) else null)
                    .forEach { rt.downloader.ensure(it) }
                TrinityService.start(ctx)
                busy = false
                step = 5
            }
        }
        10 -> JoinStep(onBack = { step = 1 }) { step = 3 }
    }
}

/** Step 1 of setup: get online first. Models come from the internet and pairing needs the Wi-Fi. */
@Composable
private fun NetworkStep(onBack: () -> Unit, onNext: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    val net by rt.net.state.collectAsState()
    var probe by remember { mutableStateOf<String?>("checking") }
    var round by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(net.internet, net.lan, round) {
        probe = "checking"
        probe = dev.trinity.core.NetworkMonitor.canReach()
        if (probe != null) { kotlinx.coroutines.delay(4000); round++ } // keep checking on its own
    }
    val online = probe == null
    Page("Network", onBack = onBack) {
        Hint("Trinity first needs this phone in your home Wi-Fi: the models (about 0.2–2 GB) are downloaded from the internet once, and all your Trinity phones talk to each other over this Wi-Fi.")
        Section("Status") {
            Text(if (net.lan) "✓ Connected to Wi-Fi ${net.lanAddresses.joinToString().let { if (it.isNotEmpty()) "($it)" else "" }} ${net.wifiBand}".trim() else "✗ Not connected to Wi-Fi",
                color = if (net.lan) Color(0xFF55E39B) else Color(0xFFFF6B6B))
            if (net.wifiBand == "2.4 GHz") Text(
                "⚠ This phone is on 2.4 GHz. Many routers isolate 2.4 GHz devices from the rest of the network, so phones can't find each other. Put all Trinity phones on the same band (ideally 5 GHz).",
                color = Color(0xFFFFC857), fontSize = 12.sp,
            )
            Text(
                when { online -> "✓ Internet works (model server reachable)"; probe == "checking" -> "… checking internet access"; else -> "✗ No internet: $probe" },
                color = when { online -> Color(0xFF55E39B); probe == "checking" -> TextDim; else -> Color(0xFFFF6B6B) },
            )
        }
        SecondaryButton("Open Wi-Fi settings") {
            val i = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIFI_SETTINGS)
            runCatching { ctx.startActivity(i) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }
        }
        SecondaryButton("Check again") { rt.net.refresh(); round++ }
        PrimaryButton("Next", enabled = online && net.lan) { onNext() }
        if (!online && net.lan) {
            Hint("Without internet you can still set up and pair this phone; the downloads then wait and start by themselves as soon as the internet works.")
            SecondaryButton("Continue without internet") { onNext() }
        }
        if (online && !net.lan) Hint("This phone is online over mobile data only. Connect it to the same Wi-Fi as your other Trinity phones.")
    }
}

/** Last page of setup: the web address of the system and the model downloads, with retry. */
@Composable
private fun ReadyStep(onFinish: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { TrinityService.start(ctx) }
    Page("Trinity is ready") {
        Hint("Configure everything – personality, models, MCP tools, every device – from any computer or phone in your network:")
        WebAddressCard()
        Section("Downloads") { DownloadList() }
        PrimaryButton("Open Trinity") { onFinish() }
    }
}

@Composable
private fun PermissionsStep(onBack: () -> Unit, busy: Boolean, error: String?, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val perms = buildList {
        add(android.Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true }
    Page("Permissions", onBack = onBack) {
        Section("Microphone") {
            Hint("Needed for the wake word. Audio is analysed on this phone only; nothing is recorded or sent before the wake word. A dot on screen always shows the microphone state, and you can mute it completely.")
        }
        Section("Run in the background") {
            Hint("Trinity runs as a foreground service with a permanent notification. Allow it to ignore battery optimisation so Android does not stop it (some manufacturers have extra settings).")
            SecondaryButton("Allow background operation") {
                val pm = ctx.getSystemService(PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
                }
            }
        }
        DeviceControlSection(inSetup = true)
        if (!asked) PrimaryButton("Grant microphone & notifications") { launcher.launch(perms) }
        else {
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Text("  Setting up…", color = Color.White) }
            error?.let { Text(it, color = Color(0xFFFF6B6B)) }
            PrimaryButton("Start Trinity", enabled = !busy) { onFinish() }
        }
    }
}

@Composable
private fun JoinStep(onBack: () -> Unit, onJoined: () -> Unit) {
    val rt = TrinityApp.runtime
    val scope = rememberCoroutineScope()
    val found by rt.discovery.found.collectAsState()
    var host by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val net by rt.net.state.collectAsState()
    var sweeping by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { rt.cluster.start() }
    // mDNS can be filtered by routers: also ask every address of this network directly, every 20 s
    androidx.compose.runtime.LaunchedEffect(net.lanAddresses) {
        while (true) {
            sweeping = true
            runCatching { rt.discovery.sweep((net.lanAddresses + DeviceProbe.ipv4Addresses()).distinct()) }
            sweeping = false
            kotlinx.coroutines.delay(20_000)
        }
    }

    fun doJoin(hosts: List<String>, port: Int, mode: String, secret: ByteArray) {
        busy = true; error = null
        scope.launch {
            val err = rt.cluster.join(hosts, port, mode, secret)
            busy = false
            if (err == null) onJoined() else error = err
        }
    }

    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val inv = r.contents?.let { PairInvite.parse(it) }
        if (inv == null) { if (r.contents != null) error = "This is not a Trinity pairing code." }
        else doJoin(inv.hosts, inv.port, "qr", inv.token)
    }

    val ctx = LocalContext.current
    fun launchScan() = scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false).setPrompt("Scan the Trinity pairing code"))
    val camPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchScan() else error = "Camera permission denied – allow it in Android settings, or use the 6-digit code below."
    }

    Page("Join a system", onBack = onBack) {
        if (!net.lan) Text("This phone is not connected to Wi-Fi. Connect it to the same Wi-Fi as your other Trinity phone.", color = Color(0xFFFF6B6B))
        else Hint("This phone: ${net.lanAddresses.joinToString()}")
        Section("Scan the QR code") {
            Hint("On a device that is already part of your Trinity system: long-press the eyes → Add device.")
            PrimaryButton("Scan QR code", enabled = !busy) {
                if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) launchScan()
                else camPerm.launch(android.Manifest.permission.CAMERA)
            }
        }
        Section("Or use the 6-digit code") {
            val systems = found.values.filter { it.systemTag.isNotEmpty() }.distinctBy { it.deviceId.ifEmpty { it.host } }
            if (systems.isEmpty()) Hint(if (sweeping) "Searching the network for Trinity devices…" else "No Trinity device found in this network yet. Open \"Add device\" on the other phone, or type its address below.")
            else Hint("Tap your device, then enter the code shown on it:")
            systems.forEach { d ->
                Text("${d.deviceName} · ${d.systemName}${if (d.coordinator) " (coordinator)" else ""}${if (d.pairing) " · ready to pair" else ""} · ${d.host}",
                    color = if (host == d.host) Accent else Color.White,
                    modifier = Modifier.fillMaxWidth().clickable { host = d.host }.padding(vertical = 6.dp))
            }
            OutlinedTextField(host, { host = it.trim() }, label = { Text("Device address (IP or IP:port, also Tailscale)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit code") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            PrimaryButton("Join", enabled = !busy && host.isNotBlank() && code.length == 6) {
                val port = host.substringAfterLast(':', "").toIntOrNull() ?: CLUSTER_PORT
                val h = if (host.count { it == ':' } == 1) host.substringBefore(':') else host
                doJoin(listOf(h), port, "code", code.toByteArray())
            }
        }
        if (busy) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Text("  Pairing…", color = Color.White) }
        error?.let { Text("Pairing failed: $it", color = Color(0xFFFF6B6B)) }
        Column { Hint("Tag of this device's network discovery: ${Discovery.systemTag(rt.store.current.systemId).ifEmpty { "not paired" }}") }
    }
}
