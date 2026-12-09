package dev.trinity.timers

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes admission, playback and cleanup, not just the audio inside the voice pipeline. */
internal class RingQueue {
    private val mutex = Mutex()

    /**
     * [admit] atomically checks eligibility and publishes the active item plus its cancellation job;
     * it acquires no resources. A Stop before playback starts cancels this job and stays latched.
     * Returning false skips an obsolete queued ring without touching the current ring or resources.
     * [play] may acquire resources; [finish] always cleans them up before the next admission,
     * including when playback throws or is cancelled. Cancellation while waiting does no cleanup.
     */
    suspend fun ring(admit: (Job) -> Boolean, play: suspend () -> Unit, finish: () -> Unit) {
        mutex.withLock {
            if (!admit(currentCoroutineContext().job)) return
            try {
                currentCoroutineContext().ensureActive()
                play()
            } finally {
                finish()
            }
        }
    }
}
