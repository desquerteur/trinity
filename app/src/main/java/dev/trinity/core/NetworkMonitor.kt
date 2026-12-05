package dev.trinity.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL

data class NetState(
    /** Some network with validated internet access. */
    val internet: Boolean = false,
    /** Connected to Wi-Fi or Ethernet (needed to reach the other phones). */
    val lan: Boolean = false,
    /** IPv4 addresses of the Wi-Fi/Ethernet network, as Android reports them right now. */
    val lanAddresses: List<String> = emptyList(),
    /** Wi-Fi frequency in MHz (0 = unknown / not on Wi-Fi). */
    val wifiMhz: Int = 0,
    val changedAt: Long = 0,
) {
    /** "2.4 GHz", "5 GHz", "6 GHz" or "". */
    val wifiBand: String get() = when (wifiMhz) {
        in 2400..2500 -> "2.4 GHz"
        in 4900..5900 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        else -> ""
    }
}

/**
 * Watches connectivity so setup can insist on internet first, downloads resume the moment the
 * network comes back, and the pairing screen shows the address the phone really has right now.
 */
class NetworkMonitor(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<NetState> = _state
    private var registered = false

    fun start() {
        if (registered) return
        registered = true
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        }
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb) }
            .onFailure { TLog.w(TAG, "network callback", it) }
        val lanCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), lanCb)
        }
    }

    fun refresh() {
        val s = snapshot()
        if (s.copy(changedAt = 0) != _state.value.copy(changedAt = 0)) {
            TLog.i(TAG, "network: internet=${s.internet} lan=${s.lan} ${s.lanAddresses}")
            _state.value = s
        }
    }

    @Suppress("DEPRECATION")
    private fun snapshot(): NetState = runCatching {
        var internet = false
        var lan = false
        val addrs = mutableListOf<String>()
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) internet = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                lan = true
                cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.mapNotNull { it.hostAddress }?.let { addrs += it }
            }
        }
        val mhz = if (lan) runCatching {
            context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.connectionInfo?.frequency ?: 0
        }.getOrDefault(0).coerceAtLeast(0) else 0
        NetState(internet, lan, addrs.distinct(), mhz, System.currentTimeMillis())
    }.getOrDefault(NetState())

    companion object {
        private const val TAG = "Net"

        /** Real check that the model hosts answer (DNS + TLS), used by setup's network step. */
        suspend fun canReach(url: String = "https://huggingface.co/api/models?limit=1"): String? = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000; c.requestMethod = "GET"
                c.setRequestProperty("User-Agent", "Trinity-Android")
                val code = c.responseCode
                c.disconnect()
                if (code in 200..499) null else "HTTP $code"
            }.getOrElse { t -> "${t.javaClass.simpleName}: ${t.message ?: ""}".trim() }
        }
    }
}
