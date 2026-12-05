package dev.trinity.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.trinity.TrinityApp
import dev.trinity.cluster.CLUSTER_PORT
import dev.trinity.cluster.MemberInfo
import dev.trinity.cluster.PairInvite
import dev.trinity.core.DeviceProbe
import dev.trinity.core.Role
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shows a QR code and a 6-digit code to add another phone (spec §4). */
@Composable
fun AddDeviceScreen(onBack: () -> Unit) {
    val rt = TrinityApp.runtime
    val cfg = rt.store.current
    val window = remember { rt.cluster.openPairing() }
    DisposableEffect(Unit) { onDispose { rt.cluster.closePairing() } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    // live: the address Android reports for the Wi-Fi right now (Wi-Fi first, then VPN such as Tailscale)
    val net by rt.net.state.collectAsState()
    val hosts = (net.lanAddresses + DeviceProbe.ipv4Addresses()).distinct()
    val invite = remember(hosts) { PairInvite(hosts, CLUSTER_PORT, window.token, cfg.systemName).toUri() }
    val qr = remember(invite) { qrBitmap(invite, 720) }
    val left = ((window.expiresAt - now) / 1000).coerceAtLeast(0)
    val view by rt.cluster.view.collectAsState()

    Page("Add a device", onBack = onBack) {
        if (!view.paired) { Hint("This device is not part of a system yet."); return@Page }
        if (!net.lan) Text("This phone is not connected to Wi-Fi. Connect both phones to the same Wi-Fi first.", color = Color(0xFFFF6B6B))
        Hint("On the other phone: install Trinity, choose \"Join an existing system\" and scan this code – or pick this phone from the list there and type the 6-digit code. Keep this screen open until it is paired.")
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(qr.asImageBitmap(), "Pairing QR code", Modifier.size(280.dp).background(Color.White, RoundedCornerShape(12.dp)).padding(10.dp))
        }
        Section("Manual pairing") {
            Text(window.code.chunked(3).joinToString(" "), color = Color.White, fontSize = 40.sp, letterSpacing = 6.sp)
            Text("Address: ${hosts.joinToString(", ") { "$it:$CLUSTER_PORT" }.ifEmpty { "no network" }}", color = Color.White)
            Hint("If the other phone cannot reach this address: both phones must be in the same Wi-Fi (not a guest network), and the router must not isolate Wi-Fi clients.")
            Hint(if (window.closed) "Pairing done or closed." else "Valid for ${left / 60}:${"%02d".format(left % 60)} min, one device, max. 5 wrong attempts.")
        }
        view.lastEvent.takeIf { it.isNotBlank() }?.let { Text(it, color = Accent) }
    }
}

internal fun qrBitmap(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

/** Cluster dashboard (spec §13): real measurements of every device, nothing simulated. */
@Composable
fun ClusterScreen(onBack: () -> Unit) {
    val rt = TrinityApp.runtime
    val view by rt.cluster.view.collectAsState()
    val cfg by rt.store.config.collectAsState()
    val roles by rt.roles.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2000); tick++; rt.cluster.nudge() } }

    Page("Devices", onBack = onBack) {
        val online = view.members.filter { it.online }
        Section("System ${view.systemName}") {
            Text("${online.size} of ${view.members.size} devices online · term ${view.term}", color = Color.White)
            Text("Usable RAM (free): ${mb(online.sumOf { it.status.ramFreeMb })} of ${mb(online.sumOf { it.status.ramTotalMb })}", color = TextDim)
            Text("Inference nodes ready: ${online.count { it.status.llmReady }} · active requests: ${online.sumOf { it.status.activeRequests }}", color = TextDim)
            Text("Coordinator: ${view.members.firstOrNull { it.deviceId == view.coordinatorId }?.name ?: "–"}", color = TextDim)
            if (view.lastEvent.isNotBlank()) Text(view.lastEvent, color = Accent, fontSize = 13.sp)
        }
        view.members.forEach { MemberCard(it, it.deviceId == view.coordinatorId, it.deviceId == cfg.deviceId) }

        Section("This device's roles") {
            Hint("Effective now: ${roles.joinToString { it.name.lowercase().replace('_', ' ') }}")
            listOf(
                Role.VOICE_SATELLITE to "Voice satellite (wake word, listening, speaking)",
                Role.INFERENCE_WORKER to "Inference worker (computes answers)",
                Role.COORDINATOR to "May coordinate the system",
            ).forEach { (r, label) ->
                SwitchRow(label, r in cfg.wantedRoles) { on -> rt.store.updateAsync { it.copy(wantedRoles = if (on) it.wantedRoles + r else it.wantedRoles - r) } }
            }
            SwitchRow("Portable mode", cfg.portableMode, "Keep running off the charger: becomes a voice satellite on battery and hands its tasks to docked devices.") { v ->
                rt.store.updateAsync { it.copy(portableMode = v) }
            }
        }
        @Suppress("UNUSED_EXPRESSION") tick
    }
}

@Composable
private fun MemberCard(m: MemberInfo, coordinator: Boolean, self: Boolean) {
    val s = m.status
    Column(
        Modifier.fillMaxWidth().background(Surface2, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (m.online) "●  " else "○  ", color = if (m.online) Color(0xFF55E39B) else Color(0xFF66707A))
            Text(m.name + (if (self) " (this device)" else ""), color = Color.White, modifier = Modifier.weight(1f))
            if (coordinator) Text("coordinator", color = Accent, fontSize = 12.sp)
        }
        Text("${m.room.ifBlank { "–" }} · ${s.model} · Android API ${s.androidSdk}", color = TextDim, fontSize = 12.sp)
        Text("CPU ${s.cores} cores (${s.bigCores} big, build ${s.cpuVariant})" + (if (s.cpuLoad >= 0) " · load ${(s.cpuLoad * 100).toInt()} %" else ""), color = TextDim, fontSize = 12.sp)
        Text("RAM ${mb(s.ramFreeMb)} free of ${mb(s.ramTotalMb)} · storage ${mb(s.storageFreeMb)} free", color = TextDim, fontSize = 12.sp)
        Text("Battery ${if (s.batteryPercent >= 0) "${s.batteryPercent} %" else "–"}${if (s.charging) " charging" else " on battery"} · ${"%.1f".format(s.temperatureC)} °C", color = TextDim, fontSize = 12.sp)
        Text("Model ${s.llmModel.ifBlank { "none" }}${if (s.llmReady) " (ready)" else ""}${if (s.draining) " · draining" else ""} · ${if (s.tokensPerSecond > 0) "%.1f tok/s (measured)".format(s.tokensPerSecond) else "no measurement yet"} · ${s.activeRequests} active", color = TextDim, fontSize = 12.sp)
        Text("Roles: ${m.roles.joinToString { it.name.lowercase().replace('_', ' ') }}", color = TextDim, fontSize = 12.sp)
        Text("Network: ${s.addresses.joinToString()}", color = TextDim, fontSize = 12.sp)
    }
}
