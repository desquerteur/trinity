package dev.trinity.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import dev.trinity.core.TLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

const val SAMPLE_RATE = 16000
const val FRAME_SAMPLES = 320 // 20 ms

/**
 * 16 kHz mono PCM microphone (structure follows Ava's AudioRecordMicrophone, Apache-2.0).
 * Uses VOICE_COMMUNICATION when echo cancellation is wanted so barge-in works while Trinity
 * speaks, and enables the platform AEC / noise suppressor where the device provides them.
 */
class AudioInput(private val echoCancel: Boolean = true) : AutoCloseable {
    private var record: AudioRecord? = null
    private val effects = mutableListOf<android.media.audiofx.AudioEffect>()
    val frame: ByteBuffer = ByteBuffer.allocateDirect(FRAME_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)

    @SuppressLint("MissingPermission")
    fun start() {
        if (record != null) return
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = if (echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val r = AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_SAMPLES * 2 * 8))
        check(r.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord init failed" }
        val sid = r.audioSessionId
        if (echoCancel && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sid)?.let { it.enabled = true; effects += it }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sid)?.let { it.enabled = true; effects += it }
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sid)?.let { it.enabled = false; effects += it }
        r.startRecording()
        record = r
        TLog.i("Audio", "microphone on (aec=${effects.any { it is AcousticEchoCanceler }}, ns=${effects.any { it is NoiseSuppressor }})")
    }

    /** Blocks until one 20 ms frame is read; returns the frame buffer (position 0, limit = bytes). */
    fun read(): ByteBuffer {
        val r = record ?: error("microphone not started")
        frame.clear()
        var got = 0
        while (got < FRAME_SAMPLES * 2) {
            val n = r.read(frame, FRAME_SAMPLES * 2 - got)
            check(n >= 0) { "AudioRecord.read error $n" }
            got += n
            frame.position(got)
        }
        frame.position(0); frame.limit(got)
        return frame
    }

    fun stop() {
        effects.forEach { runCatching { it.release() } }
        effects.clear()
        val wasOn = record != null
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
        if (wasOn) TLog.i("Audio", "microphone off")
    }

    override fun close() = stop()

    companion object {
        /** RMS level of a 16-bit PCM frame in dBFS (-96..0). */
        fun levelDb(buf: ByteBuffer): Float {
            val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            var sum = 0.0
            var n = 0
            while (b.remaining() >= 2) { val s = b.short.toDouble(); sum += s * s; n++ }
            if (n == 0) return -96f
            val rms = sqrt(sum / n) / 32768.0
            return if (rms <= 1e-5) -96f else (20 * log10(rms)).toFloat()
        }
    }
}

/**
 * Energy-based end-of-utterance detection with an adaptive noise floor. Simple, needs no model,
 * and also yields the SNR used for device arbitration.
 */
class Endpointer(
    private val startMarginDb: Float = 9f,
    private val endSilenceMs: Int = 900,
    private val maxUtteranceMs: Int = 15000,
) {
    var noiseFloorDb = -60f; private set
    private var speechMs = 0
    private var silenceMs = 0
    private var totalMs = 0
    var started = false; private set

    fun trackNoise(levelDb: Float) {
        // slow EMA while idle, clamped so loud events do not raise the floor too much
        val l = levelDb.coerceAtMost(noiseFloorDb + 6f)
        noiseFloorDb = noiseFloorDb * 0.98f + l * 0.02f
    }

    fun reset() { speechMs = 0; silenceMs = 0; totalMs = 0; started = false }

    enum class Result { WAITING, SPEECH, END, TIMEOUT_NO_SPEECH, MAX_LENGTH }

    fun push(levelDb: Float, frameMs: Int, noSpeechTimeoutMs: Int): Result {
        totalMs += frameMs
        val voiced = levelDb > noiseFloorDb + startMarginDb
        if (voiced) { speechMs += frameMs; silenceMs = 0 } else silenceMs += frameMs
        if (!started && speechMs >= 120) started = true
        if (!started) {
            if (!voiced) trackNoise(levelDb)
            return if (totalMs >= noSpeechTimeoutMs) Result.TIMEOUT_NO_SPEECH else Result.WAITING
        }
        if (totalMs >= maxUtteranceMs) return Result.MAX_LENGTH
        return if (silenceMs >= endSilenceMs) Result.END else Result.SPEECH
    }

    fun snrDb(levelDb: Float) = levelDb - noiseFloorDb
}
