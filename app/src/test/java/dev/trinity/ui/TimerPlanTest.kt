package dev.trinity.ui

import dev.trinity.timers.TimerItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the timer layout to the numbers of the design preview (docs/timer-concepts/preview.js,
 * plan()). If one of these fails, the app and style.md no longer describe the same screen.
 */
class TimerPlanTest {
    private val now = 1_000_000_000_000L
    private val pasta = TimerItem("pasta", "timer", "Pasta", now + 222_000, 600_000, now)
    private val tea = TimerItem("tea", "timer", "Tea", now + 485_000, 540_000, now)
    private val eggs = TimerItem("eggs", "timer", "Eggs", now + 94_000, 420_000, now)
    private val bins = TimerItem("bins", "reminder", "Put the bins out", now + 9 * 3_600_000L, 0, now)
    private val alarm = TimerItem("wake", "alarm", "Wake up", now + 20 * 3_600_000L, 0, now)
    private val long = TimerItem("long", "timer", "Backup", now + 443_696_000L, 500_000_000L, now)
    private val mixed = listOf(pasta, tea, bins, alarm)

    private fun scene(items: List<TimerItem>, ringing: TimerItem? = null, paused: Map<String, Long> = emptyMap()) =
        timerScene(items, ringing, now, de = false, pausedLeft = paused)!!

    private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, 0.05f)

    @Test fun countdownFormatting() {
        assertEquals("00:00", clockLeft(-1))
        assertEquals("00:01", clockLeft(1))
        assertEquals("10:00", clockLeft(599_999))
        assertEquals("59:59", clockLeft(3_599_000))
        assertEquals("1:00:00", clockLeft(3_599_999))
        assertEquals("123:14:56", clockLeft(443_696_000))
    }

    @Test fun runningLeadsPausedWaitsScheduledNeverLeads() {
        assertEquals("pasta", scene(mixed).lead.id)
        assertEquals(listOf("tea", "bins", "wake"), scene(mixed).rest.map { it.id })
        val paused = mapOf("eggs" to 94_000L)
        assertEquals(listOf("tea", "eggs", "bins", "wake"), scene(listOf(pasta, tea, eggs, bins, alarm), paused = paused).rest.map { it.id })
        val onlyPaused = scene(listOf(eggs, bins), paused = paused)
        assertEquals(TimerPhase.PAUSED, onlyPaused.phase)
        assertEquals("01:34", onlyPaused.text)
        assertNull(timerScene(listOf(bins, alarm), null, now, false))
        assertNull(timerScene(emptyList(), null, now, false))
    }

    @Test fun ringingShowsWhatMatters() {
        assertEquals("Time’s up", scene(mixed - pasta, pasta).text)
        assertEquals("Put the bins out", scene(listOf(tea, alarm), bins).text)
        assertTrue(scene(listOf(bins), alarm).timeLike)
        assertEquals(TimerPhase.RINGING, scene(listOf(pasta), pasta).phase)
        assertTrue(scene(listOf(pasta), pasta).rest.isEmpty())
    }

    @Test fun posterPortraitLeavesTheEyesAlone() {
        val p = timerPlan(TimerView.POSTER, PhoneScale, 411f, 914f, scene(mixed))
        near(0f, p.face.x); near(0f, p.face.y); near(411f, p.face.w); near(914f, p.face.h)
        near(16f, p.board.x); near(16f, p.board.y); near(379f, p.board.w); near(334.96f, p.board.h)
        near(144f, p.valueSize)
        assertEquals(2, p.rows); assertEquals(1, p.hidden)
        near(82f, timerPlan(TimerView.POSTER, PhoneScale, 411f, 914f, scene(listOf(long, bins, alarm))).valueSize)
        assertEquals(1, timerPlan(TimerView.POSTER, PhoneScale, 411f, 914f, scene(listOf(pasta, bins), paused = mapOf("pasta" to 222_000L))).rows)
    }

    @Test fun splitLandscapeKeepsTheFullValueAndThreeRows() {
        val p = timerPlan(TimerView.SPLIT, PhoneScale, 914f, 411f, scene(listOf(pasta, tea, eggs, bins, alarm), paused = mapOf("eggs" to 94_000L)))
        near(414.16f, p.board.x); near(483.84f, p.board.w); near(363f, p.board.h)
        near(144f, p.valueSize)
        assertEquals(3, p.rows); assertEquals(1, p.hidden)
        val small = timerPlan(TimerView.SPLIT, PhoneScale, 640f, 360f, scene(mixed))
        near(127f, small.valueSize); assertEquals(2, small.rows); assertEquals(1, small.hidden)
    }

    @Test fun orbitDialAndStandbyClockColumn() {
        val phone = timerPlan(TimerView.ORBIT, PhoneScale, 411f, 914f, scene(mixed))
        near(371f, phone.dial!!.w); near(114f, phone.valueSize); assertEquals(2, phone.rows); assertEquals(1, phone.hidden)
        val tablet = timerPlan(TimerView.ORBIT, TabletScale, 1138f, 711f, scene(mixed), clockStandby = true)
        near(593f, tablet.dial!!.w); near(183f, tablet.valueSize)
        assertEquals(0, tablet.rows); assertEquals(3, tablet.clockRows); assertEquals(0, tablet.hidden)
    }

    @Test fun stopIsBigAndClearOfTheEyes() {
        val poster = timerPlan(TimerView.POSTER, PhoneScale, 411f, 914f, scene(mixed - pasta, pasta))
        near(72f, poster.valueSize); assertEquals(0, poster.rows); assertEquals(3, poster.hidden)
        near(45.5f, poster.stop!!.x); near(802f, poster.stop!!.y); near(320f, poster.stop!!.w); near(64f, poster.stop!!.h)
        val landscape = timerPlan(TimerView.POSTER, PhoneScale, 914f, 411f, scene(listOf(tea, alarm), bins))
        near(523.5f, landscape.stop!!.x); near(268.03f, landscape.stop!!.y); assertEquals(1, landscape.lines)
        val split = timerPlan(TimerView.SPLIT, PhoneScale, 914f, 411f, scene(listOf(tea, alarm), bins))
        near(72f, split.valueSize); assertEquals(2, split.lines)
        near(414.16f, split.stop!!.x); near(315f, split.stop!!.y); near(480f, split.stop!!.w)
        val orbit = timerPlan(TimerView.ORBIT, PhoneScale, 411f, 914f, scene(listOf(tea, alarm), bins))
        near(57f, orbit.valueSize); assertEquals(2, orbit.lines)
    }
}
