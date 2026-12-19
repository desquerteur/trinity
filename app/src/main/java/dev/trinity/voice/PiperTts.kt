package dev.trinity.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import dev.trinity.core.TLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt

/**
 * Local text-to-speech with Piper voices: text -> phonemes with piper-phonemize (espeak-ng),
 * phonemes -> audio with the Piper VITS model run by sherpa-onnx (onnxruntime). Audio is streamed
 * to an AudioTrack as it is generated; the real output level drives the eye animation.
 */
class PiperTts(private val context: Context) {
    private var tts: OfflineTts? = null
    private var voiceDir: String? = null
    private val mutex = Mutex()
    // Never reset a shared Stop flag: a previous native callback may still be returning.
    private val playbacks = mutableSetOf<Playback>()

    private inner class Playback {
        @Volatile var stopped = false
            private set
        private var track: AudioTrack? = null

        @Synchronized fun start(output: AudioTrack): Boolean {
            if (stopped) return false
            track = output
            output.play()
            return true
        }

        @Synchronized fun stop() {
            if (stopped) return
            stopped = true
            track?.let { runCatching { it.pause(); it.flush() } }
        }

        @Synchronized fun ifPlaying(action: () -> Unit) {
            if (!stopped) action()
        }

        fun finish() {
            val output = synchronized(this) {
                stopped = true
                track.also { track = null }
            }
            synchronized(playbacks) {
                playbacks.remove(this)
                if (playbacks.isEmpty()) _level.value = 0f
            }
            output?.let { runCatching { it.stop() }; runCatching { it.release() } }
        }
    }

