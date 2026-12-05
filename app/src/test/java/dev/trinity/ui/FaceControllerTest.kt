package dev.trinity.ui

import dev.trinity.voice.EyeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class MoodMachineTest {
    @Test
    fun pokesInARowEscalateFromCalmToSulking() {
        val m = MoodMachine()
        assertEquals(Mood.CALM, m.mood)
        m.poke()
        assertEquals("one poke only hurts", Mood.CALM, m.mood)
        m.poke()
        assertEquals(Mood.ANNOYED, m.mood)
        assertEquals("irritated, not yet grumpy", 0f, m.grumpiness, 0.001f)
        m.poke()
        assertEquals(Mood.ANNOYED, m.mood)
        assertTrue("grumpy now", m.grumpiness > 0.2f)
        m.poke()
        assertEquals(Mood.SULKING, m.mood)
    }

    @Test
    fun everyMoodDecaysBackToCalm() {
        val m = MoodMachine()
        repeat(5) { m.poke() }
        assertEquals(Mood.SULKING, m.mood)
        var sawAnnoyed = false
        var seconds = 0
        while (m.mood != Mood.CALM && seconds < 120) {
            m.update(1f)
            seconds++
            if (m.mood == Mood.ANNOYED) sawAnnoyed = true
        }
        assertEquals(Mood.CALM, m.mood)
        assertTrue("sulking fades through annoyed, not straight to calm", sawAnnoyed)
        assertTrue("he sulks for a while ($seconds s)", seconds in 10..60)
    }

    @Test
    fun moodDoesNotFlickerAtTheThreshold() {
        val m = MoodMachine()
        m.poke(); m.poke() // 0.4 -> annoyed
        m.update(3f)       // 0.28: below the entry threshold, above the exit threshold
        assertEquals(Mood.ANNOYED, m.mood)
        m.update(5f)       // 0.08
        assertEquals(Mood.CALM, m.mood)
    }

    @Test
    fun pettingCalmsHimDownMuchFasterThanWaiting() {
        val m = MoodMachine()
        repeat(5) { m.poke() }
        var strokes = 0
        while (m.mood != Mood.CALM && m.mood != Mood.HAPPY && strokes < 1000) { m.pet(0.05f); m.update(0.05f); strokes++ }
        assertTrue("calm after ${strokes * 0.05f} s of petting", strokes * 0.05f < 5f)
    }

    @Test
    fun pettingMakesHimHappyAndThatFadesToo() {
        val m = MoodMachine()
        repeat(30) { m.pet(0.05f) }
        assertEquals(Mood.HAPPY, m.mood)
        repeat(30) { m.update(1f) }
        assertEquals(Mood.CALM, m.mood)
    }

    @Test
    fun aPokeSpoilsTheGoodMood() {
        val m = MoodMachine()
        repeat(20) { m.pet(0.05f) } // affection 0.4
        assertEquals(Mood.HAPPY, m.mood)
        m.poke()
        assertEquals(Mood.CALM, m.mood)
    }
}

class FaceControllerTest {
    private val frame = 1f / 60f

    private fun FaceController.run(seconds: Float) {
        var t = 0f
        while (t < seconds) { update(frame); t += frame }
    }

    private fun FaceController.maxOpen(eye: Int, seconds: Float): Float {
        var best = 0f
        var t = 0f
        while (t < seconds) { update(frame); best = maxOf(best, eyeOpen[eye]); t += frame }
        return best
    }

    @Test
    fun aPokedEyeSlamsShutStaysClosedAndReopens() {
        val c = FaceController(Random(1))
        c.run(0.5f)
        c.poke(-1)
        c.run(0.1f)
        assertTrue("poked eye is shut", c.eyeOpen[0] < 0.1f)
        c.run(0.3f)
        assertTrue("and stays shut for a moment", c.eyeOpen[0] < 0.1f)
        assertTrue("the other eye is open again, wincing", c.eyeOpen[1] > 0.3f)
        c.run(3f)
        assertTrue("it opens again", c.maxOpen(0, 0.5f) > 0.85f)
    }

    @Test
    fun shoutingMakesHimFlinchAndHeRecovers() {
        val c = FaceController(Random(2))
        c.state = EyeState.LISTENING
        c.micLevel = 0.5f
        c.run(1f)
        assertTrue(c.flinchAmount < 0.05f)
        val normalWidth = c.eyeW[0]
        c.micLevel = 0.95f
        c.run(0.1f)
        assertTrue("a short peak is not shouting", c.flinchAmount < 0.05f)
        c.run(0.3f)
        assertTrue("flinch ${c.flinchAmount}", c.flinchAmount > 0.6f)
        assertTrue("he shrinks back", c.eyeW[0] < normalWidth)
        c.micLevel = 0.5f
        c.run(2.5f)
        assertTrue("recovered ${c.flinchAmount}", c.flinchAmount < 0.1f)
    }

