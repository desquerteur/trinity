/*
 * Adapted from Ava (https://github.com/brownard/Ava, commit 2c76f51), files
 * wakewords/microwakeword/{MicroWakeWordDetector,MicroWakeWordModel,TensorBuffer}.kt and
 * wakewords/models/WakeWord.kt. Copyright the Ava authors, licensed under the Apache License 2.0.
 * Changes for Trinity: merged into one file, exposes the detection probability (used for device
 * arbitration), adjustable sensitivity, no Timber dependency.
 */
package dev.trinity.voice.wakeword

import android.content.Context
import com.example.microfeatures.MicroFrontend
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@Serializable
data class WakeWordManifest(
    val type: String,
    val wake_word: String,
    val model: String,
    val micro: Micro,
    val author: String = "",
    val website: String = "",
    val trained_languages: List<String> = listOf(),
    val version: Int = 0,
)

@Serializable
data class Micro(
    val probability_cutoff: Float,
    val sliding_window_size: Int,
    val feature_step_size: Int = 0,
    val tensor_arena_size: Int = 0,
    val minimum_esphome_version: String = "",
)

data class WakeWordInfo(val id: String, val phrase: String, val manifest: WakeWordManifest)

/** Wake-word models bundled in assets/wakewords (microWakeWord, from Ava / esphome). */
object WakeWordCatalog {
    private val json = Json { ignoreUnknownKeys = true }

    fun list(context: Context): List<WakeWordInfo> =
        (context.assets.list("wakewords") ?: emptyArray())
            .filter { it.endsWith(".json") && it != "stop.json" }
            .mapNotNull { name ->
                runCatching {
                    val m = json.decodeFromString(WakeWordManifest.serializer(), context.assets.open("wakewords/$name").bufferedReader().readText())
                    WakeWordInfo(name.removeSuffix(".json"), m.wake_word.replace('_', ' ').split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }, m)
                }.getOrNull()
            }
            .sortedBy { it.phrase }

    fun load(context: Context, id: String, sensitivity: Float): MicroWakeWordModel {
        val info = list(context).firstOrNull { it.id == id } ?: list(context).first()
        val bytes = context.assets.open("wakewords/${info.manifest.model}").readBytes()
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
        // sensitivity in [-0.2, 0.2]: positive = more sensitive (lower cutoff)
        val cutoff = (info.manifest.micro.probability_cutoff - sensitivity).coerceIn(0.3f, 0.99f)
        return MicroWakeWordModel(info.id, buf, cutoff, info.manifest.micro.sliding_window_size)
    }
}

/** The bundled "Stop" model (not offered as a wake word): silences a ringing timer. */
fun WakeWordCatalog.loadStop(context: Context, sensitivity: Float = 0f): MicroWakeWordModel {
    val m = Json { ignoreUnknownKeys = true }.decodeFromString(WakeWordManifest.serializer(), context.assets.open("wakewords/stop.json").bufferedReader().readText())
    val bytes = context.assets.open("wakewords/${m.model}").readBytes()
    val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    return MicroWakeWordModel("stop", buf, (m.micro.probability_cutoff - sensitivity).coerceIn(0.3f, 0.99f), m.micro.sliding_window_size)
}

data class Detection(val id: String, val probability: Float)

private const val SAMPLES_PER_CHUNK = 160 // 10 ms at 16 kHz
private const val BYTES_PER_CHUNK = SAMPLES_PER_CHUNK * 2

/** Streams 16 kHz/16-bit PCM through the micro frontend and the wake-word models. */
class MicroWakeWordDetector(private val models: List<MicroWakeWordModel>) : AutoCloseable {
    private val frontend = MicroFrontend()
    private val buffer = ByteBuffer.allocateDirect(BYTES_PER_CHUNK)

    fun detect(audio: ByteBuffer): Detection? {
        var hit: Detection? = null
        fill(audio)
        while (buffer.flip().remaining() == BYTES_PER_CHUNK) {
            val out = frontend.processSamples(buffer)
            buffer.position(buffer.position() + out.samplesRead * 2)
            buffer.compact()
            fill(audio)
            if (out.features.isEmpty()) continue
            for (m in models) {
                val p = m.process(out.features)
                if (p != null && hit == null) hit = Detection(m.id, p)
            }
        }
        buffer.compact()
        return hit
    }

