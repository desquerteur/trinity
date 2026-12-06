package dev.trinity.voice.name

import android.content.Context
import android.util.Base64
import dev.trinity.core.TLog
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/*
 * Name training (Noriel 5 Dec 2026): the assistant reacts to its own name, trained with the user's voice.
 *
 * Features: openWakeWord's melspectrogram model + Google's speech_embedding model (TF Hub, Apache-2.0),
 * both as TFLite from openWakeWord v0.5.1 (Apache-2.0). Every 80 ms of audio gives one 96-dim embedding
 * of the last 775 ms. A take of the name becomes a template: the unit embedding whose window ends just
 * after the spoken name. Live audio matches when its embedding's cosine similarity to any template is
 * above a threshold calibrated from the takes themselves (leave-one-out) and from room noise.
 * Prototype and measurements: tools/name-bench/proto.py.
 */

private const val CHUNK = 1280 // 80 ms at 16 kHz
private const val MEL_IN = CHUNK + 480
private const val MEL_WIN = 76
private const val MEL_BINS = 32
const val EMB_DIM = 96

/** TFLite feature models; one instance per thread (interpreters are not thread-safe). */
class SpeechEmbedder(context: Context) : AutoCloseable {
    private val mel = Interpreter(asset(context, "name/melspectrogram.tflite"))
    private val emb = Interpreter(asset(context, "name/embedding_model.tflite"))
    private val melIn = ByteBuffer.allocateDirect(MEL_IN * 4).order(ByteOrder.nativeOrder())
    private val melOut: ByteBuffer
    private val melFrames: Int
    private val embIn = ByteBuffer.allocateDirect(MEL_WIN * MEL_BINS * 4).order(ByteOrder.nativeOrder())
    private val embOut = ByteBuffer.allocateDirect(EMB_DIM * 4).order(ByteOrder.nativeOrder())

    init {
        mel.resizeInput(0, intArrayOf(1, MEL_IN))
        mel.allocateTensors()
        val n = mel.getOutputTensor(0).numElements()
        melFrames = n / MEL_BINS
        melOut = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
    }

    /** Streaming state: raw tail and the last 76 mel frames. */
    inner class Stream(private val gated: Boolean = false) {
        private val raw = FloatArray(MEL_IN)
        private var fill = 0 // new samples since the last embedding
        private val melBuf = Array(MEL_WIN) { FloatArray(MEL_BINS) { 1f } }
        var lastRmsDb = -96f; private set
        // gating (live use): the embedding model only runs while something louder than the room was heard
        // in the last 800 ms – in a quiet room the spotter then costs almost nothing
        private var floorDb = -60f
        private var sinceLoud = 99

        /** Feeds 16-bit samples; calls [onEmbedding] (unit vector) for every completed 80 ms chunk (gated: only near sound). */
        fun push(samples: ShortArray, from: Int = 0, to: Int = samples.size, onEmbedding: (FloatArray) -> Unit) {
            var i = from
            while (i < to) {
                val n = minOf(to - i, CHUNK - fill)
                // shift left by n and append
                System.arraycopy(raw, n, raw, 0, MEL_IN - n)
                for (k in 0 until n) raw[MEL_IN - n + k] = samples[i + k].toFloat()
                fill += n; i += n
                if (fill == CHUNK) { fill = 0; step()?.let(onEmbedding) }
            }
        }

        private fun step(): FloatArray? {
            var sum = 0.0
            for (k in MEL_IN - CHUNK until MEL_IN) sum += raw[k] * raw[k]
            val rms = sqrt(sum / CHUNK) / 32768.0
            lastRmsDb = if (rms <= 1e-5) -96f else (20 * log10(rms)).toFloat()
            if (lastRmsDb > floorDb + 8f) sinceLoud = 0 else sinceLoud++
            floorDb = floorDb * 0.97f + lastRmsDb.coerceAtMost(floorDb + 4f) * 0.03f
            // quiet for > 800 ms: skip both models (the mel frames kept from before are room noise too)
            if (gated && sinceLoud > 10) return null
            melIn.clear(); raw.forEach { melIn.putFloat(it) }; melIn.rewind()
            melOut.clear(); mel.run(melIn, melOut); melOut.rewind()
            // append melFrames new frames (x/10 + 2 like openWakeWord), keep the last 76
            val shift = minOf(melFrames, MEL_WIN)
            for (r in 0 until MEL_WIN - shift) melBuf[r] = melBuf[r + shift]
            for (f in 0 until melFrames) {
                val row = FloatArray(MEL_BINS) { melOut.float / 10f + 2f }
                val target = MEL_WIN - melFrames + f
                if (target >= 0) melBuf[target] = row
            }
            embIn.clear(); for (r in 0 until MEL_WIN) for (b in 0 until MEL_BINS) embIn.putFloat(melBuf[r][b]); embIn.rewind()
            embOut.clear(); emb.run(embIn, embOut); embOut.rewind()
            return unit(FloatArray(EMB_DIM) { embOut.float })
        }
    }