    @Test
    fun whisperingMakesHimLeanIn() {
        val c = FaceController(Random(3))
        c.state = EyeState.LISTENING
        c.micLevel = 0.5f
        c.run(1f)
        assertTrue(c.leanInAmount < 0.05f)
        c.micLevel = 0.12f
        c.run(3f)
        assertTrue("lean ${c.leanInAmount}", c.leanInAmount > 0.7f)
        c.micLevel = 0.5f
        c.run(3f)
        assertTrue("back ${c.leanInAmount}", c.leanInAmount < 0.15f)
    }

    @Test
    fun loudnessOnlyMattersWhileListening() {
        val c = FaceController(Random(4))
        c.state = EyeState.IDLE
        c.micLevel = 1f
        c.run(2f)
        assertTrue(c.flinchAmount < 0.05f)
        c.micLevel = 0.1f
        c.run(3f)
        assertTrue(c.leanInAmount < 0.05f)
    }

    @Test
    fun slowStrokesOverTheHeadMakeHappyClosedEyes() {
        val c = FaceController(Random(5))
        c.run(0.3f)
        var ms = 0L
        c.touchDown(-0.6f, -1f, FaceZone.HEAD, ms)
        var t = 0f
        while (t < 4.5f) { // 0.8 eye widths per second, turning round every 1.5 s
            val phase = (t % 3f) / 1.5f
            val x = if (phase < 1f) -0.6f + 1.2f * phase else 0.6f - 1.2f * (phase - 1f)
            ms += 16
            c.touchMove(x, -1f, FaceZone.HEAD, ms, true)
            c.update(0.016f)
            t += 0.016f
        }
        assertEquals(Mood.HAPPY, c.mood.mood)
        assertTrue("smile ${c.smile}", c.smile > 0.6f)
        assertTrue("not dizzy ${c.dizzyAmount}", c.dizzyAmount < 0.1f)
        c.touchUp()
        c.run(3f)
        assertTrue("the happy arch relaxes after the hand is gone", c.smile < 0.45f)
    }

    @Test
    fun fastRubbingMakesHimDizzyAndItWearsOff() {
        val c = FaceController(Random(6))
        c.run(0.3f)
        var ms = 0L
        c.touchDown(0f, -1f, FaceZone.HEAD, ms)
        var t = 0f
        while (t < 2f) { // 4 Hz back and forth
            ms += 16
            c.touchMove(0.5f * sin(2.0 * PI * 4.0 * t).toFloat(), -1f, FaceZone.HEAD, ms, true)
            c.update(0.016f)
            t += 0.016f
        }
        assertTrue("dizzy ${c.dizzyAmount}", c.dizzyAmount > 0.5f)
        c.touchUp()
        c.run(4f)
        assertTrue("worn off ${c.dizzyAmount}", c.dizzyAmount < 0.05f)
    }

    @Test
    fun eyesFollowTheFingerButNotWhenSulking() {
        val c = FaceController(Random(7))
        c.run(0.3f)
        c.touchDown(1.4f, 0f, FaceZone.RIGHT_SIDE, 0L)
        c.run(0.6f)
        assertTrue("looks at the finger ${c.gazeX}", c.gazeX > 0.5f)
        c.touchUp()
        repeat(5) { c.poke(1) }
        assertEquals(Mood.SULKING, c.mood.mood)
        c.run(1.5f)
        c.touchDown(1.4f, 0f, FaceZone.RIGHT_SIDE, 5000L)
        c.run(0.8f)
        assertTrue("looks away from the finger ${c.gazeX}", c.gazeX < -0.4f)
    }

    @Test
    fun reactionsAreBriefWhileTheSystemIsBusy() {
        val idle = FaceController(Random(8))
        val busy = FaceController(Random(8))
        busy.state = EyeState.THINKING
        idle.run(0.5f); busy.run(0.5f)
        idle.poke(-1); busy.poke(-1)
        idle.run(1.0f); busy.run(1.0f)
        assertTrue("still recovering when idle", idle.eyeOpen[0] < 0.4f)
        // THINKING itself is a narrowed eye (0.62); the poked eye must be back there already
        assertTrue("already back while thinking ${busy.eyeOpen[0]} vs ${busy.eyeOpen[1]}", busy.eyeOpen[0] > busy.eyeOpen[1] * 0.85f)
    }

