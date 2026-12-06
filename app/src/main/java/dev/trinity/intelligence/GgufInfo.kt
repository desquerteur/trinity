package dev.trinity.intelligence

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

/**
 * Reads the few GGUF header values Trinity needs without loading the model: the number of
 * transformer blocks ("<arch>.block_count"), used to split a model's layers between the
 * coordinator's own CPU and the other phones' RPC workers.
 */
object GgufInfo {
    private val cache = HashMap<String, Int>()

    /** Number of transformer layers, or 0 when the file is not a readable GGUF. */
    @Synchronized
    fun blockCount(file: File): Int {
        val key = "${file.path}|${file.length()}"
        cache[key]?.let { return it }
        val n = runCatching { file.inputStream().use { read(it) } }.getOrDefault(0)
        if (n > 0) cache[key] = n
        return n
    }

    internal fun read(stream: InputStream): Int {
        val r = LeReader(DataInputStream(BufferedInputStream(stream, 1 shl 16)))
        if (r.u32() != 0x46554747L) return 0 // "GGUF" little-endian
        val version = r.u32()
        if (version < 2) return 0
        r.u64() // tensor count
        val kvCount = r.u64()
        for (i in 0 until kvCount) {
            val key = r.string()
            val type = r.u32().toInt()
            if (key.endsWith(".block_count") && type in INT_TYPES) return r.intValue(type).toInt()
            r.skip(type)
        }
        return 0
    }

    private val INT_TYPES = setOf(0, 1, 2, 3, 4, 5, 10, 11)

    private class LeReader(private val d: DataInputStream) {
        private fun byte() = d.read().also { if (it < 0) throw EOFException() }
        fun u32(): Long { var v = 0L; for (i in 0 until 4) v = v or (byte().toLong() shl (8 * i)); return v }
        fun u64(): Long { var v = 0L; for (i in 0 until 8) v = v or (byte().toLong() shl (8 * i)); return v }
        fun skipBytes(n: Long) { var left = n; while (left > 0) { val s = d.skip(left); if (s <= 0) { byte(); left-- } else left -= s } }
        fun string(): String { val n = u64(); require(n in 0..1_000_000); val b = ByteArray(n.toInt()); d.readFully(b); return String(b) }
        fun intValue(type: Int): Long = when (type) {
            0, 1 -> byte().toLong()
            2, 3 -> { val a = byte().toLong(); a or (byte().toLong() shl 8) }
            4, 5 -> u32()
            else -> u64()
        }
        fun skip(type: Int) {
            when (type) {
                0, 1, 7 -> skipBytes(1)
                2, 3 -> skipBytes(2)
                4, 5, 6 -> skipBytes(4)
                10, 11, 12 -> skipBytes(8)
                8 -> skipBytes(u64())
                9 -> { val t = u32().toInt(); val n = u64(); for (i in 0 until n) skip(t) }
                else -> throw IllegalStateException("unknown GGUF type $type")
            }
        }
    }
}
