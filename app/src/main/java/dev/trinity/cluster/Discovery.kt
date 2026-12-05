package dev.trinity.cluster

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.trinity.core.TLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** A Trinity device seen on the local network via mDNS / DNS-SD. */
data class Discovered(
    val serviceName: String,
    val host: String,
    val port: Int,
    val deviceId: String,
    val deviceName: String,
    /** First 8 hex chars of sha256(systemId), empty if the device is not paired yet. */
    val systemTag: String,
    val systemName: String,
    val coordinator: Boolean,
    val term: Long,
    val seenAt: Long,
)

/**
 * Android Network Service Discovery: announces this device as _trinity._tcp and keeps a live list
 * of other Trinity devices (spec §4). The TXT record carries no secrets.
 */
class Discovery(private val context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _found = MutableStateFlow<Map<String, Discovered>>(emptyMap())
    val found: StateFlow<Map<String, Discovered>> = _found
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)
    private var ownServiceName: String? = null
    private var lastAttrs: Map<String, String> = emptyMap()

    fun advertise(deviceId: String, port: Int, attrs: Map<String, String>) {
        if (attrs == lastAttrs && regListener != null) return
        unadvertise()
        lastAttrs = attrs
        val info = NsdServiceInfo().apply {
            serviceName = "Trinity-${deviceId.take(8)}"
            serviceType = NSD_TYPE
            setPort(port)
            attrs.forEach { (k, v) -> setAttribute(k, v.take(60)) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(si: NsdServiceInfo) { ownServiceName = si.serviceName; TLog.i(TAG, "advertised ${si.serviceName}") }
            override fun onRegistrationFailed(si: NsdServiceInfo, err: Int) { TLog.w(TAG, "register failed $err"); regListener = null }
            override fun onServiceUnregistered(si: NsdServiceInfo) {}
            override fun onUnregistrationFailed(si: NsdServiceInfo, err: Int) {}
        }
        regListener = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { TLog.w(TAG, "register", it); regListener = null }
    }

    fun unadvertise() {
        regListener?.let { runCatching { nsd.unregisterService(it) } }
        regListener = null
    }

    fun startDiscovery() {
        if (discListener != null) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("trinity-mdns").apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { TLog.i(TAG, "discovery started") }
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, err: Int) { TLog.w(TAG, "discovery failed $err"); discListener = null }
            override fun onStopDiscoveryFailed(type: String, err: Int) {}
            override fun onServiceFound(si: NsdServiceInfo) {
                if (si.serviceName == ownServiceName) return
                resolveQueue.add(si); resolveNext()
            }
            override fun onServiceLost(si: NsdServiceInfo) {
                _found.update { it - si.serviceName }
            }
        }
        discListener = l
        runCatching { nsd.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { TLog.w(TAG, "discover", it); discListener = null }
    }

    /** Re-resolves everything (TXT records change when roles/terms change). */
    fun refresh() {
        stopDiscovery()
        startDiscovery()
    }

    fun stopDiscovery() {
        discListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discListener = null
        multicastLock?.let { runCatching { it.release() } }
        multicastLock = null
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (!resolving.compareAndSet(false, true)) return
        val si = resolveQueue.poll() ?: run { resolving.set(false); return }
        runCatching {
            nsd.resolveService(si, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, err: Int) {
                    resolving.set(false); resolveNext()
                }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val host = if (Build.VERSION.SDK_INT >= 34) s.hostAddresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress ?: s.hostAddresses.firstOrNull()?.hostAddress
                    else s.host?.hostAddress
                    val a = s.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) ?: "" }
                    if (host != null && a["app"] == "trinity") {
                        val d = Discovered(
                            serviceName = s.serviceName, host = host, port = s.port,
                            deviceId = a["did"] ?: "", deviceName = a["name"] ?: s.serviceName,
                            systemTag = a["sys"] ?: "", systemName = a["sysname"] ?: "",
                            coordinator = a["coord"] == "1", term = a["term"]?.toLongOrNull() ?: 0,
                            seenAt = System.currentTimeMillis(),
                        )
                        _found.update { it + (s.serviceName to d) }
                    }
                    resolving.set(false); resolveNext()
                }
            })
        }.onFailure { resolving.set(false) }
    }

    fun stop() { unadvertise(); stopDiscovery() }

    companion object {
        private const val TAG = "NSD"
        fun systemTag(systemId: String) = if (systemId.isEmpty()) "" else
            Crypto.sha256(systemId.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    }
}
