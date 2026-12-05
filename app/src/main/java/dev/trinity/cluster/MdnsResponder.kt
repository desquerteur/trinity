package dev.trinity.cluster

import dev.trinity.core.TLog
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import kotlin.concurrent.thread

/**
 * Minimal mDNS responder (RFC 6762) that answers A queries for one host name, e.g. "trinity.local".
 * Only the current coordinator answers ([active]), so the name always points at the device that
 * leads the system; when the role moves (failover, portable hand-over) the new coordinator answers.
 * Android's own NSD cannot publish a free host name, so this listens on 224.0.0.251:5353 itself
 * (shared with the system responder via SO_REUSEADDR; needs the Wi-Fi multicast lock).
 */
class MdnsResponder(
    private val hostName: () -> String,
    private val active: () -> Boolean,
    private val addresses: () -> List<String>,
) {
    @Volatile private var running = false
    private var socket: MulticastSocket? = null
    private var worker: Thread? = null
    private var announcedFor = ""

    fun start() {
        if (running) return
        running = true
        worker = thread(name = "trinity-mdns", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }

    private fun loop() {
        val group = InetAddress.getByName("224.0.0.251")
        try {
            val s = MulticastSocket(null as java.net.SocketAddress?)
            s.reuseAddress = true
            s.bind(InetSocketAddress(5353))
            s.timeToLive = 255
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.supportsMulticast() && it.inetAddresses.toList().any { a -> a is Inet4Address } }
                .forEach { ni -> runCatching { s.joinGroup(InetSocketAddress(group, 5353), ni) } }
            s.soTimeout = 2000
            socket = s
            TLog.i(TAG, "mDNS responder listening for ${hostName()}")
            val buf = ByteArray(9000)
            while (running) {
                maybeAnnounce(s, group)
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { continue }
                if (!active()) continue
                val q = parseQuery(buf, p.length) ?: continue
                val name = hostName().lowercase()
                val hit = q.questions.firstOrNull { it.name.lowercase() == name && (it.type == 1 || it.type == 255) } ?: continue
                val resp = answer(q.id, name, addresses(), legacy = p.port != 5353) ?: continue
                // QU bit or legacy (non-5353) querier: reply unicast, else to the group
                if (p.port != 5353 || hit.unicast) s.send(DatagramPacket(resp, resp.size, p.address, p.port))
                if (p.port == 5353) s.send(DatagramPacket(resp, resp.size, group, 5353))
            }
        } catch (t: Throwable) {
            if (running) TLog.w(TAG, "mDNS responder stopped: ${t.message}")
        } finally {
            runCatching { socket?.close() }
            running = false
        }
    }

    /** Unsolicited announcement when this device becomes coordinator, so caches update at once. */
    private fun maybeAnnounce(s: MulticastSocket, group: InetAddress) {
        val key = if (active()) addresses().joinToString() else ""
        if (key == announcedFor) return
        announcedFor = key
        if (key.isEmpty()) return
        answer(0, hostName().lowercase(), addresses(), legacy = false)?.let { r ->
            runCatching { s.send(DatagramPacket(r, r.size, group, 5353)) }
            TLog.i(TAG, "announced ${hostName()} -> $key")
        }
    }

    data class Question(val name: String, val type: Int, val unicast: Boolean)
    data class Query(val id: Int, val questions: List<Question>)

    companion object {
        private const val TAG = "mDNS"

        fun parseQuery(b: ByteArray, len: Int): Query? = runCatching {
            if (len < 12) return null
            val flags = u16(b, 2)
            if (flags and 0x8000 != 0) return null // response
            val qd = u16(b, 4)
            var pos = 12
            val qs = mutableListOf<Question>()
            repeat(qd.coerceAtMost(16)) {
                val (name, next) = readName(b, pos, len)
                pos = next
                val type = u16(b, pos); val cls = u16(b, pos + 2)
                pos += 4
                qs += Question(name, type, cls and 0x8000 != 0)
            }
            Query(u16(b, 0), qs)
        }.getOrNull()

        private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

        private fun readName(b: ByteArray, start: Int, len: Int): Pair<String, Int> {
            val labels = mutableListOf<String>()
            var pos = start
            var end = -1
            var jumps = 0
            while (true) {
                require(pos < len)
                val l = b[pos].toInt() and 0xff
                if (l == 0) { pos++; break }
                if (l and 0xC0 == 0xC0) {
                    if (end < 0) end = pos + 2
                    pos = ((l and 0x3f) shl 8) or (b[pos + 1].toInt() and 0xff)
                    require(++jumps < 20)
                    continue
                }
                labels += String(b, pos + 1, l, Charsets.UTF_8)
                pos += 1 + l
            }
            return labels.joinToString(".") to (if (end >= 0) end else pos)
        }

        /** Builds a response with one A record per IPv4 address (cache-flush, TTL 120 s). */
        fun answer(id: Int, name: String, addrs: List<String>, legacy: Boolean): ByteArray? {
            val v4 = addrs.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() as? Inet4Address }
                .filter { !it.isLoopbackAddress && !it.address.let { a -> (a[0].toInt() and 0xff) == 100 } }
            if (v4.isEmpty()) return null
            val o = ByteArrayOutputStream()
            fun w16(v: Int) { o.write(v shr 8 and 0xff); o.write(v and 0xff) }
            w16(if (legacy) id else 0); w16(0x8400); w16(0); w16(v4.size); w16(0); w16(0)
            for (a in v4) {
                name.split('.').forEach { l -> val bytes = l.toByteArray(); o.write(bytes.size); o.write(bytes) }
                o.write(0)
                w16(1); w16(if (legacy) 1 else 0x8001)
                val ttl = if (legacy) 10 else 120
                w16(ttl shr 16); w16(ttl and 0xffff)
                w16(4); o.write(a.address)
            }
            return o.toByteArray()
        }
    }
}
