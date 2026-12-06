package dev.trinity.intelligence

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufInfoTest {
    private class W {
        val out = ByteArrayOutputStream()
        private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        fun u32(v: Long) = apply { out.write(le(4).putInt(v.toInt()).array()) }
        fun u64(v: Long) = apply { out.write(le(8).putLong(v).array()) }
        fun str(s: String) = apply { val b = s.toByteArray(); u64(b.size.toLong()); out.write(b) }
    }

    @Test fun readsBlockCountAfterOtherKeys() {
        val w = W().u32(0x46554747).u32(3).u64(0).u64(4)
        w.str("general.architecture").u32(8).str("qwen2")
        w.str("tokenizer.ggml.tokens").u32(9).u32(8).u64(3).str("a").str("bb").str("ccc")
        w.str("qwen2.context_length").u32(4).u32(32768)
        w.str("qwen2.block_count").u32(4).u32(36)
        assertEquals(36, GgufInfo.read(ByteArrayInputStream(w.out.toByteArray())))
    }

    @Test fun notGgufIsZero() {
        assertEquals(0, GgufInfo.read(ByteArrayInputStream(ByteArray(32))))
    }
}
