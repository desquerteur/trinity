package dev.trinity.timers

/**
 * The rings that are sounding right now, newest last. Overlapping rings end in any order;
 * the one shown (board, Stop button, notification) is always the newest still sounding,
 * so an older ring ending never hides a newer one that is still going.
 * Not thread-safe on its own: callers hold their lock.
 */
class RingQueue<T>(private val idOf: (T) -> String) {
    private val active = ArrayList<T>()

    /** Starts [item] and returns it as the one to show. */
    fun start(item: T): T {
        active.removeAll { idOf(it) == idOf(item) }
        active += item
        return item
    }

    /** Ends the ring with [id] and returns the one to show now, or null when nothing rings. */
    fun end(id: String): T? {
        active.removeAll { idOf(it) == id }
        return active.lastOrNull()
    }

    val current: T? get() = active.lastOrNull()
    val size: Int get() = active.size
}
