package dev.trinity.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.trinity.TrinityApp
import dev.trinity.admin.DeviceControl
import kotlinx.coroutines.delay

/**
 * Optional admin rights, shown in setup and in Settings: device admin (one tap), "open after restart"
 * (overlay permission) and, for phones dedicated to Trinity, device owner with kiosk mode.
 */
@Composable
fun DeviceControlSection(inSetup: Boolean = false) {
    val ctx = LocalContext.current
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    // Android's dialogs return without a callback we could rely on: re-read the state every second
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val admin = remember(tick) { DeviceControl.isAdmin(ctx) }
    val owner = remember(tick) { DeviceControl.isOwner(ctx) }
    val overlay = remember(tick) { DeviceControl.canOverlay(ctx) }

    Section(if (inSetup) "Full control (optional)" else "Device control (this device)") {
        Hint(
            when {
                owner -> "Trinity is device owner: permissions are granted automatically, updates install silently, the display stays on while charging and Trinity opens itself after a restart."
                admin -> "Trinity is device admin. For a phone used only for Trinity, device owner unlocks silent updates and kiosk mode (see below)."
                else -> "Optional. Lets Trinity use this phone fully – useful for old phones that only run Trinity."
            },
        )
        if (!admin) SecondaryButton("Activate device admin") { runCatching { ctx.startActivity(DeviceControl.addAdminIntent(ctx)) } }
        if (!owner) {
            if (!overlay) SecondaryButton("Open Trinity after a restart") { runCatching { ctx.startActivity(DeviceControl.overlayIntent(ctx)) } }
            else Hint("✓ Trinity opens itself after a restart, so the wake word works without a tap.")
            var show by remember { mutableStateOf(false) }
            if (!show) SecondaryButton("Dedicated phone: device owner…") { show = true }
            else {
                Hint("Works only on a phone without accounts (remove Google/Samsung accounts first). Connect it to a computer with USB debugging and run once:")
                Hint(DeviceControl.OWNER_COMMAND)
                SecondaryButton("Copy command") {
                    ctx.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Trinity device owner", DeviceControl.OWNER_COMMAND))
                }
            }
        } else {
            SwitchRow("Kiosk mode", cfg.kiosk, "Pins Trinity on screen: home, recent apps and notifications are blocked. The power menu stays; turn this off here or in the web UI.") { v ->
                rt.store.updateAsync { it.copy(kiosk = v) }
            }
            var confirm by remember { mutableStateOf(false) }
            if (!confirm) SecondaryButton("Give up device owner") { confirm = true }
            else {
                Hint("Trinity becomes a normal app again (no silent updates, no kiosk). Setting device owner again needs a phone without accounts and a computer.")
                PrimaryButton("Yes, give up device owner") { rt.store.updateAsync { it.copy(kiosk = false) }; DeviceControl.release(ctx); confirm = false }
                SecondaryButton("Cancel") { confirm = false }
            }
        }
    }
}
