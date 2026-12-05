package dev.trinity

import dev.trinity.cluster.Arbitration
import dev.trinity.cluster.Crypto
import dev.trinity.cluster.Election
import dev.trinity.cluster.FrameCodec
import dev.trinity.cluster.InferenceRouter
import dev.trinity.cluster.Msg
import dev.trinity.cluster.PairRequest
import dev.trinity.cluster.PairingClient
import dev.trinity.cluster.PairingWindow
import dev.trinity.core.KnownMember
import dev.trinity.core.PowerState
import dev.trinity.core.Role
import dev.trinity.core.RolePolicy
import dev.trinity.core.SystemConfig
import dev.trinity.core.TrinityJson
import dev.trinity.intelligence.SentenceSplitter
import dev.trinity.cluster.PairGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RolePolicyTest {
    private val all = setOf(Role.VOICE_SATELLITE, Role.INFERENCE_WORKER, Role.COORDINATOR, Role.STANDALONE, Role.API_HOST)

    @Test fun dockedKeepsAllRoles() {
        val r = RolePolicy.effectiveRoles(all, true, PowerState(true, 80, 30f), otherInferenceOnline = true, localInferenceMinBattery = 40)
        assertEquals(all, r)
    }

    @Test fun portableOnBatteryBecomesVoiceSatellite() {
        val r = RolePolicy.effectiveRoles(all, true, PowerState(false, 80, 30f), otherInferenceOnline = true, localInferenceMinBattery = 40)
        assertTrue(Role.VOICE_SATELLITE in r)
        assertFalse(Role.INFERENCE_WORKER in r)
        assertFalse(Role.COORDINATOR in r)
    }

    @Test fun portableAloneKeepsLocalInferenceWhenBatteryHigh() {
        val r = RolePolicy.effectiveRoles(all, true, PowerState(false, 80, 30f), otherInferenceOnline = false, localInferenceMinBattery = 40)
        assertTrue(Role.INFERENCE_WORKER in r)
        assertFalse(Role.COORDINATOR in r)
    }

    @Test fun portableAloneLowBatteryDropsInference() {
        val r = RolePolicy.effectiveRoles(all, true, PowerState(false, 30, 30f), otherInferenceOnline = false, localInferenceMinBattery = 40)
        assertFalse(Role.INFERENCE_WORKER in r)
    }

    @Test fun portableOffKeepsRolesOnBatteryUnlessCritical() {
        assertEquals(all, RolePolicy.effectiveRoles(all, false, PowerState(false, 50, 30f), true, 40))
        assertFalse(Role.INFERENCE_WORKER in RolePolicy.effectiveRoles(all, false, PowerState(false, 10, 30f), true, 40))
    }

    @Test fun overheatingDropsInference() {
        assertFalse(Role.INFERENCE_WORKER in RolePolicy.effectiveRoles(all, true, PowerState(true, 100, 47f), true, 40))
    }
}

class ArbitrationTest {
    private fun ev(id: String, conf: Float, snr: Float, at: Long, session: Boolean = false, level: Float = -30f) =
        Msg.WakeEvent("e$id", id, conf, level, snr, at, session, 0)

    @Test fun higherSnrAndConfidenceWins() {
        val w = Arbitration.pick(listOf(ev("a", 0.8f, 10f, 1000), ev("b", 0.9f, 25f, 1050)))
        assertEquals("b", w?.deviceId)
    }

    @Test fun loudnessAloneDoesNotWin() {
        // a is much louder but has worse SNR and confidence
        val w = Arbitration.pick(listOf(ev("a", 0.75f, 6f, 1000, level = -5f), ev("b", 0.9f, 20f, 1000, level = -40f)))
        assertEquals("b", w?.deviceId)
    }

    @Test fun openSessionIsPreferred() {
        val w = Arbitration.pick(listOf(ev("a", 0.9f, 20f, 1000), ev("b", 0.85f, 18f, 1000, session = true)))
        assertEquals("b", w?.deviceId)
    }

    @Test fun deterministicTieBreak() {
        val w = Arbitration.pick(listOf(ev("b", 0.9f, 20f, 1000), ev("a", 0.9f, 20f, 1000)))
        assertEquals("a", w?.deviceId)
    }
}

class ElectionTest {
    private fun c(id: String, charging: Boolean, ram: Long, coord: Boolean = true) =
        Election.Candidate(id, if (coord) setOf(Role.COORDINATOR) else setOf(Role.VOICE_SATELLITE), charging, ram, 0)

    @Test fun chargingDeviceWins() {
        assertEquals("b", Election.best(listOf(c("a", false, 8000), c("b", true, 3000)))?.deviceId)
    }

    @Test fun ineligibleNeverWins() {
        assertNull(Election.best(listOf(c("a", true, 8000, coord = false))))
    }

