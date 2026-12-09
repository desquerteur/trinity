package dev.trinity.timers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingQueueTest {
    private fun queue() = RingQueue<String> { it }

    @Test fun singleRingShowsThenClears() {
        val q = queue()
        assertEquals("a", q.start("a"))
        assertNull(q.end("a"))
        assertNull(q.current)
    }

    @Test fun olderRingEndingKeepsNewerShown() {
        val q = queue()
        q.start("a")
        q.start("b")
        // the regression: "a" ending used to clear the board while "b" still rang
        assertEquals("b", q.end("a"))
        assertEquals("b", q.current)
        assertNull(q.end("b"))
    }

    @Test fun newerRingEndingFallsBackToOlder() {
        val q = queue()
        q.start("a")
        q.start("b")
        assertEquals("a", q.end("b"))
        assertNull(q.end("a"))
    }

    @Test fun endingUnknownOrTwiceIsHarmless() {
        val q = queue()
        q.start("a")
        assertEquals("a", q.end("x"))
        assertNull(q.end("a"))
        assertNull(q.end("a"))
        assertEquals(0, q.size)
    }

    @Test fun restartingSameRingDoesNotDuplicate() {
        val q = queue()
        q.start("a")
        q.start("b")
        q.start("a")
        assertEquals(2, q.size)
        assertEquals("b", q.end("a"))
    }
}
