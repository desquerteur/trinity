package dev.trinity.intelligence

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelStartupTest {
    private class FakeServer(scope: CoroutineScope) {
        var policy = "split"
        var process: String? = null
        var ready = false
        var failStop = false
        var cleanupGate: CompletableDeferred<Unit>? = null
        val errors = mutableListOf<Exception>()
        val launches = mutableListOf<String>()
        val health = mutableMapOf<String, CompletableDeferred<Boolean>>()
        val fallbacks = mutableListOf<String>()

        val startup = ModelStartup<String>(
            scope,
            invalidate = { ready = false },
            stop = {
                check(!failStop) { "old process still alive" }
                process = null
            },
            ready = { ready && process == it },
            valid = { policy == it },
            onError = { errors.add(it) },
            start = { key, publish ->
                assertNull("only one process may own the server slot", process)
                launches.add(key)
                process = key
                var accepted = false
                try {
                    if (health.getOrPut(key) { CompletableDeferred() }.await()) {
                        accepted = publish { ready = true }
                    } else {
                        // Model the gate before setting failure metadata or attempting fallback.
                        publish { fallbacks.add(key) }
                    }
                    accepted
                } finally {
                    if (!accepted) withContext(NonCancellable) {
                        cleanupGate?.await()
                        process = null
                    }
                }
            },
        )

        fun healthy(key: String) { health.getOrPut(key) { CompletableDeferred() }.complete(true) }
    }

    @Test
    fun duplicateReconcileAndDirectWaitersShareOneStartup() = runTest {
        val f = FakeServer(this)
        val automatic = f.startup.request("split")
        assertSame(automatic, f.startup.request("split"))
        val direct = launch { assertTrue(f.startup.request("split").await()) }
        val abandoned = launch { f.startup.request("split").await() }
        runCurrent()
        assertEquals(listOf("split"), f.launches)
        assertFalse(automatic.isCompleted)

        abandoned.cancel()
        f.healthy("split")
        direct.join()
        assertTrue(automatic.await())
        assertSame(automatic, f.startup.request("split"))
        assertTrue(f.startup.isCurrent(automatic))
        assertEquals(listOf("split"), f.launches)
    }

    @Test
    fun replacementAndStopCannotOvertakeCancelledStartupCleanup() = runTest {
        val f = FakeServer(this)
        val split = f.startup.request("split")
        runCurrent()
        val cleanup = CompletableDeferred<Unit>()
        f.cleanupGate = cleanup
        f.policy = "new-model"
        val queued = f.startup.request("new-model")
        val stop = f.startup.request(null)
        f.policy = "portable"
        val direct = f.startup.request("portable")
        assertFalse(split.await())
        assertFalse(queued.await())
        assertFalse(stop.await())
        runCurrent()
        assertFalse(f.ready)
        assertEquals("split", f.process) // Old process (and its leases) still exist during cleanup.
        assertFalse(direct.isCompleted)
        assertEquals(listOf("split"), f.launches)

        cleanup.complete(Unit)
        f.healthy("portable")
        assertTrue(direct.await())
        assertEquals("portable", f.process)
        assertEquals(listOf("split", "portable"), f.launches)
        assertTrue(f.fallbacks.isEmpty())
    }

    @Test
    fun changedPolicyRejectsHealthResultEvenBeforeNextReconcile() = runTest {
        val f = FakeServer(this)
        val old = f.startup.request("split")
        runCurrent()
        f.policy = "single"
        f.healthy("split")
        assertFalse(old.await())
        assertNull(f.process)
        assertFalse(f.ready)
    }

    @Test
    fun changedPolicyCannotStartStaleFallback() = runTest {
        val f = FakeServer(this)
        val old = f.startup.request("split")
        runCurrent()
        f.policy = "single"
        f.health.getValue("split").complete(false)
        assertFalse(old.await())
        assertTrue(f.fallbacks.isEmpty())
        assertNull(f.process)
    }

    @Test
    fun staleReceiptCannotAuthorizeANewerInstanceOfSamePlan() = runTest {
        val f = FakeServer(this)
        f.healthy("split")
        val first = f.startup.request("split")
        assertTrue(first.await())
        val stop = f.startup.request(null)
        assertFalse(stop.await())
        assertNull(f.process)
        assertFalse(f.startup.isCurrent(first))
        val next = f.startup.request("split")
        assertTrue(next.await())
        assertTrue(f.startup.isCurrent(next))
        assertFalse(f.startup.isCurrent(first))
        assertEquals(listOf("split", "split"), f.launches)
    }

    @Test
    fun failedStopNeverStartsAnotherProcessAndCanBeRetried() = runTest {
        val f = FakeServer(this)
        f.healthy("split")
        assertTrue(f.startup.request("split").await())
        f.policy = "single"
        f.failStop = true
        assertFalse(f.startup.request("single").await())
        assertEquals("split", f.process)
        assertFalse(f.ready)
        assertEquals(1, f.errors.size)

        f.failStop = false
        f.healthy("single")
        assertTrue(f.startup.request("single").await())
        assertEquals("single", f.process)
        assertEquals(listOf("split", "single"), f.launches)
    }
}