    private fun newPlayback() = Playback().also { synchronized(playbacks) { playbacks.add(it) } }
    private val _level = MutableStateFlow(0f)
    /** Current output level 0..1 (RMS of the samples being played). */
    val level: StateFlow<Float> = _level
    @Volatile var ready = false; private set
    private val skippedVoices = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    suspend fun load(dir: File, voiceId: String) = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (voiceDir == dir.path && tts != null) return@withLock
            tts?.release(); tts = null; ready = false
            // sherpa-onnx's Piper frontend needs espeak-ng-data; without it OfflineTts() crashes natively.
            val espeak = File(dir, "espeak-ng-data")
            check(espeak.isDirectory) { "espeak-ng-data missing in ${dir.name} – voice will be downloaded again" }
            // A native crash can't be caught. Remember that a load is running, so the next start
            // doesn't crash-loop on the same voice.
            val marker = File(context.filesDir, "tts-loading-$voiceId")
            // a crash loop happens within seconds; an old marker (e.g. from a half-extracted voice) gets a fresh try
            if (marker.exists() && System.currentTimeMillis() - marker.lastModified() > 10 * 60_000L) marker.delete()
            val crashes = if (marker.exists()) marker.readText().toIntOrNull() ?: 1 else 0
            if (crashes >= 2) {
                // logged once per voice instead of every reconcile round (3 s)
                if (skippedVoices.add(voiceId)) dev.trinity.core.TLog.w("TTS", "voice $voiceId crashed the TTS engine twice – skipped (see Diagnostics)")
                return@withLock
            }
            marker.writeText("${crashes + 1}")
            piperPhonemizeInitialize(context.applicationContext)
            val cfg = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(dir, "$voiceId.onnx").path,
                        tokens = File(dir, "tokens.txt").path,
                        dataDir = espeak.path,
                    ),
                    numThreads = 2,
                ),
            )
            // The marker only counts native crashes; a Java error (e.g. a broken model file) is not one.
            tts = try { OfflineTts(config = cfg) } catch (t: Throwable) { marker.delete(); throw t }
            marker.delete()
            voiceDir = dir.path
            ready = true
            TLog.i("TTS", "voice $voiceId loaded (lang=${tts?.lang()}, rate=${tts?.sampleRate()})")
        }
    }

    fun stop() {
        synchronized(playbacks) { playbacks.toList() }.forEach { it.stop() }
    }

    /**
     * Speaks [text] and returns when playback finished or [stop] was called.
     * The native generation runs on its own plain thread, never inside a cancellable coroutine:
     * a Java exception pending when the JNI callback returns aborts the whole process (sherpa-onnx
     * calls FindClass with the exception still set). Cancelling the caller stops only its own playback.
     */
    suspend fun speak(text: String, speed: Float = 1f) {
        if (text.isBlank()) return
        val done = kotlinx.coroutines.CompletableDeferred<Throwable?>()
        val playback = newPlayback()
        val th = Thread({
            val err = runCatching {
                try {
                    synchronized(speakLock) {
                        if (!playback.stopped) speakBlocking(text, speed, playback)
                    }
                } finally { playback.finish() }
            }.exceptionOrNull()
            done.complete(err)
        }, "trinity-tts")
        th.start()
        try {
            done.await()?.let { throw it }
        } catch (c: kotlinx.coroutines.CancellationException) {
            playback.stop()
            throw c
        }
    }

    private val speakLock = Any()

    private fun outputTrack(rate: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(monoFloatBufferBytes(
            rate, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT),
        ))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

    private fun speakBlocking(text: String, speed: Float, playback: Playback) {
        val engine = tts ?: error("voice not loaded")
        val rate = engine.sampleRate()
        val t = outputTrack(rate)
        if (!playback.start(t)) { t.release(); return }
        val lang = engine.lang().ifEmpty { "en-us" }
        val ph = piperPhonemizeText(text, lang) ?: error("phonemizer failed")
        val codepoints = try { Array(ph.numSentences) { i -> ph.getPhonemes(i) } } finally { ph.close() }
        val gen = GenerationConfig(sid = 0, speed = speed, phonemeCodepoints = codepoints)
        val cb = AudioSink(t, rate, playback)
        engine.generateWithConfigAndCallback("", gen, cb)
        // Wait only for frames actually accepted by AudioTrack.
        while (!playback.stopped && t.playbackHeadPosition < cb.written) Thread.sleep(20)
    }

    /**
     * Speaks the pieces of [texts] as they arrive, on one AudioTrack for the whole answer (0.3.29):
     * a generator thread synthesizes the next piece while a writer thread plays the current one, so
     * there is no pause between sentences. [onPiece] is called when a piece starts to queue.
     * [onFirstPcm] runs after the first successful PCM write to AudioTrack (not a hardware
     * playback timestamp). Native calls stay on plain threads (see [speak]).
     */
    suspend fun speakStream(
        texts: kotlinx.coroutines.channels.ReceiveChannel<String>,
        speed: Float,
        onPiece: (String) -> Unit = {},
        onFirstPcm: () -> Unit = {},
    ) {
        val engine = tts ?: error("voice not loaded")
        val rate = engine.sampleRate()
        val inbox = java.util.concurrent.LinkedBlockingQueue<String>()
        val audio = java.util.concurrent.LinkedBlockingQueue<Pair<String, FloatArray>>()
        val eos = "\u0000"
        val done = kotlinx.coroutines.CompletableDeferred<Throwable?>()
        // Reject unsupported output before starting either worker.
        val playback = newPlayback()
        val t = try { outputTrack(rate) } catch (e: Throwable) { playback.finish(); throw e }
        val gen = Thread({
            try {
                while (!playback.stopped) {
                    val s = inbox.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    if (s == eos || playback.stopped) break
                    val samples = runCatching {
                        synchronized(speakLock) {
                            if (playback.stopped) return@synchronized null
                            val lang = engine.lang().ifEmpty { "en-us" }
                            val ph = piperPhonemizeText(s, lang) ?: error("phonemizer failed")
                            val cps = try { Array(ph.numSentences) { i -> ph.getPhonemes(i) } } finally { ph.close() }
                            val c = Collector()
                            engine.generateWithConfigAndCallback("", GenerationConfig(sid = 0, speed = speed, phonemeCodepoints = cps), c)
                            c.samples()
                        }
                    }.onFailure { TLog.w("TTS", "generate: ${it.message}") }.getOrNull()
                    if (samples != null && samples.isNotEmpty()) audio.put(s to samples)
                }
            } finally { audio.put(eos to FloatArray(0)) }
        }, "trinity-tts-gen")
        val out = Thread({
            var err: Throwable? = null
            var written = 0L
            try {
                if (!playback.start(t)) { t.release(); return@Thread }
                val chunk = rate / 25 // 40 ms, so the level follows the audio actually played
                while (!playback.stopped) {
                    val (s, samples) = audio.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    if (s == eos) break
                    playback.ifPlaying { onPiece(s) }
                    var i = 0
                    while (i < samples.size && !playback.stopped) {
                        val n = minOf(chunk, samples.size - i)
                        var sum = 0.0
                        for (k in i until i + n) sum += samples[k] * samples[k]
                        _level.value = (sqrt(sum / n) * 4).toFloat().coerceIn(0f, 1f)
                        val count = t.write(samples, i, n, AudioTrack.WRITE_BLOCKING)
                        if (count <= 0) { playback.stop(); break }
                        if (written == 0L) playback.ifPlaying(onFirstPcm)
                        written += count
                        i += count
                    }
                }
                while (!playback.stopped && t.playbackHeadPosition < written) Thread.sleep(20)
            } catch (e: Throwable) { err = e } finally {
                playback.finish()
                done.complete(err)
            }
        }, "trinity-tts-out")
        gen.start(); out.start()
        try {
            // Stop can end playback while the producer is still waiting for the next token.
            while (!playback.stopped) {
                val piece = select<String?> {
                    done.onAwait { null }
                    texts.onReceiveCatching { result ->
                        result.exceptionOrNull()?.let { throw it }
                        result.getOrNull()
                    }
                } ?: break
                if (piece.isNotBlank()) inbox.put(piece)
            }
            inbox.put(eos)
            done.await()?.let { throw it }
        } catch (e: Throwable) {
            playback.stop()
            inbox.offer(eos)
            throw e
        }
    }

    fun release() { tts?.release(); tts = null; ready = false }

    /** Generates [text] without playing it: samples at 16 kHz (resampled if the voice uses another rate). Blocking. */
    fun synthesize16k(text: String): FloatArray? {
        val engine = tts ?: return null
        return runCatching {
            synchronized(speakLock) {
                val lang = engine.lang().ifEmpty { "en-us" }
                val ph = piperPhonemizeText(text, lang) ?: error("phonemizer failed")
                val codepoints = try { Array(ph.numSentences) { i -> ph.getPhonemes(i) } } finally { ph.close() }
                val c = Collector()
                engine.generateWithConfigAndCallback("", GenerationConfig(sid = 0, speed = 1f, phonemeCodepoints = codepoints), c)
                val rate = engine.sampleRate()
                val s = c.samples()
                if (rate == 16000) s else FloatArray((s.size.toLong() * 16000 / rate).toInt()) { i ->
                    val x = i.toDouble() * rate / 16000; val k = x.toInt().coerceAtMost(s.size - 2); val f = (x - k).toFloat()
                    s[k] * (1 - f) + s[k + 1] * f
                }
            }
        }.onFailure { TLog.w("TTS", "synthesize: ${it.message}") }.getOrNull()
    }

    /** Collects generated audio; a real class for the same JNI reason as [AudioSink]. Never throws. */
    private class Collector : (FloatArray) -> Int {
        private val parts = ArrayList<FloatArray>()
        override fun invoke(samples: FloatArray): Int = try { parts += samples.copyOf(); 1 } catch (e: Throwable) { 0 }
        fun samples(): FloatArray { val out = FloatArray(parts.sumOf { it.size }); var o = 0; parts.forEach { it.copyInto(out, o); o += it.size }; return out }
    }

    /**
     * The sherpa-onnx JNI looks up `invoke([F)Ljava/lang/Integer;` on the callback object by name.
     * A Kotlin lambda is desugared by D8 into an `$$ExternalSyntheticLambda` that only has the
     * erased `invoke(Object)Object`, so the lookup failed and ART aborted the process (0.3.0/0.3.1).
     * A real class overriding `invoke(FloatArray): Int` gets exactly that typed method.
     * Must never throw: a pending exception here aborts the process natively.
     */
    private inner class AudioSink(private val t: AudioTrack, private val rate: Int, private val playback: Playback) : (FloatArray) -> Int {
        @Volatile var written = 0L
        override fun invoke(samples: FloatArray): Int {
            try {
                if (playback.stopped) return 0
                // write in 40 ms chunks so the level follows the audio actually being played
                val chunk = rate / 25
                var i = 0
                while (i < samples.size && !playback.stopped) {
                    val n = minOf(chunk, samples.size - i)
                    var sum = 0.0
                    for (k in i until i + n) sum += samples[k] * samples[k]
                    _level.value = (sqrt(sum / n) * 4).toFloat().coerceIn(0f, 1f)
                    val count = t.write(samples, i, n, AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) { playback.stop(); break }
                    i += count
                    written += count
                }
                return if (playback.stopped) 0 else 1
            } catch (e: Throwable) {
                playback.stop()
                return 0
            }
        }
    }
}
