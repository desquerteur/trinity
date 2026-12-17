package dev.trinity.ui

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.trinity.TrinityApp
import dev.trinity.admin.DeviceControl
import dev.trinity.service.TrinityService

/**
 * Single activity. Rotation is handled via configChanges, so turning the phone never restarts the
 * activity - and the voice pipeline, inference and cluster link live outside it anyway (spec §6).
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val rt = TrinityApp.runtime
        DeviceControl.applyOwnerPolicies(this)
        if (rt.store.current.onboarded) TrinityService.start(this)
        rt.updates.start() // also before onboarding, so a fresh install can update itself
        setContent {
            TrinityTheme {
                val cfg by rt.store.config.collectAsState()
                var screen by rememberSaveable { mutableStateOf("home") }
                LaunchedEffect(cfg.orientation) {
                    requestedOrientation = when (cfg.orientation) {
                        "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                    }
                }
                LaunchedEffect(cfg.keepScreenOn) { DeviceControl.applyStayOn(this@MainActivity) }
                // kiosk (device owner): pin Trinity; leaving it again from Settings or the web UI unpins
                LaunchedEffect(cfg.kiosk, cfg.onboarded) {
                    val am = getSystemService(android.app.ActivityManager::class.java)
                    val pinned = am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
                    runCatching {
                        if (cfg.kiosk && cfg.onboarded && DeviceControl.kioskPermitted(this@MainActivity)) { if (!pinned) startLockTask() }
                        else if (pinned) stopLockTask()
                    }.onFailure { dev.trinity.core.TLog.w("Admin", "kiosk: ${it.message}") }
                }
                LaunchedEffect(cfg.keepScreenOn, screen) {
                    if (cfg.keepScreenOn && screen == "home") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    val ctl = WindowCompat.getInsetsController(window, window.decorView)
                    if (screen == "home" && cfg.onboarded) {
                        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        ctl.hide(WindowInsetsCompat.Type.systemBars())
                    } else ctl.show(WindowInsetsCompat.Type.systemBars())
                }
                if (!cfg.onboarded) {
                    Onboarding(onDone = { practice -> screen = if (practice) "guide-practice" else "home" })
                } else {
                    BackHandler(enabled = screen != "home" && !screen.startsWith("guide-")) { screen = "home" }
                    when (screen) {
                        "settings" -> SettingsScreen(onBack = { screen = "home" }, onGuide = { screen = "guide-replay" })
                        "guide-practice" -> VoiceGuide(practice = true, onBack = { screen = "home" }, onDone = { screen = "home" })
                        "guide-replay" -> VoiceGuide(practice = false, onBack = { screen = "settings" }, onDone = { screen = "settings" })
                        "cluster" -> ClusterScreen { screen = "home" }
                        "add" -> AddDeviceScreen { screen = "home" }
                        "log" -> DiagnosticsScreen { screen = "home" }
                        else -> Home { screen = it }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        TrinityApp.runtime.updates.permissionMaybeGranted()
    }
}
