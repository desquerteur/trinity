package dev.trinity.intelligence

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One server slot. A new plan cancels the startup, not the handoff that waits for its cleanup.
 * In A -> B -> C, cancelling B must not let C overtake A's cleanup. Callers await a receipt,
 * not the job itself: abandoning one voice request must not cancel a shared startup.
 */
internal class ModelStartup<K : Any>(
    private val scope: CoroutineScope,
    private val invalidate: () -> Unit,
    private val stop: suspend () -> Unit,
    private val ready: (K) -> Boolean,
    private val valid: (K) -> Boolean,
    private val onError: (Exception) -> Unit,
    private val start: suspend (K, publish: (() -> Unit) -> Boolean) -> Boolean,
) {
    private class Attempt<K>(val key: K?, val result: CompletableDeferred<Boolean>, val work: Job) {
        var succeeded = false
    }
    private var current: Attempt<K>? = null
    private var handoff: Job? = null

    @Synchronized
    fun pending(key: K): Boolean = current?.let { it.key == key && !it.result.isCompleted } == true

    @Synchronized
    fun isCurrent(result: Deferred<Boolean>): Boolean = current?.let { it.result === result && it.succeeded } == true

    /** The receipt is true only for an accepted load, never for a stop or a superseded load. */
    @Synchronized
    fun request(key: K?, beforeStop: suspend () -> Unit = {}): Deferred<Boolean> {
        val existing = current
        if (existing != null && existing.key == key &&
            (!existing.result.isCompleted || (key != null && existing.succeeded && ready(key)) ||
                (key == null && !existing.work.isCancelled))) return existing.result

        existing?.result?.complete(false)
        existing?.work?.cancel()
        invalidate()

        val result = CompletableDeferred<Boolean>()
        val work = scope.launch(start = CoroutineStart.LAZY) {
            fun publish(update: () -> Unit): Boolean = synchronized(this@ModelStartup) {
                if (current?.result !== result || key == null || !valid(key)) false
                else { update(); true }
            }
            try {
                beforeStop()
                stop()
                if (key != null && publish {} && start(key, ::publish)) {
                    val accepted = publish {
                        current?.succeeded = true
                        result.complete(true)
                    }
                    if (!accepted) {
                        invalidate()
                        stop()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                if (key == null) throw CancellationException("Could not stop the model").apply { initCause(e) }
            }
        }
        work.invokeOnCompletion { result.complete(false) }
        val previous = handoff
        val next = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            work.join() // Only this handoff may start the lazy job.
        }
        current = Attempt(key, result, work)
        handoff = next
        next.start()
        return result
    }
}
