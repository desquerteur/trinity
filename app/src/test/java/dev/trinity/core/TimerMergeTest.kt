package dev.trinity.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerMergeTest {
    private val now = 1_000_000_000L
    private fun t(id: String, inMs: Long = 60_000) = SharedTimer(id, "timer", "", now + inMs)

    @Test fun unionOfBothSides() {
        val base = SystemConfig(timers = listOf(t("a")))
        val r = TimerMerge.merge(base, listOf(t("b")), emptyMap(), now)
        assertEquals(listOf("a", "b"), r.timers.map { it.id })
    }

    @Test fun tombstoneWinsOverAStaleCopy() {
        // phone B deleted "a" while offline; the coordinator still has it
        val base = SystemConfig(timers = listOf(t("a"), t("b")))
        val r = TimerMerge.merge(base, listOf(t("a")), mapOf("a" to now), now)
        assertEquals(listOf("b"), r.timers.map { it.id })
        // and a later merge of the stale copy cannot bring it back
        val r2 = TimerMerge.merge(r, listOf(t("a")), emptyMap(), now + 1000)
        assertEquals(listOf("b"), r2.timers.map { it.id })
    }

    @Test fun orderDoesNotMatter() {
        val a = TimerMerge.merge(TimerMerge.merge(SystemConfig(), listOf(t("x")), emptyMap(), now), emptyList(), mapOf("x" to now), now)
        val b = TimerMerge.merge(TimerMerge.merge(SystemConfig(), emptyList(), mapOf("x" to now), now), listOf(t("x")), emptyMap(), now)
        assertEquals(a.timers, b.timers)
        assertTrue(a.timers.isEmpty())
    }

    @Test fun oldFiredItemsAndTombstonesExpire() {
        val base = SystemConfig(timers = listOf(t("old", -TimerMerge.KEEP_FIRED_MS - 1)), timerGone = mapOf("z" to now - 3 * 24 * 3_600_000L))
        val r = TimerMerge.merge(base, emptyList(), emptyMap(), now)
        assertTrue(r.timers.isEmpty())
        assertTrue(r.timerGone.isEmpty())
    }
}
