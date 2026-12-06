package dev.trinity.cluster

import org.junit.Assert.*
import org.junit.Test

class WakeArbitrationTest {
    @Test fun detachedDockedPeersAgreeRegardlessOfRosterOrder() {
        assertTrue(Arbitration.allowIsolated("a", listOf("b", "a"), false))
        assertFalse(Arbitration.allowIsolated("b", listOf("a", "b"), false))
    }

    @Test fun standaloneAndPortableRemainAvailable() {
        assertTrue(Arbitration.allowIsolated("b", emptyList(), false))
        assertTrue(Arbitration.allowIsolated("b", listOf("a"), true))
    }

    @Test fun simultaneousEqualSignalsHaveOneDeterministicWinner() {
        val a = Msg.WakeEvent("1", "a", .9f, -24f, 20f, 1000L, false, 0)
        val b = a.copy(eventId = "2", deviceId = "b")
        assertEquals(a, Arbitration.pick(listOf(b, a)))
    }
}