    /** All embeddings of a clip with the level of each 80 ms chunk. */
    fun embedClip(pcm: ShortArray): Pair<List<FloatArray>, FloatArray> {
        val s = Stream()
        val out = ArrayList<FloatArray>()
        val lv = ArrayList<Float>()
        s.push(pcm) { out += it; lv += s.lastRmsDb }
        return out to lv.toFloatArray()
    }

    override fun close() { mel.close(); emb.close() }

    companion object {
        fun unit(v: FloatArray): FloatArray { var n = 0.0; v.forEach { n += it * it }; val d = (sqrt(n) + 1e-9).toFloat(); return FloatArray(v.size) { v[it] / d } }
        fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }
        private fun asset(ctx: Context, path: String): ByteBuffer {
            val bytes = ctx.assets.open(path).use { it.readBytes() }
            return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
        }

        fun encode(t: FloatArray): String {
            val b = ByteBuffer.allocate(t.size * 4).order(ByteOrder.LITTLE_ENDIAN); t.forEach { b.putFloat(it) }
            return Base64.encodeToString(b.array(), Base64.NO_WRAP)
        }
        fun decode(s: String): FloatArray? = runCatching {
            val b = ByteBuffer.wrap(Base64.decode(s, Base64.NO_WRAP)).order(ByteOrder.LITTLE_ENDIAN)
            FloatArray(b.remaining() / 4) { b.float }.takeIf { it.size == EMB_DIM }
        }.getOrNull()
    }
}

/** Live matcher for the voice loop: 20 ms frames in, a detection out. */
class NameSpotter(context: Context, private val templates: List<FloatArray>, private val threshold: Float) : AutoCloseable {
    private val embedder = SpeechEmbedder(context)
    private val stream = embedder.Stream(gated = true)
    private var lastHit = 0L
    @Volatile var peak = 0f; private set
    private val buf = ShortArray(320)

    /** Returns the score when the name was heard in this frame, else null. */
    fun process(frame: ByteBuffer): Float? {
        val b = frame.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val n = minOf(buf.size, b.remaining() / 2)
        for (i in 0 until n) buf[i] = b.short
        var hit: Float? = null
        stream.push(buf, 0, n) { e ->
            val s = score(e)
            if (s > peak) peak = s
            val now = System.currentTimeMillis()
            // the gated stream only yields embeddings within 800 ms of sound; the best match comes ~160 ms
            // after the name, when the audio is already quiet again – so no level check here. One detection per 2 s.
            if (s >= threshold && now - lastHit > 2000) { lastHit = now; hit = s }
        }
        return hit
    }

    fun score(e: FloatArray): Float = templates.maxOfOrNull { SpeechEmbedder.dot(e, it) } ?: 0f
    fun takePeak(): Float = peak.also { peak = 0f }
    override fun close() = embedder.close()
}

/**
 * Builds the name model from the user's takes (guided enrollment) and a few seconds of room noise.
 * Augmentation: every take is also put behind short filler words ("Hey", "Sag mal", ...) synthesized by
 * the assistant's own voice, so the name is recognized inside sentences too.
 */
object NameTrainer {
    data class Result(
        val templates: List<FloatArray>,
        val threshold: Float,
        val looMin: Float,
        val looMean: Float,
        val room: Float,
        val takes: Int,
        val rejected: Int,
    )

