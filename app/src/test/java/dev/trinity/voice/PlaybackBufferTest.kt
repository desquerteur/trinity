package dev.trinity.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackBufferTest {
    @Test fun roundsMediumVoiceUpToAWholeFloatFrame() {
        assertEquals(22_052, monoFloatBufferBytes(22_050, 4096))
    }

    @Test fun respectsThePlatformMinimumAndKeepsAlignedSizes() {
        assertEquals(24_004, monoFloatBufferBytes(22_050, 24_001))
        assertEquals(32_768, monoFloatBufferBytes(22_050, 32_768))
        assertEquals(16_000, monoFloatBufferBytes(16_000, 4096))
        assertEquals(48_000, monoFloatBufferBytes(48_000, 4096))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAnUnsupportedOutputFormat() {
        monoFloatBufferBytes(22_050, -2)
    }
}
