package dev.trinity.cluster

import android.net.Uri
import dev.trinity.core.KnownMember
import dev.trinity.core.SystemConfig
import dev.trinity.core.TrinityJson
import kotlinx.serialization.Serializable
import java.security.SecureRandom

@Serializable
data class PairRequest(
    val v: Int = PROTOCOL_VERSION,
    val mode: String, // qr | code
    val deviceId: String,
    val name: String,
    val room: String,
    val pub: String,
    val mac: String,
)

@Serializable
data class PairResponse(
    val ok: Boolean,
    val error: String? = null,
    val pub: String = "",
    val box: String = "",
    val mac: String = "",
)

/** What a new device receives: the system identity and key, sealed with an ECDH-derived key. */
@Serializable
data class PairGrant(
    val systemId: String,
    val systemName: String,
    val systemKey: String,
    val term: Long,
    val coordinatorId: String,
    val members: List<KnownMember>,
    val system: SystemConfig,
)

/** Contents of the pairing QR code. */
data class PairInvite(val hosts: List<String>, val port: Int, val token: ByteArray, val systemName: String) {
    fun toUri(): String = Uri.Builder().scheme("trinity").authority("pair")
        .appendQueryParameter("v", PROTOCOL_VERSION.toString())
        .appendQueryParameter("h", hosts.joinToString(","))
        .appendQueryParameter("p", port.toString())
        .appendQueryParameter("t", Crypto.enc(token))
        .appendQueryParameter("n", systemName)
        .build().toString()

    companion object {
        fun parse(s: String): PairInvite? = runCatching {
            val u = Uri.parse(s.trim())
            if (u.scheme != "trinity" || u.host != "pair") return null
            PairInvite(
                hosts = u.getQueryParameter("h")!!.split(',').filter { it.isNotBlank() },
                port = u.getQueryParameter("p")!!.toInt(),
                token = Crypto.dec(u.getQueryParameter("t")!!),
                systemName = u.getQueryParameter("n") ?: "",
            )
        }.getOrNull()
    }
}

/**
 * Secure pairing (spec §4): an existing member opens a pairing window that accepts either the
 * 128-bit token from the QR code or a 6-digit one-time code (manual entry). The joining device
 * proves knowledge of that secret with an HMAC over its ephemeral ECDH public key; both sides then
 * derive a key from ECDH + secret, and the system key travels only encrypted under it.
 * The window closes after 10 minutes, after a successful pairing, or after 5 wrong attempts.
 */
class PairingWindow(val systemName: String, private val validMs: Long = 10 * 60_000) {
    val token: ByteArray = Crypto.random(16)
    val code: String = "%06d".format(SecureRandom().nextInt(1_000_000))
    private val opened = System.currentTimeMillis()
    private var failures = 0
    var closed = false; private set
    val expiresAt get() = opened + validMs

    fun secretFor(mode: String): ByteArray? = when (mode) {
        "qr" -> token
        "code" -> code.toByteArray()
        else -> null
    }

    @Synchronized
    fun handle(req: PairRequest, grant: () -> PairGrant): PairResponse {
        if (closed || System.currentTimeMillis() > expiresAt) return PairResponse(false, "pairing window closed")
        val secret = secretFor(req.mode) ?: return PairResponse(false, "bad mode")
        val pub = runCatching { Crypto.dec(req.pub) }.getOrNull() ?: return PairResponse(false, "bad key")
        val expected = Crypto.hmac(secret, "join".toByteArray(), pub, req.deviceId.toByteArray())
        if (!Crypto.constantTimeEquals(expected, runCatching { Crypto.dec(req.mac) }.getOrDefault(ByteArray(0)))) {
            failures++
            if (failures >= 5) closed = true
            return PairResponse(false, "wrong code")
        }
        val kp = Crypto.ecKeyPair()
        val shared = Crypto.ecdh(kp, Crypto.publicKey(pub))
        val k = Crypto.hkdf(shared, secret, "trinity-pair-v1".toByteArray())
        val boxJson = TrinityJson.encodeToString(PairGrant.serializer(), grant())
        val box = Crypto.seal(k, boxJson.toByteArray(), "pair".toByteArray())
        val ownPub = kp.public.encoded
        val mac = Crypto.hmac(secret, "grant".toByteArray(), ownPub, box)
        closed = true
        return PairResponse(true, null, Crypto.enc(ownPub), Crypto.enc(box), Crypto.enc(mac))
    }
}

/** Joining side of the pairing protocol (pure; HTTP transport is done by the caller). */
class PairingClient(private val mode: String, private val secret: ByteArray, private val deviceId: String) {
    private val kp = Crypto.ecKeyPair()

    fun request(name: String, room: String): PairRequest {
        val pub = kp.public.encoded
        val mac = Crypto.hmac(secret, "join".toByteArray(), pub, deviceId.toByteArray())
        return PairRequest(mode = mode, deviceId = deviceId, name = name, room = room, pub = Crypto.enc(pub), mac = Crypto.enc(mac))
    }

    fun open(resp: PairResponse): PairGrant {
        check(resp.ok) { resp.error ?: "pairing refused" }
        val pub = Crypto.dec(resp.pub)
        val box = Crypto.dec(resp.box)
        val expected = Crypto.hmac(secret, "grant".toByteArray(), pub, box)
        check(Crypto.constantTimeEquals(expected, Crypto.dec(resp.mac))) { "pairing answer not authentic" }
        val k = Crypto.hkdf(Crypto.ecdh(kp, Crypto.publicKey(pub)), secret, "trinity-pair-v1".toByteArray())
        val json = Crypto.open(k, box, "pair".toByteArray()) ?: error("cannot decrypt pairing answer")
        return TrinityJson.decodeFromString(PairGrant.serializer(), json.toString(Charsets.UTF_8))
    }
}
