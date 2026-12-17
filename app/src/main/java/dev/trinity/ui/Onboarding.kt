package dev.trinity.ui

import android.content.Context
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
import androidx.compose.material3.TextButton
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
import dev.trinity.SetupGuide
import dev.trinity.SetupGuide.Language
import dev.trinity.SetupGuide.Topic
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
import java.util.Locale

/**
 * First-run setup (spec §4): create or join a system, name the device, pick a room, configure the
 * personality, choose the inference method, grant permissions; adding more phones follows from the
 * home screen ("Add device").
 */
@Composable
fun Onboarding(onDone: (practice: Boolean) -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    val cfg by rt.store.config.collectAsState()
    // a system already exists (app closed on the last page): continue with the final page
    var step by rememberSaveable { mutableStateOf(if (rt.store.current.systemId.isNotEmpty()) 5 else 0) }
    var mode by rememberSaveable { mutableStateOf("create") }
    var deviceName by rememberSaveable { mutableStateOf(cfg.deviceName.ifBlank { DeviceProbe.modelName() }) }
    var room by rememberSaveable { mutableStateOf(cfg.room) }
    var systemName by rememberSaveable { mutableStateOf("Home") }
    val guidePrefs = remember(ctx) { ctx.getSharedPreferences("setup-guide", Context.MODE_PRIVATE) }
    var guided by rememberSaveable { mutableStateOf(!guidePrefs.getBoolean("skipped", false)) }
    var assistant by rememberSaveable { mutableStateOf(SetupGuide.DEFAULT_NAME) }
    val startLanguage = if (Locale.getDefault().language == "de") "de" else "en"
    var lang by rememberSaveable { mutableStateOf(startLanguage) }
    var sttEngine by rememberSaveable { mutableStateOf("android") }
    var wake by rememberSaveable { mutableStateOf(SetupGuide.DEFAULT_WAKE) }
    var voiceId by rememberSaveable { mutableStateOf(ModelCatalog.defaultVoice(lang)) }
    val ram = remember { DeviceProbe.memInfoMb(ctx).first }
    var llm by rememberSaveable { mutableStateOf(ModelCatalog.defaultLlmFor(ram)) }
    var computeHere by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun saveDevice() = rt.store.updateAsync { it.copy(deviceName = deviceName.trim().ifBlank { DeviceProbe.modelName() }, room = room.trim()) }

    val language = Language.from(if (cfg.systemId.isNotBlank()) cfg.system.language else lang)
    fun tr(de: String, en: String) = language.text(de, en)
    var autoStep by remember { mutableStateOf(if (step == 0 && guided && !guidePrefs.getBoolean("welcomed", false)) 0 else -1) }
    fun go(page: Int, speak: Boolean = true) { step = page; autoStep = if (guided && speak) page else -1 }
    val intro: @Composable (Topic) -> Unit = { topic ->
        if (guided) {
            val card = SetupGuide.card(topic, language, "", if (topic == Topic.WELCOME) SetupGuide.DEFAULT_NAME else assistant,
                localStt = (if (mode == "join") cfg.system.sttEngine else sttEngine) == "whisper")
            GuideCaption(card, language, autoPlay = step == autoStep, onAutoPlay = {
                autoStep = -1
                if (topic == Topic.WELCOME) guidePrefs.edit().putBoolean("welcomed", true).apply()
            })
            TextButton(onClick = {
                autoStep = -1; guided = false
                guidePrefs.edit().putBoolean("skipped", true).apply()
            }) { Text(tr("Einführung überspringen", "Skip guide")) }
        }
    }

    when (step) {
        0 -> Page(tr("Willkommen bei Trinity", "Welcome to Trinity")) {
            intro(Topic.WELCOME)
            if (!guided) {
                Eyes(dev.trinity.voice.EyeState.IDLE, 0f, Accent, Modifier.fillMaxWidth().height(104.dp))
                TextButton(onClick = {
                    guided = true; autoStep = 0
                    guidePrefs.edit().remove("skipped").apply()
                }) { Text(tr("Einführung starten", "Start guide")) }
            }
            Row {
                listOf("de" to "Deutsch", "en" to "English").forEach { (code, label) ->
                    TextButton(onClick = {
                        if (lang != code) {
                            lang = code; voiceId = ModelCatalog.defaultVoice(code)
                            if (guided) autoStep = 0
                        }
                    }) { Text(label, color = if (lang == code) Accent else TextDim) }
                }
            }
            PrimaryButton(tr("Neues Trinity-System erstellen", "Create a new Trinity system")) { mode = "create"; go(20) }
            SecondaryButton(tr("Bestehendem System beitreten", "Join an existing system")) { mode = "join"; go(20) }
            UpdateBanner()
        }
        20 -> NetworkStep(language, intro, onBack = { go(0, speak = false) }) { go(1) }
        5 -> ReadyStep(language, intro) {
            rt.scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                rt.store.update { it.copy(onboarded = true) }
                onDone(guided)
            }
        }
        1 -> Page(tr("Dieses Handy", "This device"), onBack = { go(20, speak = false) }) {
            intro(Topic.SYSTEM)
            OutlinedTextField(deviceName, { deviceName = it }, label = { Text(tr("Gerätename", "Device name")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(room, { room = it }, label = { Text(tr("Raum (z. B. Küche)", "Room (e.g. Kitchen)")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row { listOf(tr("Wohnzimmer", "Living room"), tr("Küche", "Kitchen"), tr("Schlafzimmer", "Bedroom"), tr("Büro", "Office")).forEach { r -> Text(r, color = Accent, modifier = Modifier.padding(end = 12.dp).clickable { room = r }) } }
            if (mode == "create") OutlinedTextField(systemName, { systemName = it }, label = { Text(tr("Name deines Trinity-Systems", "Name of your Trinity system")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            PrimaryButton(tr("Weiter", "Next"), enabled = deviceName.isNotBlank()) { saveDevice(); go(if (mode == "create") 2 else 10) }
        }
        2 -> Page(tr("Persönlichkeit", "Personality"), onBack = { go(1, speak = false) }) {
            intro(Topic.PERSONALITY)
            Section("Name") {
                OutlinedTextField(assistant, { assistant = it }, label = { Text(tr("Name des Assistenten", "Assistant name")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row { listOf("Trinity", "Nova", "EVE", "Luna").forEach { n -> Text(n, color = Accent, modifier = Modifier.padding(end = 12.dp).clickable { assistant = n }) } }
                Hint(tr("Name und Weckphrase sind unabhängig. Für eine Weckphrase braucht Trinity ein trainiertes Modell.", "The displayed name is separate from the wake word: a wake word needs a trained model."))
            }
            Section(tr("Sprache", "Language")) {
                Choice(listOf("de" to "Deutsch", "en" to "English"), lang) { lang = it; voiceId = ModelCatalog.defaultVoice(it) }
            }
            Section(tr("Weckphrase (lokal)", "Wake word (runs locally)")) {
                Choice(WakeWordCatalog.list(ctx).map { it.id to it.phrase }, wake) { wake = it }
                Hint(tr("Zum Sprechen kannst du auch neben die Augen tippen.", "You can also tap beside the eyes to speak."))
            }
            Section(tr("Stimme (Piper, lokal)", "Voice (Piper, local)")) {
                Choice(ModelCatalog.of(ModelKind.TTS).filter { it.language == lang }.map { it.id to it.title }, voiceId) { voiceId = it }
            }
            PrimaryButton(tr("Weiter", "Next")) { go(3) }
        }
        3 -> Page(tr("KI-Modell", "Intelligence"), onBack = { go(if (mode == "create") 2 else 10, speak = false) }) {
            intro(Topic.MODEL)
            Hint("This phone has ${mb(ram)} RAM, CPU build ${DeviceProbe.cpuVariant}, ${DeviceProbe.cores()} cores.")
            SwitchRow(tr("Dieses Handy berechnet Antworten", "This phone computes answers"), computeHere, tr("Aus: Dieses Handy hört und spricht nur. Antworten kommen von anderen Geräten.", "Off: it only listens and speaks; answers come from the other Trinity phones.")) { computeHere = it }
            if (computeHere) Section(tr("Lokales Modell (llama.cpp, GGUF)", "Local model (llama.cpp, GGUF)")) {
                Choice(ModelCatalog.of(ModelKind.LLM).map { it.id to "${it.title} · ${mb(it.sizeBytes / 1048576)}" }, llm) { llm = it }
                Hint("Recommended for this phone: ${ModelCatalog.byId(ModelCatalog.defaultLlmFor(ram))?.title}. Downloaded once over Wi-Fi and checked with SHA-256.")
            }
            PrimaryButton(tr("Weiter", "Next")) { go(4) }
        }
        4 -> PermissionsStep(language, intro, if (mode == "create") sttEngine else null,
            onEngine = { sttEngine = it; autoStep = -1 }, onBack = { go(3, speak = false) }, busy = busy, error = error) {
            busy = true; error = null
            // Runs in the app scope: finishing onboarding removes this screen (and its coroutine scope).
            rt.scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                val wanted = if (computeHere) setOf(Role.VOICE_SATELLITE, Role.INFERENCE_WORKER, Role.COORDINATOR, Role.STANDALONE, Role.API_HOST)
                else setOf(Role.VOICE_SATELLITE, Role.STANDALONE)
                rt.store.update { it.copy(wantedRoles = wanted) }
                if (mode == "create") {
                    rt.store.update { it.copy(system = it.system.copy(assistantName = assistant.trim().ifBlank { SetupGuide.DEFAULT_NAME }, language = lang, wakeWord = wake, voiceId = voiceId, sttEngine = sttEngine, llmModelId = llm)) }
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
                go(5)
            }
        }
        10 -> JoinStep(language, intro, onBack = { go(1, speak = false) }) { go(3) }
    }
}

/** Step 1 of setup: get online first. Models come from the internet and pairing needs the Wi-Fi. */
@Composable
private fun NetworkStep(language: Language, intro: @Composable (Topic) -> Unit, onBack: () -> Unit, onNext: () -> Unit) {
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
    Page(language.text("WLAN", "Network"), onBack = onBack) {
        intro(Topic.NETWORK)
        Hint(language.text("Verbinde dieses Handy mit deinem WLAN. Die Modelle werden einmalig aus dem Internet geladen (ca. 0,2–2 GB). Die Handys kommunizieren über dein WLAN.", "Trinity first needs this phone in your home Wi-Fi: the models (about 0.2–2 GB) are downloaded from the internet once, and all your Trinity phones talk to each other over this Wi-Fi."))
        Section(language.text("Status", "Status")) {
            Text(if (net.lan) "✓ Connected to Wi-Fi ${net.lanAddresses.joinToString().let { if (it.isNotEmpty()) "($it)" else "" }} ${net.wifiBand}".trim() else language.text("✗ Nicht mit WLAN verbunden", "✗ Not connected to Wi-Fi"),
                color = if (net.lan) Color(0xFF55E39B) else Color(0xFFFF6B6B))
            if (net.wifiBand == "2.4 GHz") Text(
                "⚠ This phone is on 2.4 GHz. Many routers isolate 2.4 GHz devices from the rest of the network, so phones can't find each other. Put all Trinity phones on the same band (ideally 5 GHz).",
                color = Color(0xFFFFC857), fontSize = 12.sp,
            )
            Text(
                when { online -> language.text("✓ Internet verfügbar (Modellserver erreichbar)", "✓ Internet works (model server reachable)"); probe == "checking" -> language.text("… Internet wird geprüft", "… checking internet access"); else -> language.text("✗ Kein Internet: $probe", "✗ No internet: $probe") },
                color = when { online -> Color(0xFF55E39B); probe == "checking" -> TextDim; else -> Color(0xFFFF6B6B) },
            )
        }
        SecondaryButton(language.text("WLAN-Einstellungen öffnen", "Open Wi-Fi settings")) {
            val i = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIFI_SETTINGS)
            runCatching { ctx.startActivity(i) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }
        }
        SecondaryButton(language.text("Erneut prüfen", "Check again")) { rt.net.refresh(); round++ }
        PrimaryButton(language.text("Weiter", "Next"), enabled = online && net.lan) { onNext() }
        if (!online && net.lan) {
            Hint(language.text("Einrichten und koppeln geht auch ohne Internet. Die Downloads starten automatisch, sobald wieder Internet verfügbar ist.", "Without internet you can still set up and pair this phone; the downloads then wait and start by themselves as soon as the internet works."))
            SecondaryButton(language.text("Ohne Internet fortfahren", "Continue without internet")) { onNext() }
        }
        if (online && !net.lan) Hint(language.text("Dieses Handy ist nur über Mobilfunk online. Verbinde es mit demselben WLAN wie deine anderen Trinity-Handys.", "This phone is online over mobile data only. Connect it to the same Wi-Fi as your other Trinity phones."))
    }
}

/** Last page of setup: the web address of the system and the model downloads, with retry. */
@Composable
private fun ReadyStep(language: Language, intro: @Composable (Topic) -> Unit, onFinish: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { TrinityService.start(ctx) }
    Page(language.text("Sprachmodelle und Weboberfläche", "Trinity is ready")) {
        intro(Topic.READY)
        Hint(language.text("Öffne diese Webadresse auf einem Gerät in deinem Netzwerk, um Persönlichkeit, Modelle, MCP-Werkzeuge und Geräte zu konfigurieren:", "Configure everything – personality, models, MCP tools, every device – from any computer or phone in your network:"))
        WebAddressCard()
        Section(language.text("Downloads", "Downloads")) { DownloadList() }
        PrimaryButton(language.text("Einrichtung abschließen", "Finish setup")) { onFinish() }
    }
}

@Composable
private fun PermissionsStep(language: Language, intro: @Composable (Topic) -> Unit, engine: String?, onEngine: (String) -> Unit, onBack: () -> Unit, busy: Boolean, error: String?, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val perms = buildList {
        add(android.Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true }
    Page(language.text("Berechtigungen", "Permissions"), onBack = onBack) {
        intro(Topic.ACCESS)
        Section(language.text("Spracherkennung", "Speech recognition")) {
            if (engine != null) {
                Choice(listOf(
                    "android" to language.text("Android-Sprachdienst (Standard)", "Android speech service (default)"),
                    "whisper" to language.text("Whisper (auf dem Handy)", "Whisper (on device)"),
                ), engine) { onEngine(it) }
            } else {
                val cfg by TrinityApp.runtime.store.config.collectAsState()
                val current = if (cfg.system.sttEngine == "whisper") "Whisper" else "Android"
                Hint(language.text("Vom System übernommen: $current", "Using the system setting: $current"))
            }
            // Keep the disclosure visible even when the guide is skipped.
            Hint(language.text(
                "Die Weckphrase wird lokal erkannt. Der Android-Sprachdienst (oft Google) kann danach, beim Antippen oder bei Rückfragen Audio an seine Server senden. Whisper erkennt Sprache nach dem Download lokal. Die Auswahl gilt für das ganze System.",
                "Wake detection is local. For commands after waking, tap-to-talk or follow-ups, the Android speech service (often Google) may send audio to its servers. Whisper transcribes locally after download. This choice applies to the whole system.",
            ))
        }
        Section(language.text("Im Hintergrund ausführen", "Run in the background")) {
            Hint(language.text("Trinity läuft als Vordergrunddienst mit einer Mitteilung. Deaktiviere dafür die Akkuoptimierung, damit Android den Dienst nicht stoppt. Manche Hersteller haben zusätzliche Einstellungen.", "Trinity runs as a foreground service with a permanent notification. Allow it to ignore battery optimisation so Android does not stop it (some manufacturers have extra settings)."))
            SecondaryButton(language.text("Hintergrundbetrieb erlauben", "Allow background operation")) {
                val pm = ctx.getSystemService(PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
                }
            }
        }
        DeviceControlSection(inSetup = true)
        if (!asked) {
            PrimaryButton(language.text("Mikrofon und Mitteilungen erlauben", "Grant microphone & notifications")) { launcher.launch(perms) }
            SecondaryButton(language.text("Ohne Berechtigungen fortfahren", "Continue without permissions")) { asked = true }
        } else {
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Text("  Setting up…", color = Color.White) }
            error?.let { Text(it, color = Color(0xFFFF6B6B)) }
            PrimaryButton(language.text("Trinity starten", "Start Trinity"), enabled = !busy) { onFinish() }
        }
    }
}

@Composable
private fun JoinStep(language: Language, intro: @Composable (Topic) -> Unit, onBack: () -> Unit, onJoined: () -> Unit) {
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

    Page(language.text("System beitreten", "Join a system"), onBack = onBack) {
        intro(Topic.SYSTEM)
        if (!net.lan) Text("This phone is not connected to Wi-Fi. Connect it to the same Wi-Fi as your other Trinity phone.", color = Color(0xFFFF6B6B))
        else Hint("This phone: ${net.lanAddresses.joinToString()}")
        Section(language.text("QR-Code scannen", "Scan the QR code")) {
            Hint(language.text("Halte auf einem bereits gekoppelten Gerät neben den Augen gedrückt und wähle Gerät hinzufügen.", "On a device that is already part of your Trinity system: long-press the eyes → Add device."))
            PrimaryButton(language.text("QR-Code scannen", "Scan QR code"), enabled = !busy) {
                if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) launchScan()
                else camPerm.launch(android.Manifest.permission.CAMERA)
            }
        }
        Section(language.text("Oder sechsstelligen Code verwenden", "Or use the 6-digit code")) {
            val systems = found.values.filter { it.systemTag.isNotEmpty() }.distinctBy { it.deviceId.ifEmpty { it.host } }
            if (systems.isEmpty()) Hint(if (sweeping) "Searching the network for Trinity devices…" else "No Trinity device found in this network yet. Open \"Add device\" on the other phone, or type its address below.")
            else Hint(language.text("Wähle dein Gerät und gib den angezeigten Code ein:", "Tap your device, then enter the code shown on it:"))
            systems.forEach { d ->
                Text("${d.deviceName} · ${d.systemName}${if (d.coordinator) " (coordinator)" else ""}${if (d.pairing) " · ready to pair" else ""} · ${d.host}",
                    color = if (host == d.host) Accent else Color.White,
                    modifier = Modifier.fillMaxWidth().clickable { host = d.host }.padding(vertical = 6.dp))
            }
            OutlinedTextField(host, { host = it.trim() }, label = { Text(language.text("Geräteadresse (IP oder IP:Port, auch Tailscale)", "Device address (IP or IP:port, also Tailscale)")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text(language.text("Sechsstelliger Code", "6-digit code")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            PrimaryButton(language.text("Beitreten", "Join"), enabled = !busy && host.isNotBlank() && code.length == 6) {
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
