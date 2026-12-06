package dev.trinity.intelligence

import org.junit.Assert.*
import org.junit.Test

class KvCacheProfileTest {
    @Test fun comparisonKeepsFlashAttentionAndOnlyChangesCacheTypes() {
        val f16 = KvCacheProfile.effective("f16-flash", "single").args("v8", split = false)
        val q8 = KvCacheProfile.effective("q8-flash", "single").args("v8", split = false)
        assertEquals(listOf("-fa", "on", "-ctk", "f16", "-ctv", "f16"), f16)
        assertEquals(f16.map { if (it == "f16") "q8_0" else it }, q8)
    }

    @Test fun autoCombinedAndInvalidValuesKeepPreviousDefaults() {
        assertEquals(KvCacheProfile.DEFAULT, KvCacheProfile.effective("q8-flash", "auto"))
        assertEquals(KvCacheProfile.DEFAULT, KvCacheProfile.effective("q8-flash", "combined"))
        assertEquals(KvCacheProfile.DEFAULT, KvCacheProfile.effective("Q8", "single"))
        assertFalse(KvCacheProfile.valid("Q8"))
        assertTrue(KvCacheProfile.valid("q8-flash"))
        assertEquals(emptyList<String>(), KvCacheProfile.DEFAULT.args("v8", split = false))
        assertEquals(listOf("-fa", "on"), KvCacheProfile.DEFAULT.args("v82", split = false))
    }

    @Test fun rpcDoesNotUseLocalOverrides() {
        KvCacheProfile.entries.forEach { assertTrue(it.args("v82", split = true).isEmpty()) }
    }
}
