package dev.trinity.voice

/** At least 250 ms of mono float PCM, rounded up to a whole frame and never below Android's minimum. */
internal fun monoFloatBufferBytes(sampleRate: Int, minimumBytes: Int): Int {
    require(sampleRate > 0 && minimumBytes > 0) { "Unsupported mono float audio output at $sampleRate Hz" }
    // One second is sampleRate * 4 bytes, so a quarter second is sampleRate bytes.
    val bytes = maxOf(sampleRate, minimumBytes)
    val frameBytes = Float.SIZE_BYTES
    return Math.addExact(bytes, (frameBytes - bytes % frameBytes) % frameBytes)
}
