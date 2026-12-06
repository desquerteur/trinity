package dev.trinity.core

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/** Real hardware measurements of this device, sent with every heartbeat (spec §12/§13). */
@Serializable
data class DeviceStatus(
    val model: String = "",
    val androidSdk: Int = 0,
    val cpuVariant: String = "",
    val cores: Int = 0,
    val bigCores: Int = 0,
    val ramTotalMb: Long = 0,
    val ramFreeMb: Long = 0,
    val storageFreeMb: Long = 0,
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val temperatureC: Float = 0f,
    val cpuLoad: Float = -1f,
    val llmModel: String = "",
    val llmReady: Boolean = false,
    val sttReady: Boolean = false,
    val ttsReady: Boolean = false,
    val tokensPerSecond: Float = 0f,
    val activeRequests: Int = 0,
    val draining: Boolean = false,
    val addresses: List<String> = emptyList(),
    /** Port of this phone's RPC worker for combined compute; 0 = not running. */
    val rpcPort: Int = 0,
    /** RPC workers the model on this phone is split across (combined compute head); empty = alone. */
    val rpcPeers: List<String> = emptyList(),
    /** Installed Trinity build; peers with an older build offer to update from this device. */
    val appVersionCode: Int = 0,
    val appVersionName: String = "",
    val apkSha256: String = "",
    val apkSize: Long = 0,
)

/**
 * CPU feature detection, core topology and network helpers.
 * Variant selection and big-core detection adapted from DistAI (MIT, app/.../Native.kt).
 */
object DeviceProbe {
    /** v86 (i8mm), v82 (dotprod+fp16) or v8 (baseline); features must be present on every core. */
    val cpuVariant: String by lazy {
        val perCore = runCatching {
            File("/proc/cpuinfo").readLines()
                .filter { it.startsWith("Features") }
                .map { it.substringAfter(':').trim().split(Regex("\\s+")).toSet() }
        }.getOrDefault(emptyList())
        fun all(vararg f: String) = perCore.isNotEmpty() && perCore.all { core -> f.all { it in core } }
        when {
            all("asimddp", "fphp", "i8mm") -> "v86"
            all("asimddp", "fphp") -> "v82"
            else -> "v8"
        }
    }

    fun cores(): Int = Runtime.getRuntime().availableProcessors()

    /** Number of "big" cores (highest max frequency), at least 2. */
    fun bigCores(): Int {
        val freqs = (0 until cores()).mapNotNull { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
        if (freqs.isEmpty()) return maxOf(2, cores() / 2)
        val min = freqs.min()
        val big = freqs.count { it > min }
        return maxOf(2, if (big > 0) big else freqs.size)
    }

    fun memInfoMb(ctx: Context): Pair<Long, Long> {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return (mi.totalMem / 1048576) to (mi.availMem / 1048576)
    }

    fun storageFreeMb(ctx: Context): Long = runCatching { StatFs(ctx.filesDir.path).availableBytes / 1048576 }.getOrDefault(0)

    /** All non-loopback IPv4 addresses (Wi-Fi, Ethernet, VPN such as Tailscale 100.x), Wi-Fi first; never mobile data. */
    fun ipv4Addresses(): List<String> = runCatching {
        val mobile = listOf("rmnet", "ccmni", "pdp", "v4-rmnet")
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && mobile.none { m -> it.name.startsWith(m) } }
            .sortedBy {
                when {
                    it.name.startsWith("wlan") || it.name.startsWith("eth") -> 0
                    it.name.startsWith("tun") -> 2
                    else -> 1
                }
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    fun primaryIp(): String? = ipv4Addresses().firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.") }
        ?: ipv4Addresses().firstOrNull()

    fun modelName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    /** System-wide CPU load from /proc/stat between two calls (often unreadable on Android 8+; then -1). */
    private var lastIdle = 0L
    private var lastTotal = 0L
    fun cpuLoad(): Float = runCatching {
        val parts = File("/proc/stat").bufferedReader().use { it.readLine() }.split(Regex("\\s+")).drop(1).filter { it.isNotEmpty() }.map { it.toLong() }
        val idle = parts[3] + parts.getOrElse(4) { 0 }
        val total = parts.sum()
        val dIdle = idle - lastIdle
        val dTotal = total - lastTotal
        lastIdle = idle; lastTotal = total
        if (dTotal <= 0) -1f else 1f - dIdle.toFloat() / dTotal
    }.getOrDefault(-1f)
}

/** Tracks charging state, battery level and battery temperature (sticky ACTION_BATTERY_CHANGED). */
class PowerMonitor(private val context: Context) {
    private val _state = MutableStateFlow(read(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))))
    val state: StateFlow<PowerState> = _state

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_BATTERY_CHANGED) _state.value = read(i)
            else _state.value = read(c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        }
    }

    fun start() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        context.registerReceiver(receiver, f)
    }

    fun stop() = runCatching { context.unregisterReceiver(receiver) }

    private fun read(i: Intent?): PowerState {
        if (i == null) return PowerState(charging = true, batteryPercent = -1, temperatureC = 0f)
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        return PowerState(charging = plugged != 0, batteryPercent = if (level < 0) -1 else level * 100 / scale, temperatureC = temp)
    }
}
