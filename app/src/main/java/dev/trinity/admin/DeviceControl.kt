package dev.trinity.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.trinity.TrinityApp
import dev.trinity.core.TLog
import dev.trinity.ui.MainActivity
import org.json.JSONObject

/** Device admin component. As device owner it unlocks the dedicated-device features in [DeviceControl]. */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        TLog.i(TAG, "device admin enabled (owner=${DeviceControl.isOwner(context)})")
        DeviceControl.applyOwnerPolicies(context)
        // `dpm set-device-owner` activates the admin first and marks it owner a moment later
        val app = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ DeviceControl.applyOwnerPolicies(app) }, 3000)
    }

    override fun onDisabled(context: Context, intent: Intent) {
        TLog.i(TAG, "device admin disabled")
    }

    private companion object { const val TAG = "Admin" }
}

/**
 * Optional admin rights (Noriel 6 Dec 2026).
 *
 * - Device admin: the user activates it in Android's dialog. It keeps Trinity from being uninstalled by accident
 *   and is the first step; on its own it grants few extra powers.
 * - Device owner, for phones dedicated to Trinity (no accounts on them), set once over USB:
 *   `adb shell dpm set-device-owner io.github.desquerteur.trinity/dev.trinity.admin.AdminReceiver`.
 *   Then Trinity grants its own runtime permissions, installs updates silently, can pin itself (kiosk),
 *   keeps the display on while charging and opens itself after a reboot, so the wake word works without a tap.
 * - Without owner, "display over other apps" is enough to open Trinity after a reboot.
 */
object DeviceControl {
    private const val TAG = "Admin"

    val OWNER_COMMAND = "adb shell dpm set-device-owner io.github.desquerteur.trinity/${AdminReceiver::class.java.name}"

    private val RUNTIME_PERMISSIONS = buildList {
        add(android.Manifest.permission.RECORD_AUDIO)
        add(android.Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)

    fun isAdmin(ctx: Context) = runCatching { dpm(ctx).isAdminActive(component(ctx)) }.getOrDefault(false)
    fun isOwner(ctx: Context) = runCatching { dpm(ctx).isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)
    fun canOverlay(ctx: Context) = Settings.canDrawOverlays(ctx)

    /** Whether Android lets Trinity bring its screen up by itself (after a reboot, for an alarm). */
    fun canStartFromBackground(ctx: Context) = isOwner(ctx) || canOverlay(ctx)

    fun addAdminIntent(ctx: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(ctx))
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "Trinity uses admin rights only for this phone as an assistant: protection against accidental removal and, as device owner, silent updates and kiosk mode.")

    fun overlayIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Device owner only: grants Trinity's runtime permissions, allows kiosk and keeps the display on while charging. */
    fun applyOwnerPolicies(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx)
        val admin = component(ctx)
        val pkg = ctx.packageName
        RUNTIME_PERMISSIONS.forEach { p ->
            runCatching { dpm.setPermissionGrantState(admin, pkg, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
                .onFailure { TLog.w(TAG, "grant $p: ${it.message}") }
        }
        runCatching {
            dpm.setLockTaskPackages(admin, arrayOf(pkg))
            // in kiosk mode keep the power menu (restart, power off); home, recents and notifications stay hidden
            if (Build.VERSION.SDK_INT >= 28) dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
        }.onFailure { TLog.w(TAG, "lock task setup: ${it.message}") }
        applyStayOn(ctx)
        TLog.i(TAG, "owner policies applied")
    }

    /** Device owner only: display stays on while charging (AC, USB, wireless) when "Keep screen on" is set. */
    fun applyStayOn(ctx: Context) {
        if (!isOwner(ctx)) return
        val on = TrinityApp.runtime.store.current.keepScreenOn
        runCatching {
            dpm(ctx).setGlobalSetting(component(ctx), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, if (on) "7" else "0")
        }.onFailure { TLog.w(TAG, "stay on: ${it.message}") }
    }

    fun kioskPermitted(ctx: Context): Boolean {
        if (!isOwner(ctx)) return false
        fun permitted() = runCatching { dpm(ctx).isLockTaskPermitted(ctx.packageName) }.getOrDefault(false)
        if (!permitted()) applyOwnerPolicies(ctx) // became owner while running
        return permitted()
    }

    /** After a reboot: open Trinity's screen so Android allows the microphone again (Android 14+). */
    fun openAfterBoot(ctx: Context) {
        if (!canStartFromBackground(ctx)) {
            TLog.i(TAG, "after boot: no owner and no overlay permission - wake word starts when Trinity is opened")
            return
        }
        runCatching {
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_FROM_BOOT, true))
            TLog.i(TAG, "after boot: opened Trinity (owner=${isOwner(ctx)}, overlay=${canOverlay(ctx)})")
        }.onFailure { TLog.w(TAG, "after boot: ${it.message}") }
    }

    /** Gives up device owner and admin, e.g. before handing the phone back to normal use. */
    fun release(ctx: Context) {
        val dpm = dpm(ctx)
        runCatching {
            if (isOwner(ctx)) {
                dpm.setLockTaskPackages(component(ctx), arrayOf())
                dpm.clearDeviceOwnerApp(ctx.packageName)
            }
            if (isAdmin(ctx)) dpm.removeActiveAdmin(component(ctx))
        }.onFailure { TLog.w(TAG, "release: ${it.message}") }
        TLog.i(TAG, "admin rights released")
    }

    fun status(ctx: Context): JSONObject = JSONObject()
        .put("admin", isAdmin(ctx)).put("owner", isOwner(ctx)).put("overlay", canOverlay(ctx))
        .put("kiosk", TrinityApp.runtime.store.current.kiosk).put("kioskPermitted", kioskPermitted(ctx))
        .put("startsAfterBoot", canStartFromBackground(ctx)).put("ownerCommand", OWNER_COMMAND)

    const val EXTRA_FROM_BOOT = "dev.trinity.FROM_BOOT"
}
