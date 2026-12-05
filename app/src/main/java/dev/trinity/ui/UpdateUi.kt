package dev.trinity.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trinity.TrinityApp
import dev.trinity.update.UpdateSource
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private fun sourceLabel(s: UpdateSource) = when (s) {
    is UpdateSource.GitHub -> "from GitHub"
    is UpdateSource.Peer -> "from ${s.name} (home network)"
}

/** Full update controls (Settings › Updates). */
@Composable
fun UpdateSection() {
    val rt = TrinityApp.runtime
    val st by rt.updates.state.collectAsState()
    val cfg by rt.store.config.collectAsState()
    Section("Updates") {
        Hint("Installed: Trinity ${rt.updates.versionName} (build ${rt.updates.versionCode})" +
            if (st.lastCheck > 0) " · last check ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(st.lastCheck))}" else "")
        UpdateBody(full = true)
        if (st.phase !in setOf("downloading", "verifying", "installing", "checking")) {
            SecondaryButton("Check for updates") { rt.updates.check(manual = true) }
        }
        Choice(
            listOf("prerelease" to "Test builds (pre-releases, newest features)", "stable" to "Stable releases only"),
            cfg.system.updateChannel,
        ) { v -> rt.scope.launch { rt.cluster.updateSystemConfig { it.copy(updateChannel = v) }; rt.updates.check(manual = true) } }
        Hint("Trinity checks every 6 hours. If another phone of your system already has the new version, this phone takes it from there over Wi-Fi. Every update is checked against Trinity's signing key and only installed after you confirm it.")
    }
}

/** Compact banner for the home face and the welcome screen; shows nothing when there is no update. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val st by TrinityApp.runtime.updates.state.collectAsState()
    if (st.offer == null || st.phase in setOf("idle", "uptodate", "checking")) return
    Column(
        modifier.widthIn(max = 420.dp).fillMaxWidth().background(Surface1, RoundedCornerShape(14.dp)).padding(12.dp),
    ) { UpdateBody(full = false) }
}

@Composable
private fun UpdateBody(full: Boolean) {
    val rt = TrinityApp.runtime
    val st by rt.updates.state.collectAsState()
    val offer = st.offer
    when (st.phase) {
        "checking" -> Hint("Checking for updates…")
        "available", "needs_permission", "error" -> {
            if (offer != null) {
                Text("Update available: Trinity ${offer.versionName}", color = Color.White, fontSize = 15.sp)
                Hint("${mb(offer.size / 1048576)} · ${sourceLabel(offer.source)}")
                if (full && offer.notes.isNotBlank()) Text(offer.notes.take(1200), color = Color(0xFFB8C4CC), fontSize = 12.sp)
                if (st.message.isNotBlank()) Text(st.message, color = if (st.phase == "error") Color(0xFFFF6B6B) else TextDim, fontSize = 12.sp)
                PrimaryButton("Install update") { rt.updates.downloadAndInstall() }
            } else if (st.message.isNotBlank()) Text(st.message, color = Color(0xFFFF6B6B), fontSize = 12.sp)
        }
        "downloading" -> {
            Text("Downloading Trinity ${offer?.versionName.orEmpty()} ${offer?.let { sourceLabel(it.source) }.orEmpty()}", color = Color.White, fontSize = 14.sp)
            LinearProgressIndicator(progress = { st.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            Hint("${(st.fraction * 100).toInt()} %")
        }
        "verifying" -> Hint("Checking signature and checksum…")
        "installing" -> {
            Text("Ready to install Trinity ${offer?.versionName.orEmpty()}", color = Color.White, fontSize = 14.sp)
            Hint(st.message)
            Text("Show the Android dialog again", color = Accent, fontSize = 13.sp, modifier = Modifier.clickable { rt.updates.downloadAndInstall() })
        }
        "uptodate" -> if (full) Hint(st.message)
        else -> if (full && st.message.isNotBlank()) Hint(st.message)
    }
}
