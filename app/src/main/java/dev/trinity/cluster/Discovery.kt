package dev.trinity.cluster

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.trinity.core.TLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.async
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
    /** Known only from the LAN sweep (/info); mDNS entries do not carry it. */
    val pairing: Boolean = false,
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

    /**
     * Fallback when multicast (mDNS) is filtered by the router: asks every address of the own /24
     * networks directly for /info on the cluster port. Unicast usually still works where mDNS does not.
     */
    suspend fun sweep(ownAddrs: List<String>): List<Discovered> = kotlinx.coroutines.coroutineScope {
        val prefixes = ownAddrs.filter { it.count { c -> c == '.' } == 3 && !it.startsWith("127.") && !it.startsWith("100.") }
            .map { it.substringBeforeLast('.') }.distinct().take(3)
        val sem = kotlinx.coroutines.sync.Semaphore(48)
        val jobs = prefixes.flatMap { p ->
            (1..254).map { i ->
                val host = "$p.$i"
                async(kotlinx.coroutines.Dispatchers.IO) {
                    if (host in ownAddrs) return@async null
                    sem.acquire()
                    try { probe(host) } finally { sem.release() }
                }
            }
        }
        val out = jobs.mapNotNull { it.await() }
        if (out.isNotEmpty()) {
            TLog.i(TAG, "LAN sweep found ${out.size} Trinity device(s): ${out.joinToString { it.host }}")
            _found.update { m -> m + out.associateBy { "sweep-${it.host}" }.filterKeys { k -> m.values.none { it.host == k.removePrefix("sweep-") } } }
        }
        out
    }

    private fun probe(host: String): Discovered? = runCatching {
        val s = java.net.Socket()
        s.connect(java.net.InetSocketAddress(host, CLUSTER_PORT), 500)
        s.close()
        val c = java.net.URL("http://$host:$CLUSTER_PORT/info").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 1500; c.readTimeout = 1500
        val j = org.json.JSONObject(c.inputStream.bufferedReader().readText()); c.disconnect()
        if (j.optString("app") != "trinity") return null
        Discovered(
            serviceName = "sweep-$host", host = host, port = CLUSTER_PORT, deviceId = j.optString("did"), deviceName = j.optString("name", host),
            systemTag = j.optString("sys"), systemName = j.optString("sysname"), coordinator = j.optBoolean("coord"), term = j.optLong("term"),
            seenAt = System.currentTimeMillis(), pairing = j.optBoolean("pairing"),
        )
    }.getOrNull()

    companion object {
        private const val TAG = "NSD"
        fun systemTag(systemId: String) = if (systemId.isEmpty()) "" else
            Crypto.sha256(systemId.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    }
}
