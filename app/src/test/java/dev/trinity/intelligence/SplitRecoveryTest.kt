package dev.trinity.intelligence

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SplitRecoveryTest {
    private class FakeServer(scope: CoroutineScope) {
        var time = 0L
        var policy = "split"
        var process: String? = null
        var ready = false
        var active = 0
        var fittingInstalled = true
        var splitHealthy = true
        val launches = mutableListOf<String>()
        val recovery = SplitRecovery<String>({ time })
        val startup = ModelStartup<String>(scope,
            invalidate = { recovery.invalidateServing(); ready = false },
            stop = { process = null },
            ready = { recovery.ready(it, ready, process != null, active) },
            valid = { policy == it },
            onError = { throw AssertionError(it) },
            start = start@{ key, publish ->
                var attemptSplit = false
                if (!publish { recovery.select(key); attemptSplit = recovery.shouldAttemptSplit(key) }) return@start false
                assertNull("stop must precede replacement", process)
                if (attemptSplit) {
                    launches.add("split:$key")
                    if (splitHealthy) {
                        return@start publish {
                            process = "split:$key"
                            ready = true
                            recovery.servingSplit(key)
                        }
                    }
                    if (!publish { recovery.splitFailed(key, attempted = true) }) return@start false
                }
                if (!fittingInstalled) return@start false
                launches.add("local:$key")
                publish {
                    process = "local:$key"
                    ready = true
                    recovery.localReady(key)
                }
            },
        )
    }

    @Test fun deadServingSplitFallsBackImmediatelyWithPeersStillAdvertised() = runTest {
        val f = FakeServer(this)
        assertTrue(f.startup.request("split").await())
        f.process = null // Ready metadata and advertised workers have not changed.
        f.active = 1 // A failed request must not prevent recovery of a dead process.
        assertTrue(f.startup.request("split").await())
        assertEquals(listOf("split:split", "local:split"), f.launches)
        assertTrue(f.recovery.attempted("split"))
        assertEquals(0L, f.time) // No RPC reachability probe or split health timeout.
    }

    @Test fun retryIsBoundedAndNeverInterruptsAnActiveLiveFallback() = runTest {
        val f = FakeServer(this)
        f.startup.request("split").await()
        f.process = null
        val local = f.startup.request("split")
        assertTrue(local.await())
        f.time = 29_999
        assertSame(local, f.startup.request("split"))
        f.time = 30_000
        f.active = 1
        assertSame(local, f.startup.request("split"))
        f.active = 0
        assertTrue(f.startup.request("split").await())
        assertEquals(listOf("split:split", "local:split", "split:split"), f.launches)
        assertFalse(f.recovery.attempted("split"))
    }

    @Test fun changedPolicyDoesNotInheritFailureOrDeadServingIdentity() = runTest {
        val f = FakeServer(this)
        f.startup.request("split").await()
        f.process = null
        f.startup.request("split").await()
        f.policy = "new-workers"
        assertTrue(f.startup.request("new-workers").await())
        assertEquals("split:new-workers", f.process)
        assertFalse(f.recovery.attempted("split"))
        assertFalse(f.recovery.attempted("new-workers"))
    }

    @Test fun policyChangeBeforeRecoveryRunsRejectsStaleLocalFallback() = runTest {
        val f = FakeServer(this)
        f.startup.request("split").await()
        f.process = null
        val stale = f.startup.request("split")
        f.policy = "new-workers"
        runCurrent()
        assertFalse(stale.await())
        assertEquals(listOf("split:split"), f.launches)
        assertTrue(f.startup.request("new-workers").await())
        assertEquals("split:new-workers", f.process)
    }
    @Test fun noFittingInstalledModelNeverLoadsOversizedSplitModelLocally() = runTest {
        val f = FakeServer(this)
        f.startup.request("split").await()
        f.process = null
        f.fittingInstalled = false
        assertFalse(f.startup.request("split").await())
        assertFalse(f.startup.request("split").await())
        assertEquals(listOf("split:split"), f.launches)
        assertNull(f.process)
        f.time = 30_000
        assertTrue(f.startup.request("split").await())
        assertEquals(listOf("split:split", "split:split"), f.launches)
    }

    @Test fun failedRetryBacksOffAgainAndLocalDeathDoesNotCountAsSplitDeath() = runTest {
        val f = FakeServer(this)
        f.startup.request("split").await()
        f.process = null
        f.startup.request("split").await()
        f.time = 30_000
        f.splitHealthy = false
        f.startup.request("split").await()
        f.time = 59_999
        f.process = null
        f.startup.request("split").await()
        assertEquals(listOf("split:split", "local:split", "split:split", "local:split", "local:split"), f.launches)
        f.time = 60_000
        val local = f.startup.request("split")
        runCurrent()
        assertTrue(local.await())
        assertEquals(5, f.launches.size)
    }

    @Test fun invalidatedServingIdentityCannotQuarantineANewAttempt() {
        var time = 0L
        val recovery = SplitRecovery<String>({ time })
        recovery.servingSplit("old")
        recovery.invalidateServing()
        assertFalse(recovery.ready("old", ready = false, running = false, activeRequests = 0))
        assertTrue(recovery.shouldAttemptSplit("old"))
        recovery.splitFailed("old", attempted = false)
        assertFalse(recovery.attempted("old"))
        recovery.select("new")
        time = 1
        assertTrue(recovery.shouldAttemptSplit("new"))
    }
}