    @Test
    fun outputsStayFiniteAndInRangeThroughEverything() {
        val rnd = Random(9)
        val c = FaceController(Random(10))
        var ms = 0L
        var touching = false
        for (step in 0 until 20_000) {
            if (step % 240 == 0) c.state = EyeState.values()[rnd.nextInt(EyeState.values().size)]
            c.micLevel = rnd.nextFloat()
            c.ttsLevel = rnd.nextFloat()
            c.speed = 0.5f + rnd.nextFloat() * 1.5f
            ms += 16
            when (rnd.nextInt(40)) {
                0 -> { c.touchDown(rnd.nextFloat() * 4f - 2f, rnd.nextFloat() * 4f - 2f, FaceZone.values()[rnd.nextInt(7)], ms); touching = true }
                1 -> { c.touchUp(); touching = false }
                2 -> c.poke(rnd.nextInt(3) - 1, rnd.nextBoolean())
                3 -> c.startle()
                4 -> c.longPress()
                else -> if (touching) c.touchMove(rnd.nextFloat() * 4f - 2f, rnd.nextFloat() * 4f - 2f, FaceZone.values()[rnd.nextInt(7)], ms, true)
            }
            c.update(if (step % 500 == 0) 0.4f else 0.016f) // now and then a long hitch
            for (i in 0..1) {
                assertTrue("open", c.eyeOpen[i] in 0.03f..1f)
                assertTrue("lid", c.eyeLid[i] in 0f..0.8f)
                assertTrue("w ${c.eyeW[i]}", c.eyeW[i].isFinite() && c.eyeW[i] > 0.1f && c.eyeW[i] < 4f)
                assertTrue("h ${c.eyeH[i]}", c.eyeH[i].isFinite() && c.eyeH[i] > 0.1f && c.eyeH[i] < 4f)
                assertTrue("x ${c.eyeX[i]}", c.eyeX[i].isFinite() && c.eyeX[i] > -2f && c.eyeX[i] < 2f)
                assertTrue("y ${c.eyeY[i]}", c.eyeY[i].isFinite() && c.eyeY[i] > -2f && c.eyeY[i] < 2f)
                assertTrue("tilt", c.eyeTilt[i].isFinite() && c.eyeSlant[i].isFinite())
            }
            assertTrue("smile", c.smile in 0f..1f)
            assertTrue("glow/rot", c.glow.isFinite() && c.faceRot.isFinite())
        }
    }
}

class FaceLayoutTest {
    @Test
    fun zonesOfALandscapePhone() {
        val l = FaceLayout()
        l.set(2400f, 1080f, "soft")
        val eyeOffset = l.gap / 2f + l.baseW / 2f
        assertEquals(FaceZone.LEFT_EYE, l.zoneAt(l.cx - eyeOffset, l.cy))
        assertEquals(FaceZone.RIGHT_EYE, l.zoneAt(l.cx + eyeOffset, l.cy))
        assertEquals(FaceZone.HEAD, l.zoneAt(l.cx, 150f))
        assertEquals(FaceZone.CHIN, l.zoneAt(l.cx + 100f, 950f))
        assertEquals(FaceZone.LEFT_SIDE, l.zoneAt(300f, l.cy))
        assertEquals(FaceZone.RIGHT_SIDE, l.zoneAt(2100f, l.cy))
        assertEquals("outer margin", FaceZone.REST, l.zoneAt(20f, l.cy))
        assertEquals("top edge", FaceZone.REST, l.zoneAt(l.cx, 20f))
    }

    @Test
    fun aPortraitPhoneKeepsFreeAreaForTheMenu() {
        val l = FaceLayout()
        l.set(1080f, 2400f, "round")
        assertEquals(FaceZone.REST, l.zoneAt(l.cx, 200f))
        assertEquals(FaceZone.REST, l.zoneAt(l.cx, 2200f))
        assertEquals(FaceZone.HEAD, l.zoneAt(l.cx, l.cy - l.baseW))
        assertEquals(FaceZone.CHIN, l.zoneAt(l.cx, l.cy + l.baseW))
        assertEquals(0f, l.faceX(l.cx), 0.0001f)
        assertEquals(1f, l.faceY(l.cy + l.baseW), 0.0001f)
    }
}