    /** Embedding of a take whose 775 ms window ends just after the spoken name (null: nothing audible). */
    fun templateOf(embedder: SpeechEmbedder, pcm: ShortArray): FloatArray? {
        val (e, lv) = embedder.embedClip(pcm)
        if (e.isEmpty()) return null
        val peak = lv.maxOrNull() ?: return null
        if (peak < -60f) return null
        val cut = peak - 12f // 25 % of the peak amplitude
        val lastLoud = lv.indices.last { lv[it] >= cut }
        return e[minOf(e.size - 1, lastLoud + 2)]
    }

    fun bestScore(embedder: SpeechEmbedder, pcm: ShortArray, templates: List<FloatArray>): Float {
        if (templates.isEmpty()) return 0f
        val (e, _) = embedder.embedClip(pcm)
        return e.maxOfOrNull { x -> templates.maxOf { SpeechEmbedder.dot(x, it) } } ?: 0f
    }

    /**
     * Best room-noise score, counted only where the room was audible: the live spotter is gated on
     * sound, so near-silent stretches (which look like the quiet ends of the templates) never reach it.
     */
    fun roomScore(embedder: SpeechEmbedder, pcm: ShortArray, templates: List<FloatArray>): Float {
        if (templates.isEmpty()) return 0f
        val (e, lv) = embedder.embedClip(pcm)
        if (e.isEmpty()) return 0f
        val sorted = lv.sorted()
        val floor = if (sorted.isEmpty()) -90f else sorted[sorted.size / 2]
        val idx = e.indices.filter { it < lv.size && lv[it] > floor + 8f }
        if (idx.isEmpty()) return 0.75f
        return idx.maxOf { i -> templates.maxOf { SpeechEmbedder.dot(e[i], it) } }
    }

    fun train(context: Context, takes: List<ShortArray>, room: ShortArray?, fillers: List<ShortArray>): Result {
        SpeechEmbedder(context).use { emb ->
            // per take: its own template plus one per filler; grouped so leave-one-out drops all of a take
            val groups = takes.mapNotNull { take ->
                val own = templateOf(emb, pad(take)) ?: return@mapNotNull null
                val withFiller = fillers.mapNotNull { f -> templateOf(emb, concat(trimTail(f), take.copyOfRange(minOf(take.size, 4000), take.size))) }
                take to (listOf(own) + withFiller)
            }
            require(groups.size >= 3) { "Need at least 3 clear takes of the name (got ${groups.size})" }
            val all = groups.flatMap { it.second }
            val loo = groups.indices.map { i -> bestScore(emb, pad(groups[i].first), groups.filterIndexed { j, _ -> j != i }.flatMap { it.second }) }
            val roomScore = room?.let { roomScore(emb, it, all) } ?: 0.75f
            val looMin = loo.min()
            val looMean = loo.average().toFloat()
            // 0.3.27: the threshold must stay below what the user's own takes reach (looMean). Before, a
            // room score of 0.93 pushed it to 0.99, and Noriel's live "Luna" (0.94) never triggered.
            val cap = minOf(0.97f, looMean - 0.02f).coerceAtLeast(0.80f)
            val thr = maxOf(roomScore + 0.05f, looMin - 0.03f).coerceIn(0.80f, cap)
            TLog.i("Name", "trained: ${groups.size} takes, ${all.size} templates, LOO min ${"%.3f".format(looMin)} mean ${"%.3f".format(loo.average())}, room ${"%.3f".format(roomScore)} -> threshold ${"%.3f".format(thr)}")
            return Result(all, thr, looMin, loo.average().toFloat(), roomScore, groups.size, takes.size - groups.size)
        }
    }

    private fun pad(p: ShortArray) = concat(ShortArray(8000), concat(p, ShortArray(8000)))
    private fun trimTail(p: ShortArray): ShortArray {
        // drop trailing silence of a synthesized filler
        var end = p.size
        while (end > 0 && kotlin.math.abs(p[end - 1].toInt()) < 300) end--
        return p.copyOfRange(0, end)
    }
    fun concat(a: ShortArray, b: ShortArray) = ShortArray(a.size + b.size).also { a.copyInto(it); b.copyInto(it, a.size) }

    fun floatsTo16(f: FloatArray) = ShortArray(f.size) { (f[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }

    /** Filler words spoken before the name in everyday sentences. */
    fun fillerWords(language: String) = if (language == "en") listOf("Hey", "Okay", "So", "Well") else listOf("Hey", "Sag mal", "Okay", "Also")
}