    @Test fun tieBreakLowerIdWins() {
        assertEquals("a", Election.best(listOf(c("b", true, 4000), c("a", true, 4000)))?.deviceId)
    }

    @Test fun higherTermWinsSplitBrain() {
        assertTrue(Election.shouldYield(3, c("a", true, 8000), 4, c("b", false, 1000)))
        assertFalse(Election.shouldYield(5, c("a", false, 1000), 4, c("b", true, 8000)))
    }

    @Test fun sameTermLowerRankYields() {
        assertTrue(Election.shouldYield(4, c("a", false, 8000), 4, c("b", true, 1000)))
        assertFalse(Election.shouldYield(4, c("b", true, 1000), 4, c("a", false, 8000)))
    }
}

class RouterTest {
    @Test fun skipsDrainingAndPrefersIdleCharging() {
        val nodes = listOf(
            InferenceRouter.Node("a", true, true, 0, 20f, true, 30f, false),
            InferenceRouter.Node("b", true, false, 2, 10f, false, 30f, false),
            InferenceRouter.Node("c", true, false, 0, 8f, true, 30f, false),
        )
        assertEquals("c", InferenceRouter.pick(nodes)?.deviceId)
        assertEquals("b", InferenceRouter.pick(nodes, exclude = setOf("c"))?.deviceId)
    }

    @Test fun noneReady() {
        assertNull(InferenceRouter.pick(listOf(InferenceRouter.Node("a", false, false, 0, 0f, true, 30f, false))))
    }
}

class CryptoTest {
    private fun grant() = PairGrant("sys-1", "Home", Crypto.enc(ByteArray(32) { 7 }), 3, "coord", listOf(KnownMember("coord", "Kitchen", listOf("192.168.1.5"), 47800)), SystemConfig())

    @Test fun frameRoundTripAndTamper() {
        val key = Crypto.random(32)
        val a = FrameCodec("sys", key)
        val sealed = a.seal("{\"x\":1}")
        assertEquals("{\"x\":1}", a.open(sealed))
        assertNull(FrameCodec("other-sys", key).open(sealed))
        assertNull(FrameCodec("sys", Crypto.random(32)).open(sealed))
    }

    @Test fun pairingWithQrToken() {
        val w = PairingWindow("Home")
        val client = PairingClient("qr", w.token, "dev-2")
        val resp = w.handle(client.request("Phone 2", "Kitchen")) { grant() }
        assertTrue(resp.ok)
        val g = client.open(resp)
        assertEquals("sys-1", g.systemId)
        assertTrue(w.closed)
    }

    @Test fun pairingWithCode() {
        val w = PairingWindow("Home")
        val client = PairingClient("code", w.code.toByteArray(), "dev-3")
        val g = client.open(w.handle(client.request("Phone 3", "")) { grant() })
        assertEquals(3, g.term)
    }

    @Test fun wrongCodeRejectedAndWindowClosesAfterFive() {
        val w = PairingWindow("Home")
        val wrong = if (w.code == "000000") "111111" else "000000"
        repeat(5) {
            val c = PairingClient("code", wrong.toByteArray(), "x")
            assertFalse(w.handle(c.request("x", "")) { grant() }.ok)
        }
        assertTrue(w.closed)
        val ok = PairingClient("code", w.code.toByteArray(), "y")
        assertFalse(w.handle(ok.request("y", "")) { grant() }.ok)
    }

    @Test fun eavesdroppedRequestCannotBeReplayedWithOtherKey() {
        val w = PairingWindow("Home")
        val real = PairingClient("qr", w.token, "dev-2").request("P", "")
        val forged = PairRequest(mode = "qr", deviceId = "evil", name = "E", room = "", pub = real.pub, mac = real.mac)
        assertFalse(w.handle(forged) { grant() }.ok)
    }

    @Test fun messagesSerialize() {
        val m: Msg = Msg.WakeEvent("e", "d", 0.9f, -30f, 15f, 1L, false, 0)
        val s = TrinityJson.encodeToString(Msg.serializer(), m)
        assertTrue(s.contains("\"t\":\"wake\""))
        assertNotNull(TrinityJson.decodeFromString(Msg.serializer(), s) as? Msg.WakeEvent)
    }
}

class SentenceSplitterTest {
    @Test fun splitsCompleteSentencesOnly() {
        val s = SentenceSplitter()
        val out = mutableListOf<String>()
        "Es ist jetzt zehn Uhr dreißig am Morgen. Das Wetter wird z.B. sonnig mit 3.5 Grad. Noch".split("").forEach { out += s.push(it) }
        assertEquals("Es ist jetzt zehn Uhr dreißig am Morgen.", out[0])
        assertEquals("Noch", s.flush())
    }
}
