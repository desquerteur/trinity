package dev.trinity.intelligence

/**
 * Same-plan recovery for a previously accepted RPC process. Call only under the ModelStartup lock
 * (or its publish gate). Identity includes launch policy, not peer heartbeats or free RAM.
 * Never interprets a failed request or a live process as proof of RPC process death.
 */
internal class SplitRecovery<K : Any>(
    private val now: () -> Long,
    private val backoffMs: Long = 30_000L,
) {
    private data class Failure<K>(val key: K, val retryAt: Long, val attempted: Boolean)
    private var failure: Failure<K>? = null
    private var serving: K? = null

    fun select(key: K) {
        if (failure?.key != key) failure = null
        if (serving != key) serving = null
    }

    /** Called before ModelStartup invalidates metadata for the replacement. */
    fun ready(key: K, ready: Boolean, running: Boolean, activeRequests: Int): Boolean {
        select(key)
        if (serving == key && !running) {
            serving = null
            splitFailed(key, attempted = true)
        }
        val retryDue = failure?.let { it.key == key && now() >= it.retryAt } == true
        return ready && running && (!retryDue || activeRequests > 0)
    }

    fun invalidateServing() { serving = null }

    fun servingSplit(key: K) {
        select(key)
        failure = null
        serving = key
    }

    fun splitFailed(key: K, attempted: Boolean) {
        select(key)
        serving = null
        failure = Failure(key, now() + backoffMs, attempted)
    }

    fun attempted(key: K): Boolean = failure?.let { it.key == key && it.attempted } == true

    fun shouldAttemptSplit(key: K): Boolean =
        failure?.let { it.key != key || now() >= it.retryAt } ?: true

    /** Give a newly loaded local fallback a full grace period, including its load time. */
    fun localReady(key: K) {
        if (failure?.key == key) failure = failure?.copy(retryAt = now() + backoffMs)
    }
}
