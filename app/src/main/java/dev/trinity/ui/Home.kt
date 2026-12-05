package dev.trinity.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trinity.TrinityApp
import dev.trinity.models.ModelCatalog
import dev.trinity.voice.EyeState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The main face. Tap: talk (push-to-talk) or stop Trinity while it speaks. Long-press: menu.
 * Standby after inactivity: dimmed eyes, black screen or a clock, as configured per device.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Home(onNavigate: (String) -> Unit) {
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    val voice by rt.voice.status.collectAsState()
    val ttsLevel by rt.tts.level.collectAsState()
    val view by rt.cluster.view.collectAsState()
    val downloads by rt.downloader.states.collectAsState()
    val roles by rt.roles.collectAsState()
    val portable by rt.portableEvent.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    val active = voice.state !in setOf(EyeState.IDLE, EyeState.SLEEPING, EyeState.MUTED, EyeState.DISCONNECTED)
    val idleFor = now - rt.voice.lastInteraction
    val standby = !active && !menu && idleFor > cfg.system.standbyAfterSeconds * 1000L
    val hour = SimpleDateFormat("H", Locale.US).format(Date(now)).toInt()
    val night = cfg.system.nightMode && (hour >= 22 || hour < 7)
    val shownState = when {
        voice.state == EyeState.IDLE && view.paired && !view.connected && cfg.knownMembers.any { it.deviceId != cfg.deviceId } -> EyeState.DISCONNECTED
        standby && voice.state == EyeState.IDLE -> EyeState.SLEEPING
        else -> voice.state
    }
    val level = if (voice.state == EyeState.SPEAKING) ttsLevel else if (voice.state == EyeState.LISTENING) voice.micLevel else 0f

    Box(
        Modifier.fillMaxSize().background(Color.Black).combinedClickable(
            onClick = {
                when (voice.state) {
                    EyeState.SPEAKING, EyeState.THINKING -> rt.voice.interrupt()
                    else -> rt.voice.triggerPushToTalk()
                }
            },
            onLongClick = { menu = true },
        )
    ) {
        val showEyes = !(standby && (cfg.system.standby == "black" || cfg.system.standby.startsWith("clock")))
        if (showEyes) {
            Eyes(
                shownState, level, Color(cfg.system.eyeColor), Modifier.fillMaxSize(),
                brightness = cfg.brightness * (if (night) 0.5f else 1f), speed = cfg.system.animationSpeed, shape = cfg.system.eyeShape,
                dim = standby && cfg.system.standby == "eyes_dim",
            )
        }
        if (standby && cfg.system.standby.startsWith("clock")) {
            // OLED burn-in protection: the clock drifts slowly across the screen
            val shift = ((now / 60000) % 7).toInt() - 3
            Column(Modifier.align(Alignment.Center).padding(start = (shift * 6).coerceAtLeast(0).dp, top = (shift * -5).coerceAtLeast(0).dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)), color = Color(cfg.system.eyeColor).copy(alpha = if (night) 0.35f else 0.8f), fontSize = 88.sp)
                if (cfg.system.standby == "clock_date") Text(SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()).format(Date(now)), color = TextDim, fontSize = 18.sp)
            }
        }

        // microphone indicator (always visible): cyan = listening for wake word, white = recording, grey = muted
        val micColor = when {
            !voice.micActive -> Color(0xFF55606A)
            voice.state == EyeState.LISTENING -> Color.White
            else -> Color(cfg.system.eyeColor).copy(alpha = 0.6f)
        }
        Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 14.dp).size(8.dp).background(micColor, CircleShape))

        // captions and status (faint, only when relevant)
        Column(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 32.dp, start = 24.dp, end = 24.dp).widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (active && voice.caption.isNotBlank()) Text(voice.caption, color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, textAlign = TextAlign.Center, maxLines = 3)
            val pending = downloads.values.filter { it.phase != "done" }
            pending.forEach { d ->
                val title = ModelCatalog.byId(d.id)?.title ?: d.id
                if (d.phase == "error" || d.phase == "waiting") {
                    Text((if (d.phase == "error") "Download failed: " else "Download waiting: ") + "$title – ${d.error}", color = if (d.phase == "error") Color(0xFFFF6B6B) else Color(0xFFFFC857), fontSize = 12.sp, textAlign = TextAlign.Center)
                    TextButton({ rt.net.refresh(); rt.downloader.retryAll() }) { Text("Retry now", color = Accent, fontSize = 12.sp) }
                } else {
                    Text("${d.phase.replaceFirstChar { it.uppercase() }} $title  ${(d.fraction * 100).toInt()} %", color = TextDim, fontSize = 12.sp)
                    LinearProgressIndicator(progress = { d.fraction }, modifier = Modifier.widthIn(max = 320.dp))
                }
            }
            if (!active && !standby) UpdateBanner()
            if (!active && !standby && portable.isNotBlank()) Text(portable, color = TextDim, fontSize = 12.sp, textAlign = TextAlign.Center)
            if (!active && !standby && voice.state == EyeState.ERROR) Text(voice.caption, color = Color(0xFFFF6B6B), fontSize = 12.sp)
        }

        if (menu) Menu(onClose = { menu = false }, onNavigate = { menu = false; onNavigate(it) })
    }
}

@Composable
private fun Menu(onClose: () -> Unit, onNavigate: (String) -> Unit) {
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    val view by rt.cluster.view.collectAsState()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f)).combinedClickableNoRipple(onClose)) {
        Column(
            Modifier.align(Alignment.Center).background(Surface1, RoundedCornerShape(20.dp)).padding(20.dp).widthIn(min = 260.dp, max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(cfg.system.assistantName, color = Color.White, fontSize = 22.sp)
            Text("${cfg.deviceName} · ${cfg.room.ifBlank { "no room" }} · ${view.systemName}", color = TextDim, fontSize = 13.sp)
            Text(
                (if (view.isCoordinator) "Coordinator" else if (view.connected) "Connected" else "Not connected") +
                    " · ${view.members.count { it.online }} device(s) online · ${rt.roles.value.joinToString { it.name.lowercase().replace('_', ' ') }}",
                color = TextDim, fontSize = 12.sp,
            )
            Row { }
            TextButton({ rt.store.updateAsync { it.copy(muted = !it.muted) } }) { Text(if (cfg.muted) "Unmute microphone" else "Mute microphone", color = Accent) }
            TextButton({ onNavigate("cluster") }) { Text("Devices & cluster", color = Accent) }
            TextButton({ onNavigate("add") }) { Text("Add device", color = Accent) }
            Text("Web: ${rt.web.urls().first}", color = TextDim, fontSize = 12.sp)
            val upd by rt.updates.state.collectAsState()
            TextButton({ onNavigate("settings") }) { Text(if (upd.offer != null) "Settings · update available" else "Settings", color = Accent) }
            TextButton({ onNavigate("log") }) { Text("Diagnostics", color = Accent) }
            TextButton(onClose) { Text("Close", color = TextDim) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableNoRipple(onClick: () -> Unit) = this.then(
    Modifier.combinedClickable(interactionSource = null, indication = null, onClick = onClick)
)

@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val lines by dev.trinity.core.TLog.lines.collectAsState()
    Page("Diagnostics", onBack = onBack) {
        Hint("Technical log of this device (no audio, no conversation content).")
        lines.takeLast(200).reversed().forEach { Text(it, color = Color(0xFFB8C4CC), fontSize = 11.sp) }
        Row(Modifier.alpha(0f)) {}
    }
}