    fun reset() = models.forEach { it.reset() }

    /** Highest averaged probability since the last call, and the cutoff (for tuning logs). */
    fun takePeak(): Pair<Float, Float> = models.maxByOrNull { it.peak }?.let { m -> (m.peak to m.cutoff).also { models.forEach { it.peak = 0f } } } ?: (0f to 1f)

    private fun fill(src: ByteBuffer) {
        val n = minOf(buffer.remaining(), src.remaining())
        if (n <= 0) return
        val slice = src.duplicate().apply { limit(position() + n) }
        buffer.put(slice)
        src.position(src.position() + n)
    }

    override fun close() {
        frontend.close()
        models.forEach { it.close() }
    }
}

class MicroWakeWordModel(
    val id: String,
    model: ByteBuffer,
    private val probabilityCutoff: Float,
    private val slidingWindowSize: Int,
) : AutoCloseable {
    private val interpreter = Interpreter(model)
    private val input: TensorBuffer
    private val outputScale: Float
    private val outputZeroPoint: Int
    private val probabilities = ArrayDeque<Float>(slidingWindowSize)
    /** Highest window average seen since the detector last read it (near-miss logging). */
    @Volatile var peak = 0f
    val cutoff: Float get() = probabilityCutoff

    init {
        interpreter.allocateTensors()
        val inT = interpreter.getInputTensor(0)
        val q = inT.quantizationParams()
        input = TensorBuffer.create(inT.dataType(), inT.shape(), q.scale, q.zeroPoint)
        val outQ = interpreter.getOutputTensor(0).quantizationParams()
        outputScale = outQ.scale
        outputZeroPoint = outQ.zeroPoint
    }

    /** Returns the averaged probability when the wake word is detected, else null. */
    fun process(features: FloatArray): Float? {
        input.put(features)
        if (!input.isComplete) return null
        val output = Array(1) { ByteArray(1) }
        interpreter.run(input.tensor(), output)
        input.clear()
        val p = (output[0][0].toUByte().toFloat() - outputZeroPoint) * outputScale
        if (probabilities.size == slidingWindowSize) probabilities.removeFirst()
        probabilities.add(p)
        val avg = probabilities.average().toFloat()
        if (probabilities.size == slidingWindowSize && avg > peak) peak = avg
        return if (probabilities.size == slidingWindowSize && avg > probabilityCutoff) {
            probabilities.clear(); avg
        } else null
    }

    fun reset() { probabilities.clear(); input.clear() }

    override fun close() = interpreter.close()
}

abstract class TensorBuffer(dataType: DataType, shape: IntArray, val scale: Float, val zeroPoint: Int) {
    private val flatSize = shape.reduce { a, b -> a * b }
    protected val buffer: ByteBuffer = ByteBuffer.allocateDirect(flatSize * dataType.byteSize()).order(ByteOrder.nativeOrder())
    val isComplete get() = !buffer.hasRemaining()
    abstract fun put(src: FloatArray)
    fun tensor(): ByteBuffer = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { flip() }
    fun clear() { buffer.clear() }
    fun quantize(v: Float) = v / scale + zeroPoint

    companion object {
        fun create(t: DataType, shape: IntArray, scale: Float, zp: Int): TensorBuffer = when (t) {
            DataType.FLOAT32 -> object : TensorBuffer(t, shape, scale, zp) {
                override fun put(src: FloatArray) { for (v in src) if (buffer.hasRemaining()) buffer.putFloat(quantize(v)) }
            }
            DataType.UINT8, DataType.INT8 -> object : TensorBuffer(t, shape, scale, zp) {
                override fun put(src: FloatArray) { for (v in src) if (buffer.hasRemaining()) buffer.put(quantize(v).roundToInt().toByte()) }
            }
            else -> throw IllegalArgumentException("Unsupported data type: $t")
        }
    }
}
