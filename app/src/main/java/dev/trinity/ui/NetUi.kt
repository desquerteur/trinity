package dev.trinity.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trinity.TrinityApp
import dev.trinity.models.ModelCatalog
import kotlinx.coroutines.delay

/** The system's web address (trinity.local + this device's IP) with a QR code to open it. */
@Composable
fun WebAddressCard(showQr: Boolean = true) {
    val rt = TrinityApp.runtime
    val net by rt.net.state.collectAsState()
    val view by rt.cluster.view.collectAsState()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3000); tick++ } } // port 80 / addresses may change
    @Suppress("UNUSED_EXPRESSION") tick
    val (ip, local) = rt.web.urls()
    Section("Web interface") {
        if (!net.lan) Text("Not connected to Wi-Fi – the web interface is reachable once this phone is in your network.", color = Color(0xFFFF6B6B), fontSize = 13.sp)
        val ctx = androidx.compose.ui.platform.LocalContext.current
        Text(ip, color = Color.White, fontSize = 20.sp)
        Row {
            Text("Open in browser", color = Accent, fontSize = 14.sp, modifier = Modifier.clickable {
                runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(ip)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.padding(end = 20.dp, top = 6.dp, bottom = 6.dp))
            Text("Copy", color = Accent, fontSize = 14.sp, modifier = Modifier.clickable {
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Trinity", ip))
            }.padding(vertical = 6.dp))
        }
        Hint(
            "Open this address on any phone, tablet or PC in the same Wi-Fi – every Trinity phone serves the same settings. " +
                "On a PC, Mac or iPhone ${local.removePrefix("http://").trimEnd('/')} also works; Android phones can't open .local names."
        )
        if (showQr) {
            val qr = remember(ip) { qrBitmap(ip, 480) }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(qr.asImageBitmap(), "QR code of the web address", Modifier.size(170.dp).background(Color.White, RoundedCornerShape(10.dp)).padding(8.dp))
            }
        }
    }
}

/** Model downloads with progress, a clear error and a Retry button – never a silent hang. */
@Composable
fun DownloadList() {
    val rt = TrinityApp.runtime
    val downloads by rt.downloader.states.collectAsState()
    if (downloads.isEmpty()) { Hint("No downloads."); return }
    downloads.values.sortedBy { it.id }.forEach { d ->
        val title = ModelCatalog.byId(d.id)?.title ?: d.id
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp)
            when (d.phase) {
                "done" -> Text("✓ ready", color = Color(0xFF55E39B), fontSize = 12.sp)
                "error" -> Text("✗ ${d.error}", color = Color(0xFFFF6B6B), fontSize = 12.sp)
                "waiting" -> Text("⏸ ${d.error ?: "waiting for the network"}", color = Color(0xFFFFC857), fontSize = 12.sp)
                else -> {
                    Text("${d.phase} ${(d.fraction * 100).toInt()} % · ${mb(d.bytes / 1048576)} of ${mb(d.total / 1048576)}", color = TextDim, fontSize = 12.sp)
                    LinearProgressIndicator(progress = { d.fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (downloads.values.any { it.phase == "error" || it.phase == "waiting" }) {
        Row { Text("Retry now", color = Accent, modifier = Modifier.clickable { rt.net.refresh(); rt.downloader.retryAll() }.padding(vertical = 8.dp)) }
    }
}
