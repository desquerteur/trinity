package dev.trinity.cluster

import dev.trinity.core.Role

/**
 * Device arbitration (spec §10): when several devices hear the wake word within the coordination
 * window, exactly one answers. The score combines wake-word confidence, signal-to-noise ratio,
 * calibrated level, an open conversation session, user priority and detection time. Loudness is
 * only one weak term because it is not a reliable distance measure.
 */
object Arbitration {
    /** Predictable fallback for disconnected docked peers with the same remembered membership. */
    fun allowIsolated(me: String, known: List<String>, portable: Boolean): Boolean =
        portable || (known + me).minOrNull() == me


    fun score(e: Msg.WakeEvent, firstDetectedAt: Long): Double {
        val conf = e.confidence.coerceIn(0f, 1f) * 4.0 // 0..4
        val snr = (e.snrDb.coerceIn(0f, 40f) / 40f) * 3.0 // 0..3
        val level = ((e.levelDb + 60f).coerceIn(0f, 60f) / 60f) * 0.5 // 0..0.5 (weak)
        val session = if (e.inSession) 2.0 else 0.0
        val prio = e.priority.coerceIn(-5, 5) * 0.5
        val late = ((e.detectedAt - firstDetectedAt).coerceAtLeast(0) / 1000.0) * 1.5 // later = worse
        return conf + snr + level + session + prio - late
    }

    /** Picks the winner; ties go to the earlier detection, then the lower device id (deterministic). */
    fun pick(events: List<Msg.WakeEvent>): Msg.WakeEvent? {
        if (events.isEmpty()) return null
        val first = events.minOf { it.detectedAt }
        return events.sortedWith(
            compareByDescending<Msg.WakeEvent> { score(it, first) }.thenBy { it.detectedAt }.thenBy { it.deviceId }
        ).first()
    }
}

/**
 * Coordinator election (spec §4 "Koordinatorwechsel bei Ausfällen", "Schutz vor mehreren
 * gleichzeitig aktiven Koordinatoren"). Every node ranks the online members the same way; the
 * best eligible one becomes coordinator with a higher term. When two coordinators meet, the one
 * with the lower (term, rank) steps down.
 */
object Election {
    data class Candidate(
        val deviceId: String,
        val roles: Set<Role>,
        val charging: Boolean,
        val ramTotalMb: Long,
        val priority: Int,
    )

    /** Higher is better. Only eligible candidates (COORDINATOR role effective) should be ranked. */
    val rankOrder: Comparator<Candidate> = compareBy<Candidate>(
        { if (Role.COORDINATOR in it.roles) 1 else 0 },
        { if (it.charging) 1 else 0 },
        { it.priority },
        { it.ramTotalMb / 512 },
    ).thenByDescending { it.deviceId } // lower id wins ties (descending compare => lower id ranks higher)

    fun best(candidates: List<Candidate>): Candidate? =
        candidates.filter { Role.COORDINATOR in it.roles }.maxWithOrNull(rankOrder)

    /** True if coordinator A (termA, candA) must step down in favour of B. */
    fun shouldYield(termA: Long, a: Candidate, termB: Long, b: Candidate): Boolean = when {
        termA != termB -> termA < termB
        else -> rankOrder.compare(a, b) < 0
    }
}

/**
 * Picks the node that serves an inference request: an online member with the inference role and
 * a loaded model, preferring idle, charging, cool and fast nodes (load balancing, mode B).
 */
object InferenceRouter {
    data class Node(
        val deviceId: String, val ready: Boolean, val draining: Boolean, val active: Int,
        val tokensPerSecond: Float, val charging: Boolean, val temperatureC: Float, val isRequester: Boolean,
    )

    fun pick(nodes: List<Node>, exclude: Set<String> = emptySet()): Node? =
        nodes.filter { it.ready && !it.draining && it.deviceId !in exclude }
            .maxByOrNull { n ->
                val speed = if (n.tokensPerSecond > 0) n.tokensPerSecond.toDouble() else 5.0
                speed / (1 + n.active * 2) +
                    (if (n.charging) 3.0 else 0.0) -
                    (if (n.temperatureC > 40f) (n.temperatureC - 40f) * 0.5 else 0.0) +
                    (if (n.isRequester) 1.0 else 0.0)
            }
}
