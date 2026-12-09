package dev.trinity.timers

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Controlled playback exercises the same lifecycle gate used by TimerManager, without audio. */
@OptIn(ExperimentalCoroutinesApi::class)
class RingQueueTest {
    private class Rig {
        val queue = RingQueue()
        val gone = mutableSetOf<String>()
        val events = mutableListOf<String>()
        var shown: String? = null
        var notification: String? = null
        var activeJob: Job? = null

        suspend fun ring(id: String, admitted: () -> Unit = {}, notify: () -> Unit = {}, play: suspend () -> Unit) {
            queue.ring(
                admit = { job ->
                    if (id in gone) false else {
                        shown = id
                        activeJob = job
                        events += "show:$id"
                        admitted()
                        true
                    }
                },
                play = {
                    notification = id
                    events += "notify:$id"
                    notify()
                    events += "play:$id"
                    play()
                },
                finish = {
                    shown = null
                    activeJob = null
                    notification = null
                    gone += id
                    events += "finish:$id"
                },
            )
        }
    }

    @Test fun queuedRingCannotReplacePlayingRingAndCleanupPrecedesHandover() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        val b = CompletableDeferred<Unit>()
        launch { r.ring("a") { a.await() } }
        runCurrent()
        launch { r.ring("b") { b.await() } }
        runCurrent()
        assertEquals("a", r.shown)
        assertEquals("a", r.notification)
        assertEquals(listOf("show:a", "notify:a", "play:a"), r.events)
        a.complete(Unit)
        runCurrent()
        assertEquals("b", r.shown)
        assertEquals("b", r.notification)
        assertEquals(listOf("show:a", "notify:a", "play:a", "finish:a", "show:b", "notify:b", "play:b"), r.events)
        b.complete(Unit)
        runCurrent()
        assertNull(r.shown)
        assertNull(r.notification)
    }

    @Test fun tombstoneWhileQueuedSuppressesEverySideEffectOfThatRing() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        launch { r.ring("a") { a.await() } }
        runCurrent()
        launch { r.ring("b") { fail("obsolete timer must not play") } }
        runCurrent()
        r.gone += "b"
        assertEquals("a", r.shown)
        a.complete(Unit)
        runCurrent()
        assertEquals(listOf("show:a", "notify:a", "play:a", "finish:a"), r.events)
    }

    @Test fun cancellingWaiterDoesNotCleanUpActiveRing() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        launch { r.ring("a") { a.await() } }
        runCurrent()
        val waiter = launch { r.ring("b") { fail("cancelled waiter must not play") } }
        runCurrent()
        waiter.cancel()
        runCurrent()
        assertEquals("a", r.shown)
        assertEquals("a", r.notification)
        assertFalse("b" in r.gone)
        a.complete(Unit)
        runCurrent()
        assertEquals(1, r.events.count { it.startsWith("finish:") })
    }

    @Test fun cancellingActiveRingCleansUpOnceAndAdmitsNext() = runTest {
        val r = Rig()
        val a = launch { r.ring("a") { CompletableDeferred<Unit>().await() } }
        runCurrent()
        launch { r.ring("b") { } }
        runCurrent()
        a.cancel()
        runCurrent()
        assertTrue(a.isCancelled)
        assertEquals(listOf("show:a", "notify:a", "play:a", "finish:a", "show:b", "notify:b", "play:b", "finish:b"), r.events)
    }

    @Test fun playbackFailureCleansUpAndReleasesQueue() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        var failed = false
        launch {
            try { r.ring("a") { a.await(); error("playback failed") } }
            catch (_: IllegalStateException) { failed = true }
        }
        runCurrent()
        launch { r.ring("b") { } }
        runCurrent()
        a.complete(Unit)
        runCurrent()
        assertTrue(failed)
        assertEquals(1, r.events.count { it == "finish:a" })
        assertTrue(r.events.indexOf("finish:a") < r.events.indexOf("show:b"))
        assertNull(r.shown)
    }

    @Test fun notificationFailureStillRunsCleanup() = runTest {
        val r = Rig()
        try {
            r.ring("a", notify = { error("notification failed") }) { fail("must not play") }
            fail("failure must propagate")
        } catch (_: IllegalStateException) { }
        assertEquals(listOf("show:a", "notify:a", "finish:a"), r.events)
        assertNull(r.shown)
        assertNull(r.notification)
        r.ring("b") { }
        assertEquals("finish:b", r.events.last())
    }

    @Test fun queueWaitsForPlaybackCompletionIncludingCosmeticTail() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        launch { r.ring("a") { a.await(); delay(600) } }
        runCurrent()
        launch { r.ring("b") { } }
        runCurrent()
        a.complete(Unit)
        runCurrent()
        advanceTimeBy(599)
        runCurrent()
        assertEquals("a", r.shown)
        assertFalse(r.events.contains("show:b"))
        advanceTimeBy(1)
        runCurrent()
        assertTrue(r.events.contains("play:b"))
    }

    @Test fun alreadyObsoleteRingAcquiresNoResourcesAndDoesNoCleanup() = runTest {
        val r = Rig()
        r.gone += "a"
        r.ring("a") { fail("must not play") }
        assertTrue(r.events.isEmpty())
        assertNull(r.shown)
    }

    @Test fun threeQueuedRingsPlayInAdmissionOrder() = runTest {
        val r = Rig()
        val a = CompletableDeferred<Unit>()
        launch { r.ring("a") { a.await() } }
        runCurrent()
        launch { r.ring("b") { } }
        runCurrent()
        launch { r.ring("c") { } }
        runCurrent()
        a.complete(Unit)
        runCurrent()
        assertEquals(listOf("play:a", "play:b", "play:c"), r.events.filter { it.startsWith("play:") })
        assertNull(r.notification)
    }

    @Test fun stopLatchedDuringAdmissionPreventsPlaybackAndStillCleansUp() = runTest {
        val r = Rig()
        val a = launch {
            r.ring("a", admitted = { r.gone += "a"; r.activeJob!!.cancel() }) {
                fail("Stop after admission but before playback must not be lost")
            }
        }
        runCurrent()
        assertTrue(a.isCancelled)
        assertEquals(listOf("show:a", "finish:a"), r.events)
        assertNull(r.notification)
        launch { r.ring("b") { } }
        runCurrent()
        assertTrue(r.events.contains("play:b"))
    }

    @Test fun stoppingActiveRingDoesNotCancelQueuedRing() = runTest {
        val r = Rig()
        launch { r.ring("a") { CompletableDeferred<Unit>().await() } }
        runCurrent()
        launch { r.ring("b") { } }
        runCurrent()
        r.gone += "a"
        r.activeJob!!.cancel()
        runCurrent()
        assertTrue(r.events.contains("finish:a"))
        assertTrue(r.events.contains("play:b"))
        assertTrue(r.events.contains("finish:b"))
    }

}
