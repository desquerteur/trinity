package dev.trinity.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.trinity.BuildConfig
import dev.trinity.TrinityApp
import dev.trinity.cluster.CLUSTER_PORT
import dev.trinity.cluster.MemberInfo
import dev.trinity.core.TLog
import dev.trinity.core.TrinityJson
import dev.trinity.models.Downloader
import dev.trinity.service.TrinityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateState(
    /** idle | checking | uptodate | available | downloading | verifying | ready | installing | needs_permission | error */
    val phase: String = "idle",
    val offer: UpdateOffer? = null,
    val fraction: Float = 0f,
    val message: String = "",
    val lastCheck: Long = 0,
)

/**
 * Integrated updater (no store, no server): reads GitHub Releases of desquerteur/trinity, learns
 * from the cluster when another phone already runs a newer build (and then pulls the APK from that
 * phone over the LAN), verifies size, SHA-256, package name and signing certificate, and installs
 * through Android's PackageInstaller – the user confirms with one tap, as Android requires.
 */
class UpdateManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val includePrerelease: () -> Boolean,
    private val members: () -> List<MemberInfo>,
    private val myDeviceId: () -> String,
) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state

    val versionCode: Int = BuildConfig.VERSION_CODE
    val versionName: String = BuildConfig.VERSION_NAME

    /** SHA-256 and size of the installed APK, advertised to peers (computed once in the background). */
    @Volatile var ownApkSha256: String = ""; private set
    @Volatile var ownApkSize: Long = 0; private set

    private var githubOffer: UpdateOffer? = null
    private var job: Job? = null
    private var loop: Job? = null
    /** versionCode a silent (device-owner) install was already tried for, so a failure does not loop. */
    @Volatile private var autoTried = 0

    fun ownApk(): File = File(context.applicationInfo.sourceDir)

    fun start() {
        if (loop != null) return
        loop = scope.launch(Dispatchers.IO) {
            runCatching { val f = ownApk(); ownApkSize = f.length(); ownApkSha256 = Downloader.sha256(f) }
                .onFailure { TLog.w(TAG, "hashing own apk", it) }
            cleanup()
            delay(15_000)
            while (isActive) {
                check(manual = false)
                delay(CHECK_INTERVAL_MS)
            }
        }
        // the cluster tells us within seconds when another phone runs a newer build
        scope.launch {
            while (isActive) {
                delay(10_000)
                if (_state.value.phase in setOf("idle", "uptodate", "available", "error")) refreshOffer(quiet = true)
            }
        }
    }

    /** Checks GitHub (and the cluster). Manual checks report "up to date"; automatic ones stay quiet. */
    fun check(manual: Boolean = true): Job = scope.launch(Dispatchers.IO) {
        if (_state.value.phase in setOf("downloading", "verifying", "installing")) return@launch
        if (manual) _state.update { it.copy(phase = "checking", message = "") }
        try {
            githubOffer = fetchGitHubOffer()
            refreshOffer(quiet = false)
        } catch (t: Throwable) {
            TLog.w(TAG, "update check failed", t)
            refreshOffer(quiet = true)
            if (_state.value.offer == null && manual) _state.update { it.copy(phase = "error", message = "Update check failed: ${t.message ?: t.javaClass.simpleName}") }
        }
        _state.update { it.copy(lastCheck = System.currentTimeMillis()) }
    }

    private fun refreshOffer(quiet: Boolean) {
        val peer = UpdatePolicy.bestPeer(versionCode, myDeviceId(), members(), CLUSTER_PORT)
        val offer = UpdatePolicy.choose(versionCode, githubOffer, peer)
        val cur = _state.value
        if (cur.phase in setOf("downloading", "verifying", "ready", "installing", "needs_permission")) return
        when {
            offer != null -> if (cur.offer != offer || cur.phase != "available") {
                if (cur.offer?.versionCode != offer.versionCode) TLog.i(TAG, "update ${offer.versionName} (${offer.versionCode}) available from ${offer.source.javaClass.simpleName}")
                _state.update { it.copy(phase = "available", offer = offer, message = "") }
                // device owner: Android installs without asking, so dedicated phones update themselves
                if (dev.trinity.admin.DeviceControl.isOwner(context) && autoTried != offer.versionCode) {
                    autoTried = offer.versionCode
                    TLog.i(TAG, "device owner: installing ${offer.versionName} silently")
                    downloadAndInstall()
                }
            }
            !quiet || cur.phase == "checking" -> _state.update { it.copy(phase = "uptodate", offer = null, message = "Trinity $versionName is the newest version.") }
        }
    }

    private fun fetchGitHubOffer(): UpdateOffer? {
        val json = httpText(RELEASES_API)
        val releases = TrinityJson.decodeFromString(ListSerializer(GhRelease.serializer()), json)
        val rel = UpdatePolicy.pickRelease(releases, includePrerelease()) ?: return null
        val manifestUrl = rel.assets.first { it.name == UpdatePolicy.MANIFEST_ASSET }.url
        val m = TrinityJson.decodeFromString(UpdateManifest.serializer(), httpText(manifestUrl))
        if (m.minSdk > Build.VERSION.SDK_INT) return null
        val apk = rel.assets.firstOrNull { it.name == m.apk } ?: return null
        return UpdateOffer(
            versionCode = m.versionCode, versionName = m.versionName, sha256 = m.sha256.lowercase(), size = m.size,
            notes = rel.body.orEmpty().trim(), source = UpdateSource.GitHub(apk.url, rel.htmlUrl),
        )
    }

    /** Downloads, verifies and hands the APK to Android's installer. Needs an Activity in front for the confirmation. */
    fun downloadAndInstall() {
        val offer = _state.value.offer ?: return
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                val owner = dev.trinity.admin.DeviceControl.isOwner(context)
                if (!owner && !context.packageManager.canRequestPackageInstalls()) {
                    _state.update { it.copy(phase = "needs_permission", message = "Allow Trinity to install updates, then tap Install again.") }
                    openInstallPermission()
                    return@launch
                }
                val file = File(dir(), "trinity-${offer.versionCode}.apk")
                if (!(file.exists() && file.length() == offer.size && Downloader.sha256(file) == offer.sha256)) {
                    download(offer, file)
                }
                _state.update { it.copy(phase = "verifying", fraction = 1f) }
                verify(offer, file)
                _state.update { it.copy(phase = "installing", message = if (owner) "Installing silently (device owner)…" else "Confirm the update in the Android dialog.") }
                install(file)
            } catch (t: Throwable) {
                TLog.e(TAG, "update failed", t)
                _state.update { it.copy(phase = "error", message = "Update failed: ${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    private fun download(offer: UpdateOffer, file: File) {
        val urls = when (val s = offer.source) {
            is UpdateSource.GitHub -> listOf(s.apkUrl)
            is UpdateSource.Peer -> s.urls
        }
        var last: Throwable? = null
        for (u in urls) {
            try {
                _state.update { it.copy(phase = "downloading", fraction = 0f, message = "") }
                fetchTo(u, file, offer.size)
                return
            } catch (t: Throwable) { last = t; TLog.w(TAG, "download from $u failed: ${t.message}") }
        }
        throw last ?: IllegalStateException("no download source")
    }

    private fun fetchTo(url: String, file: File, expected: Long) {
        val part = File(file.path + ".part")
        part.delete()
        val conn = open(url, timeoutMs = 60_000)
        val code = conn.responseCode
        if (code != 200) { conn.disconnect(); error("HTTP $code") }
        val total = if (expected > 0) expected else conn.contentLengthLong
        part.outputStream().use { out ->
            conn.inputStream.buffered(1 shl 16).use { input ->
                val buf = ByteArray(1 shl 16)
                var have = 0L
                var lastEmit = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    have += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit > 250 && total > 0) { lastEmit = now; _state.update { it.copy(fraction = (have.toFloat() / total).coerceIn(0f, 1f)) } }
                }
            }
        }
        conn.disconnect()
        file.delete()
        check(part.renameTo(file)) { "rename failed" }
    }

    /** Integrity (size, SHA-256) and authenticity (same package, newer version, same signing certificate). */
    private fun verify(offer: UpdateOffer, file: File) {
        if (offer.size > 0 && file.length() != offer.size) { file.delete(); error("size mismatch") }
        val sha = Downloader.sha256(file)
        if (!sha.equals(offer.sha256, ignoreCase = true)) { file.delete(); error("checksum mismatch") }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: run { file.delete(); error("not a valid APK") }
        if (archive.packageName != context.packageName) { file.delete(); error("wrong package ${archive.packageName}") }
        val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode.toInt() else @Suppress("DEPRECATION") archive.versionCode
        if (code <= versionCode) { file.delete(); error("not newer ($code)") }
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (certDigests(archive) != certDigests(installed) || certDigests(archive).isEmpty()) {
            file.delete(); error("signed with a different key – refusing to install")
        }
    }

    private fun certDigests(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners?.toList().orEmpty()
        else @Suppress("DEPRECATION") p.signatures?.toList().orEmpty()
        return sigs.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private suspend fun install(file: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("trinity.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 1 shl 16) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION_INSTALL_RESULT)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, intent, flags)
            TLog.i(TAG, "installer session $id committed (${file.length()} bytes)")
            session.commit(pi.intentSender)
        }
    }

    internal fun onInstallStatus(status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> _state.update { it.copy(phase = "idle", message = "Updated.") }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.update { it.copy(phase = "available", message = "Update cancelled.") }
            else -> _state.update { it.copy(phase = "error", message = "Android refused the update: ${message ?: "status $status"}") }
        }
    }

    private fun openInstallPermission() {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }.onFailure { TLog.w(TAG, "cannot open install permission screen", it) }
    }

    /** Called on the next start: when the user came back from the permission screen, the state is retried by tapping Install. */
    fun permissionMaybeGranted() {
        if (_state.value.phase == "needs_permission" && context.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(phase = "available", message = "") }
        }
    }

    private fun dir() = File(context.cacheDir, "updates").apply { mkdirs() }

    /** Removes downloaded APKs that are not newer than the installed build. */
    private fun cleanup() {
        dir().listFiles()?.forEach { f ->
            val code = f.name.removePrefix("trinity-").substringBefore('.').toIntOrNull()
            if (code == null || code <= versionCode) f.delete()
        }
    }

    private fun open(url: String, timeoutMs: Int = 15_000): HttpURLConnection {
        var u = URL(url)
        repeat(8) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", "Trinity-Android/$versionName")
            c.setRequestProperty("Accept", if (url.startsWith("https://api.github.com")) "application/vnd.github+json" else "*/*")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            return c
        }
        error("too many redirects")
    }

    private fun httpText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode} for $url")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    companion object {
        private const val TAG = "Update"
        const val REPO = "desquerteur/trinity"
        const val RELEASES_API = "https://api.github.com/repos/$REPO/releases?per_page=15"
        const val CHECK_INTERVAL_MS = 6 * 3600_000L
        const val ACTION_INSTALL_RESULT = "dev.trinity.INSTALL_RESULT"
    }
}

/** Receives the PackageInstaller result; asks the user to confirm when Android needs it. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        TLog.i("Update", "installer status $status ${msg.orEmpty()}")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT))
            confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        TrinityApp.runtime.updates.onInstallStatus(status, msg)
    }
}

/**
 * After an update Android kills the old process and does not restart anything. This receiver brings
 * the node back: persisted settings (system key, roles, portable mode) are loaded and it rejoins.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        TLog.i("Update", "package replaced – now ${BuildConfig.VERSION_NAME}, restarting the node")
        if (TrinityApp.runtime.store.current.onboarded) {
            TrinityService.start(context)
            // as device owner (silent update) bring the face back too, so the wake word keeps its microphone
            if (dev.trinity.admin.DeviceControl.isOwner(context)) dev.trinity.admin.DeviceControl.openAfterBoot(context)
        }
    }
}
