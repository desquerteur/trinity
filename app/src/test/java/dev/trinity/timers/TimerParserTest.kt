package dev.trinity.timers

import dev.trinity.timers.TimerParser.Cmd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class TimerParserTest {
    /** Sunday, 6 December 2026, 10:47 local time. */
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 6, 10, 47, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(days: Int, h: Int, m: Int = 0) = Calendar.getInstance().apply {
        timeInMillis = now; add(Calendar.DAY_OF_MONTH, days); set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun parse(t: String, ringing: Boolean = false, hasItems: Boolean = false) = TimerParser.parse(t, now, ringing, hasItems, "Luna")

    private fun set(t: String): Cmd.Set {
        val c = parse(t)
        assertTrue("not a Set: \"$t\" -> $c", c is Cmd.Set)
        return c as Cmd.Set
    }

    private fun timer(t: String, ms: Long, label: String = "") {
        val c = set(t)
        assertEquals(t, "timer", c.kind)
        assertEquals(t, ms, c.durationMs)
        assertEquals(t, now + ms, c.fireAt)
        assertEquals(t, label, c.label)
    }

    @Test fun timers() {
        timer("Stell einen Timer auf 10 Minuten", 600_000)
        timer("Hey Luna, stell bitte einen Timer auf eine Minute", 60_000)
        timer("Timer 5 Minuten", 300_000)
        timer("Stell einen 10-Minuten-Timer", 600_000)
        timer("Timer auf eine halbe Stunde", 1_800_000)
        timer("Stell einen Timer auf 1 Stunde und 30 Minuten", 5_400_000)
        timer("Timer auf anderthalb Stunden", 5_400_000)
        timer("Stell einen Timer auf 2 Minuten 30 Sekunden", 150_000)
        timer("Stell einen Timer auf 20 Sekunden", 20_000)
        timer("Timer auf 5", 300_000)
        timer("Stell einen Nudeltimer auf 8 Minuten", 480_000, "Nudeltimer")
        timer("Stell einen Timer für die Nudeln auf 8 Minuten", 480_000, "Timer für die Nudeln")
        timer("set a timer for 5 minutes", 300_000)
        timer("set a timer for half an hour", 1_800_000)
        timer("set a pasta timer for 8 minutes", 480_000, "pasta timer")
    }

    @Test fun reminders() {
        set("Erinnere mich morgen um 8 an den Müll").let {
            assertEquals("reminder", it.kind); assertEquals(at(1, 8), it.fireAt); assertEquals("den Müll", it.label); assertEquals("an", it.connector)
        }
        set("Erinnere mich in 20 Minuten, die Wäsche aufzuhängen").let {
            assertEquals(now + 1_200_000, it.fireAt); assertEquals("die Wäsche aufzuhängen", it.label)
        }
        set("Kannst du mich morgen um 8 daran erinnern, meine Mutter anzurufen").let {
            assertEquals(at(1, 8), it.fireAt); assertEquals("deine Mutter anzurufen", it.label)
        }
        // 8:00 is past at 10:47, so "um 8" means 20:00 today
        assertEquals(at(0, 20), set("Erinnere mich um 8 an den Film").fireAt)
        assertEquals(at(0, 19), set("Erinnere mich heute Abend an den Film").fireAt)
        // Sunday -> Monday is tomorrow; "halb 9" = 8:30
        set("Erinnere mich am Montag um halb 9 an den Zahnarzt").let { assertEquals(at(1, 8, 30), it.fireAt); assertEquals("den Zahnarzt", it.label) }
        set("remind me tomorrow at 7 pm to call my mom").let {
            assertEquals(at(1, 19), it.fireAt); assertEquals("call your mom", it.label); assertEquals("to", it.connector)
        }
    }

    @Test fun alarms() {
        set("Weck mich um 7").let { assertEquals("alarm", it.kind); assertEquals(at(1, 7), it.fireAt) }
        assertEquals(at(1, 6, 15), set("Weck mich um viertel 7").fireAt)
        assertEquals(at(1, 6, 45), set("Weck mich morgen um viertel vor 7").fireAt)
        assertEquals(at(1, 6, 30), set("Stell einen Wecker für 6:30").fireAt)
        set("Weck mich in 20 Minuten").let { assertEquals("alarm", it.kind); assertEquals(1_200_000, it.durationMs) }
        assertEquals(at(1, 7), set("wake me up at 7 am").fireAt)
    }

    @Test fun listCancelStop() {
        assertEquals(Cmd.ListAll("timer"), parse("Welche Timer laufen?"))
        assertEquals(Cmd.ListAll("timer"), parse("Wie lange läuft der Timer noch?"))
        assertEquals(Cmd.ListAll("reminder"), parse("Welche Erinnerungen habe ich?"))
        assertEquals(Cmd.ListAll("timer"), parse("how much time is left on my timer"))
        assertEquals(Cmd.ListAll(null), parse("Wie lange noch?", hasItems = true))
        (parse("Lösch den Nudeltimer") as Cmd.Cancel).let { assertEquals("timer", it.kind); assertTrue(it.words.toString(), "nudel" in it.words); assertTrue(!it.all) }
        (parse("Lösche alle Erinnerungen") as Cmd.Cancel).let { assertEquals("reminder", it.kind); assertTrue(it.all) }
        assertEquals("alarm", (parse("Mach den Wecker aus") as Cmd.Cancel).kind)
        assertEquals("timer", (parse("cancel the timer") as Cmd.Cancel).kind)
        assertEquals(Cmd.Stop, parse("Stopp"))
        assertEquals(Cmd.Stop, parse("Hey Luna, stopp"))
        assertEquals(Cmd.Stop, parse("Danke", ringing = true))
        assertEquals(Cmd.Stop, parse("Okay, ich bin wach", ringing = true))
        assertNull(parse("Danke"))
    }

    @Test fun askForTheTime() {
        val need = parse("Erinnere mich an den Müll") as Cmd.NeedTime
        assertEquals("reminder", need.kind); assertEquals("den Müll", need.label)
        TimerParser.completeTime("in 10 Minuten", now, need)!!.let { assertEquals(now + 600_000, it.fireAt); assertEquals("den Müll", it.label) }
        assertEquals(at(1, 8), TimerParser.completeTime("morgen um 8", now, need)!!.fireAt)
        val t = parse("Stell einen Timer") as Cmd.NeedTime
        assertEquals(300_000L, TimerParser.completeTime("5 Minuten", now, t)!!.durationMs)
    }

    @Test fun notForUs() {
        listOf(
            "Wie spät ist es?", "Was ist ein Timer?", "Erzähl mir einen Witz", "Wie wird das Wetter morgen um 8?",
            "Erinnerst du dich an mich?", "Sag mir Bescheid, wenn es regnet", "Wer ist der Bürgermeister von Salzburg?",
            "Was gibt es Neues in den Nachrichten?", "Wie viele Minuten hat eine Stunde?",
        ).forEach { assertNull(it, parse(it)) }
    }

    @Test fun texts() {
        assertEquals("10 Minuten", TimerText.dur(600_000, true))
        assertEquals("eine Minute", TimerText.dur(60_000, true))
        assertEquals("eine Stunde und 30 Minuten", TimerText.dur(5_400_000, true))
        assertEquals("2 Minuten und 30 Sekunden", TimerText.dur(150_000, true))
        val item = TimerItem("x", "timer", "", now + 600_000, 600_000, now)
        assertEquals("Okay, Timer auf 10 Minuten gestellt.", TimerText.confirm(item, "", now, true))
        assertEquals("Dein Timer über 10 Minuten ist abgelaufen.", TimerText.ring(item, true))
        assertEquals("Okay, Nudeltimer auf 8 Minuten gestellt.", TimerText.confirm(item.copy(label = "Nudeltimer", durationMs = 480_000), "", now, true))
        val rem = TimerItem("y", "reminder", "den Müll", at(1, 8), 0, now)
        assertEquals("Okay, ich erinnere dich morgen um 8 Uhr an den Müll.", TimerText.confirm(rem, "an", now, true))
        assertEquals("Erinnerung: den Müll.", TimerText.ring(rem, true))
        assertEquals("Okay, Wecker für morgen um 6 Uhr 30 gestellt.", TimerText.confirm(TimerItem("z", "alarm", "", at(1, 6, 30), 0, now), "", now, true))
        assertEquals("⏱ 9:42", TimerText.chip(item.copy(fireAt = now + 582_000), now, true))
    }
}
