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
    var step by rememberSaveable { mutableStateOf(0) }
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
            PrimaryButton("Create a new Trinity system") { mode = "create"; step = 1 }
            SecondaryButton("Join an existing system") { mode = "join"; step = 1 }
            UpdateBanner()
        }
        1 -> Page("This device", onBack = { step = 0 }) {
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
                rt.store.update { it.copy(onboarded = true) }
                TrinityService.start(ctx)
                busy = false
                onDone()
            }
        }
        10 -> JoinStep(onBack = { step = 1 }) { step = 3 }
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
    androidx.compose.runtime.LaunchedEffect(Unit) { rt.cluster.start() }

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

    Page("Join a system", onBack = onBack) {
        Section("Scan the QR code") {
            Hint("On a device that is already part of your Trinity system: long-press the eyes → Add device.")
            PrimaryButton("Scan QR code", enabled = !busy) {
                scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false).setPrompt("Scan the Trinity pairing code"))
            }
        }
        Section("Or use the 6-digit code") {
            val systems = found.values.filter { it.systemTag.isNotEmpty() }.distinctBy { it.deviceId }
            if (systems.isEmpty()) Hint("Searching the network for Trinity devices…")
            systems.forEach { d ->
                Text("${d.deviceName} · ${d.systemName}${if (d.coordinator) " (coordinator)" else ""} · ${d.host}",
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
