package dev.trinity.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.trinity.BuildConfig
import dev.trinity.SetupGuide
import dev.trinity.TrinityApp
import dev.trinity.core.SecretBox
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelKind
import dev.trinity.voice.wakeword.WakeWordCatalog
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onBack: () -> Unit, onGuide: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    val cfg by rt.store.config.collectAsState()
    val downloads by rt.downloader.states.collectAsState()
    val scope = rememberCoroutineScope()
    val sys = cfg.system
    fun setSys(t: (dev.trinity.core.SystemConfig) -> dev.trinity.core.SystemConfig) = scope.launch { rt.cluster.updateSystemConfig(t) }
    fun set(t: (dev.trinity.core.DeviceConfig) -> dev.trinity.core.DeviceConfig) = rt.store.updateAsync(t)

    Page("Settings", onBack = onBack) {
        val guideLanguage = SetupGuide.Language.from(sys.language)
        SecondaryButton(guideLanguage.text("Einführung wiederholen", "Replay setup guide"), onClick = onGuide)
        UpdateSection()
        Section("Personality (all devices)") {
            var name by remember { mutableStateOf(sys.assistantName) }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            var persona by remember { mutableStateOf(sys.personality) }
            OutlinedTextField(persona, { persona = it }, label = { Text("Personality / system prompt ({name} = name)") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            SecondaryButton("Save personality") { setSys { it.copy(assistantName = name.trim().ifBlank { "Trinity" }, personality = persona) } }
            Choice(listOf("de" to "Deutsch", "en" to "English"), sys.language) { l -> setSys { it.copy(language = l, voiceId = ModelCatalog.defaultVoice(l)) } }
        }
        Section("Wake word (all devices)") {
            Choice(WakeWordCatalog.list(ctx).map { it.id to it.phrase }, sys.wakeWord) { w -> setSys { it.copy(wakeWord = w) } }
            SliderRow("Sensitivity (this device)", cfg.wakeSensitivity, -0.2f..0.2f, { if (it > 0.02f) "higher" else if (it < -0.02f) "lower" else "default" }) { v -> set { it.copy(wakeSensitivity = v) } }
            SliderRow("Follow-up window (all devices)", sys.followUpSeconds.toFloat(), 0f..15f, { "${it.toInt()} s" }) { v -> setSys { it.copy(followUpSeconds = v.toInt()) } }
            SwitchRow("Microphone muted", cfg.muted) { v -> set { it.copy(muted = v) } }
        }
        NameTrainingSection()
        Section("Voice") {
            Choice(ModelCatalog.of(ModelKind.TTS).map { it.id to it.title }, sys.voiceId) { v -> setSys { it.copy(voiceId = v) } }
            SliderRow("Speaking rate (all devices)", sys.speechRate, 0.6f..1.6f, { "%.1fx".format(it) }) { v -> setSys { it.copy(speechRate = v) } }
        }
        Section("Models") {
            Hint("Language model of the system:")
            Choice(ModelCatalog.of(ModelKind.LLM).map { it.id to "${it.title} (${mb(it.sizeBytes / 1048576)}, ~${mb(it.ramMb.toLong())} RAM)" }, sys.llmModelId) { v -> setSys { it.copy(llmModelId = v) } }
            Hint("Speech recognition engine:")
            Choice(listOf("android" to "Android speech service (often Google; may send audio to servers) – default", "whisper" to "Whisper (local, offline)"), sys.sttEngine) { v -> setSys { it.copy(sttEngine = v) } }
            val vs by rt.voice.status.collectAsState()
            if (!rt.androidStt.available()) Hint("⚠ No system speech recognizer on this phone – Trinity uses Whisper.")
            if (vs.sttUsed.isNotEmpty()) Hint("Last question: recognized by ${vs.sttUsed} in ${"%.1f".format(vs.sttMs / 1000f)} s – \"${vs.lastHeard.take(60)}\"")
            Hint("Whisper model (used when Whisper is selected and as offline fallback):")
            Choice(ModelCatalog.of(ModelKind.STT).map { it.id to it.title }, sys.sttModelId) { v -> setSys { it.copy(sttModelId = v) } }
            ModelCatalog.all.forEach { m ->
                val installed = ModelCatalog.isInstalled(ctx, m)
                val st = downloads[m.id]
                Row(Modifier.fillMaxWidth()) {
                    Text(m.title + if (m.custom) " (own)" else "", color = Color.White, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            installed -> "installed · delete"
                            st != null && st.phase == "waiting" -> "waiting · retry"
                            st != null && st.phase == "error" -> "failed · retry"
                            st != null -> "${(st.fraction * 100).toInt()} %"
                            else -> "download"
                        },
                        color = Accent,
                        modifier = Modifier.clickable { if (installed) rt.downloader.delete(m) else if (st != null && st.phase in setOf("error", "waiting")) rt.downloader.retryAll() else rt.downloader.ensure(m) },
                    )
                }
                if (m.custom) Text("remove from system", color = TextDim, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp),
                    modifier = Modifier.clickable { rt.downloader.delete(m); setSys { s -> s.copy(customModels = s.customModels.filter { it.id != m.id }) } })
            }
            downloads.values.firstOrNull { it.phase == "error" || it.phase == "waiting" }?.let { Text("${ModelCatalog.byId(it.id)?.title ?: it.id}: ${it.error}", color = Color(0xFFFF6B6B)) }
        }
        Section("Your own models") {
            Hint("Add a GGUF model for llama.cpp (language model) or a whisper.cpp ggml model (speech recognition). By URL, every phone downloads it; an imported file is copied from this phone to the others over the Wi-Fi. Then select it above.")
            var kind by remember { mutableStateOf("LLM") }
            Choice(listOf("LLM" to "Language model (GGUF)", "STT" to "Speech recognition (whisper ggml .bin)"), kind) { kind = it }
            var url by remember { mutableStateOf("") }
            var title by remember { mutableStateOf("") }
            var msg by remember { mutableStateOf<String?>(null) }
            OutlinedTextField(url, { url = it.trim() }, label = { Text("Download URL (https://…)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(title, { title = it }, label = { Text("Name (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            SecondaryButton("Add by URL", enabled = url.startsWith("http")) {
                scope.launch { val id = rt.web.addCustom(kind, title.trim(), url); ModelCatalog.byId(id)?.let { rt.downloader.ensure(it) }; msg = "Added. Select it above to use it."; url = ""; title = "" }
            }
            val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    val name = runCatching {
                        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    }.getOrNull() ?: "model.bin"
                    msg = "Importing $name …"
                    rt.scope.launch {
                        msg = runCatching {
                            rt.web.importModel(kind, name.replace(Regex("[^A-Za-z0-9._-]"), "_")) { ctx.contentResolver.openInputStream(uri) ?: error("cannot open file") }
                            "Imported $name. Select it above to use it."
                        }.getOrElse { "Import failed: ${it.message}" }
                    }
                }
            }
            SecondaryButton("Import a file from this phone") { pick.launch(arrayOf("*/*")) }
            msg?.let { Hint(it) }
        }
        WebAddressCard(showQr = false)
        Section("MCP tools (all devices)") {
            Hint("MCP servers give the assistant tools, e.g. Home Assistant (http://homeassistant.local:8123/api/mcp with a long-lived token). Manage them in the web interface; configured here:")
            if (sys.mcpServers.isEmpty()) Hint("none")
            sys.mcpServers.forEach { Text("${if (it.enabled) "●" else "○"} ${it.name} · ${it.url}", color = Color.White) }
        }
        Section("Inference source (this device)") {
            Choice(
                listOf(
                    "auto" to "Automatic (this phone if it computes, else the cluster)",
                    "local" to "Prefer this phone",
                    "cluster" to "Always the Trinity cluster",
                    "external" to "OpenAI-compatible server (Ollama, LM Studio, llama.cpp, cloud)",
                ), cfg.inference,
            ) { v -> set { it.copy(inference = v) } }
            if (cfg.inference == "external") {
                var url by remember { mutableStateOf(cfg.externalBaseUrl) }
                var model by remember { mutableStateOf(cfg.externalModel) }
                var key by remember { mutableStateOf("") }
                OutlinedTextField(url, { url = it.trim() }, label = { Text("Base URL, e.g. http://192.168.1.20:11434/v1") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(model, { model = it.trim() }, label = { Text("Model name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(key, { key = it.trim() }, label = { Text(if (cfg.externalApiKeyEnc.isNotEmpty()) "API key (stored, leave empty to keep)" else "API key (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Hint("Cloud providers may charge per request. Trinity never switches to a paid service on its own.")
                SecondaryButton("Save endpoint") { set { it.copy(externalBaseUrl = url, externalModel = model, externalApiKeyEnc = if (key.isNotEmpty()) SecretBox.sealString(key) else it.externalApiKeyEnc) } }
            }
        }
        Section("Portable mode & power") {
            SwitchRow("Portable mode", cfg.portableMode, "Off the charger Trinity keeps running: this phone becomes a voice satellite, hands its cluster tasks and the coordinator role to docked devices, and takes them back when docked.") { v -> set { it.copy(portableMode = v) } }
            SliderRow("Keep local model on battery when alone, from", cfg.portableLocalInferenceMinBattery.toFloat(), 0f..100f, { "${it.toInt()} %" }) { v -> set { it.copy(portableLocalInferenceMinBattery = v.toInt()) } }
            var remote by remember { mutableStateOf(cfg.remoteHosts.joinToString(", ")) }
            OutlinedTextField(remote, { remote = it }, label = { Text("Remote addresses (e.g. Tailscale 100.x.y.z)") }, modifier = Modifier.fillMaxWidth())
            Hint("Used when the home network is not reachable: with Tailscale/WireGuard on both phones, a carried phone stays connected from outside.")
            SecondaryButton("Save addresses") { set { it.copy(remoteHosts = remote.split(',', ' ', '\n').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) } }
        }
        Section("Appearance (all devices; brightness and rotation per device)") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(0xFF5EE7FF, 0xFF7CFFB2, 0xFFFFC857, 0xFFFF7AD9, 0xFFB69CFF, 0xFFFFFFFF).forEach { col ->
                    Box(
                        Modifier.size(34.dp).background(Color(col), CircleShape)
                            .border(if (sys.eyeColor == col) 3.dp else 0.dp, Color.White, CircleShape)
                            .clickable { setSys { it.copy(eyeColor = col) } }
                    )
                }
            }
            Choice(listOf("soft" to "Soft", "round" to "Round", "narrow" to "Narrow"), sys.eyeShape) { v -> setSys { it.copy(eyeShape = v) } }
            SliderRow("Brightness", cfg.brightness, 0.2f..1f, { "${(it * 100).toInt()} %" }) { v -> set { it.copy(brightness = v) } }
            SliderRow("Animation speed", sys.animationSpeed, 0.5f..2f, { "%.1fx".format(it) }) { v -> setSys { it.copy(animationSpeed = v) } }
            Choice(listOf("auto" to "Rotate automatically", "portrait" to "Portrait", "landscape" to "Landscape"), cfg.orientation) { v -> set { it.copy(orientation = v) } }
        }
        Section("Standby (all devices)") {
            Choice(
                listOf("eyes" to "Eyes stay on", "eyes_dim" to "Dimmed eyes", "black" to "Black screen", "clock" to "Clock", "clock_date" to "Clock and date"),
                sys.standby,
            ) { v -> setSys { it.copy(standby = v) } }
            SliderRow("Standby after", sys.standbyAfterSeconds.toFloat(), 10f..600f, { "${it.toInt()} s" }) { v -> setSys { it.copy(standbyAfterSeconds = v.toInt()) } }
            SwitchRow("Night mode (22–7 h dimmer)", sys.nightMode) { v -> setSys { it.copy(nightMode = v) } }
            SwitchRow("Keep screen on", cfg.keepScreenOn, "Recommended on a charger. Off: Android turns the display off; Trinity keeps listening.") { v -> set { it.copy(keepScreenOn = v) } }
        }
        DeviceControlSection()
        Section("Memory") {
            SwitchRow("Shared conversation memory", sys.memoryEnabled, "Recent conversation is shared between your devices so you can continue on another phone.") { v -> setSys { it.copy(memoryEnabled = v) } }
            SecondaryButton("Delete conversation history on this device") { rt.conversation.clear() }
        }
        Section("System") {
            Hint("${cfg.systemName} · device id ${cfg.deviceId}")
            var confirm by remember { mutableStateOf(false) }
            if (!confirm) SecondaryButton("Leave this Trinity system") { confirm = true }
            else {
                Hint("This phone forgets the system, its key and its role and returns to setup, where you can create or join a system again. The other phones keep running.")
                PrimaryButton("Yes, leave the system") { rt.scope.launch(kotlinx.coroutines.Dispatchers.Main) { rt.leaveSystem(); onBack() } }
                SecondaryButton("Cancel") { confirm = false }
            }
        }
        Section(if (sys.language == "de") "Über Trinity" else "About") {
            Hint(if (sys.language == "de")
                "Trinity entsteht mit und für die Community. Ideen, Feedback und Erfahrungen aus dem Alltag gestalten die Entwicklung mit. Fehlerberichte und Beiträge sind willkommen: github.com/desquerteur/trinity/issues. Nicht jeder Vorschlag wird umgesetzt."
            else
                "Trinity is built with and for its community. Ideas, feedback and everyday use cases help shape development. Bugs and contributions are welcome: github.com/desquerteur/trinity/issues. Not every suggestion will be built.")
            Hint("Trinity ${BuildConfig.VERSION_NAME} · GPL-3.0-or-later. Built on llama.cpp, whisper.cpp, Piper voices (via sherpa-onnx and piper-phonemize/espeak-ng), microWakeWord (code from Ava), ideas and code from DistAI. Full notices: THIRD_PARTY_NOTICES.md in the repository.")
        }
    }
}
