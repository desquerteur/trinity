package dev.trinity.models

/** Pure RAM heuristics for admission checks, not a guarantee of inference memory usage. */
internal object ModelMemory {
    private const val MIB = 1024L * 1024L

    fun estimatedRamMb(
        custom: Boolean,
        llm: Boolean,
        ramMb: Int,
        declaredSizeBytes: Long,
        installedSizeBytes: Long,
    ): Long? {
        if (!custom || !llm) return ramMb.toLong().takeIf { it > 0 }
        val bytes = maxOf(declaredSizeBytes, installedSizeBytes)
        if (bytes <= 0) return null

        // ceil(bytes * 13 / (10 * MiB)) + 300 MiB. Divide first so even
        // Long.MAX_VALUE bytes cannot overflow; keep fractional MiB until rounding up.
        val denominator = 10 * MIB
        val whole = (bytes / denominator) * 13
        val remainder = (bytes % denominator) * 13
        val estimate = whole + (remainder + denominator - 1) / denominator + 300
        return maxOf(estimate, ramMb.toLong())
    }

    /** Legacy catalog/UI field: saturate instead of wrapping a large estimate negative. */
    fun catalogRamMb(estimate: Long?): Int =
        estimate?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0
}
