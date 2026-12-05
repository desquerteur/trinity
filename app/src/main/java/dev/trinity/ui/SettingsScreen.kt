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
import dev.trinity.TrinityApp
import dev.trinity.core.SecretBox
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelKind
import dev.trinity.voice.wakeword.WakeWordCatalog
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val rt = TrinityApp.runtime
    val ctx = LocalContext.current
    val cfg by rt.store.config.collectAsState()
    val downloads by rt.downloader.states.collectAsState()
    val scope = rememberCoroutineScope()
    val sys = cfg.system
    fun setSys(t: (dev.trinity.core.SystemConfig) -> dev.trinity.core.SystemConfig) = scope.launch { rt.cluster.updateSystemConfig(t) }
    fun set(t: (dev.trinity.core.DeviceConfig) -> dev.trinity.core.DeviceConfig) = rt.store.updateAsync(t)

    Page("Settings", onBack = onBack) {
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
            SliderRow("Follow-up window", cfg.followUpSeconds.toFloat(), 0f..15f, { "${it.toInt()} s" }) { v -> set { it.copy(followUpSeconds = v.toInt()) } }
            SwitchRow("Microphone muted", cfg.muted) { v -> set { it.copy(muted = v) } }
        }
        Section("Voice") {
            Choice(ModelCatalog.of(ModelKind.TTS).map { it.id to it.title }, sys.voiceId) { v -> setSys { it.copy(voiceId = v) } }
            SliderRow("Speaking rate (this device)", cfg.speechRate, 0.6f..1.6f, { "%.1fx".format(it) }) { v -> set { it.copy(speechRate = v) } }
        }
        Section("Models") {
            Hint("Language model of the system:")
            Choice(ModelCatalog.of(ModelKind.LLM).map { it.id to "${it.title} (${mb(it.sizeBytes / 1048576)}, ~${mb(it.ramMb.toLong())} RAM)" }, sys.llmModelId) { v -> setSys { it.copy(llmModelId = v) } }
            Hint("Speech recognition:")
            Choice(ModelCatalog.of(ModelKind.STT).map { it.id to it.title }, sys.sttModelId) { v -> setSys { it.copy(sttModelId = v) } }
            ModelCatalog.all.forEach { m ->
                val installed = ModelCatalog.isInstalled(ctx, m)
                val st = downloads[m.id]
                Row(Modifier.fillMaxWidth()) {
                    Text(m.title, color = Color.White, modifier = Modifier.weight(1f))
                    Text(
                        when { installed -> "installed · delete"; st != null && st.phase != "error" -> "${(st.fraction * 100).toInt()} %"; else -> "download" },
                        color = Accent,
                        modifier = Modifier.clickable { if (installed) rt.downloader.delete(m) else rt.downloader.ensure(m) },
                    )
                }
            }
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
        Section("Appearance (this device)") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(0xFF5EE7FF, 0xFF7CFFB2, 0xFFFFC857, 0xFFFF7AD9, 0xFFB69CFF, 0xFFFFFFFF).forEach { col ->
                    Box(
                        Modifier.size(34.dp).background(Color(col), CircleShape)
                            .border(if (cfg.eyeColor == col) 3.dp else 0.dp, Color.White, CircleShape)
                            .clickable { set { it.copy(eyeColor = col) } }
                    )
                }
            }
            Choice(listOf("soft" to "Soft", "round" to "Round", "narrow" to "Narrow"), cfg.eyeShape) { v -> set { it.copy(eyeShape = v) } }
            SliderRow("Brightness", cfg.brightness, 0.2f..1f, { "${(it * 100).toInt()} %" }) { v -> set { it.copy(brightness = v) } }
            SliderRow("Animation speed", cfg.animationSpeed, 0.5f..2f, { "%.1fx".format(it) }) { v -> set { it.copy(animationSpeed = v) } }
            Choice(listOf("auto" to "Rotate automatically", "portrait" to "Portrait", "landscape" to "Landscape"), cfg.orientation) { v -> set { it.copy(orientation = v) } }
        }
        Section("Standby") {
            Choice(
                listOf("eyes" to "Eyes stay on", "eyes_dim" to "Dimmed eyes", "black" to "Black screen", "clock" to "Clock", "clock_date" to "Clock and date"),
                cfg.standby,
            ) { v -> set { it.copy(standby = v) } }
            SliderRow("Standby after", cfg.standbyAfterSeconds.toFloat(), 10f..600f, { "${it.toInt()} s" }) { v -> set { it.copy(standbyAfterSeconds = v.toInt()) } }
            SwitchRow("Night mode (22–7 h dimmer)", cfg.nightMode) { v -> set { it.copy(nightMode = v) } }
            SwitchRow("Keep screen on", cfg.keepScreenOn, "Recommended on a charger. Off: Android turns the display off; Trinity keeps listening.") { v -> set { it.copy(keepScreenOn = v) } }
        }
        Section("Memory") {
            SwitchRow("Shared conversation memory", sys.memoryEnabled, "Recent conversation is shared between your devices so you can continue on another phone.") { v -> setSys { it.copy(memoryEnabled = v) } }
            SecondaryButton("Delete conversation history on this device") { rt.conversation.clear() }
        }
        Section("System") {
            Hint("${cfg.systemName} · device id ${cfg.deviceId}")
            SecondaryButton("Leave this Trinity system") { scope.launch { rt.cluster.leave() } }
        }
        Section("About") {
            Hint("Trinity ${BuildConfig.VERSION_NAME} · GPL-3.0-or-later. Built on llama.cpp, whisper.cpp, Piper voices (via sherpa-onnx and piper-phonemize/espeak-ng), microWakeWord (code from Ava), ideas and code from DistAI. Full notices: THIRD_PARTY_NOTICES.md in the repository.")
        }
    }
}
