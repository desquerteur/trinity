package dev.trinity.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.trinity.core.TLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Speech-to-text with the Android system recognizer (on most phones Google's speech service,
 * the same engine as the keyboard microphone). Streams partial words; the utterance ends when
 * the audio level stays low AND no new words arrived for `silenceMs` - or when the recognizer
 * ends it itself. The final text goes straight to the LLM.
 *
 * SpeechRecognizer must be created and driven on the main thread; [listen] blocks the calling
 * (voice) thread until a result, so the voice thread must release its own microphone first.
 */
class AndroidStt(private val context: Context) {
    sealed class Result {
        data class Text(val text: String) : Result()
        /** Nobody spoke / nothing understood. */
        object NoSpeech : Result()
        /** Engine failed (not installed, busy, network, ...): the caller falls back to Whisper. */
        data class Failed(val error: Int) : Result()
    }

    private class Session {
        @Volatile var recognizer: SpeechRecognizer? = null
        @Volatile var words = ""
        @Volatile var lastWordAt = 0L
        @Volatile var lastLoudAt = 0L
        @Volatile var finished = false
        @Volatile var result: Result = Result.NoSpeech
        val done = CountDownLatch(1)

        fun finish(r: Result) {
            synchronized(this) {
                if (finished) return
                finished = true
                result = r
            }
            done.countDown()
        }
    }

    private val main = Handler(Looper.getMainLooper())

    fun available(): Boolean = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    /**
     * Listens for one utterance. [onPartial] gets the growing text, [onLevel] a 0..1 level.
     * [noSpeechTimeoutMs]: give up if no word arrives in this time.
     */
    fun listen(
        language: String,
        noSpeechTimeoutMs: Int,
        silenceMs: Long = 900,
        maxMs: Long = 20_000,
        cancelled: () -> Boolean = { false },
        onPartial: (String) -> Unit = {},
        onLevel: (Float) -> Unit = {},
        audio: AudioInput? = null,
    ): Result {
        if (cancelled()) return Result.NoSpeech
        val s = Session()
        main.post { begin(s, language, onPartial, onLevel, audio) }

        // our own end-of-speech: level low + no new words for silenceMs; plus timeouts
        val start = System.currentTimeMillis()
        var stopRequested = false
        try {
            while (!s.done.await(50, TimeUnit.MILLISECONDS)) {
                val now = System.currentTimeMillis()
                val quiet = now - s.lastLoudAt > silenceMs
                when {
                    cancelled() -> cancel(s)
                    // recorded audio: the recognizer ends by itself when the stream closes
                    audio != null -> Unit
                    s.words.isBlank() -> if (now - start > noSpeechTimeoutMs && quiet) cancel(s)
                    !stopRequested && now - s.lastWordAt > silenceMs && quiet -> {
                        stopRequested = true
                        main.post { runCatching { s.recognizer?.stopListening() } } // final result follows
                    }
                    stopRequested && now - s.lastWordAt > silenceMs + 2500 -> s.finish(Result.Text(s.words.trim()))
                }
                if (now - start > maxMs) s.finish(if (s.words.isBlank()) Result.NoSpeech else Result.Text(s.words.trim()))
            }
        } catch (_: InterruptedException) {
            cancel(s)
            Thread.currentThread().interrupt()
        } finally {
            main.post { runCatching { s.recognizer?.destroy() }; s.recognizer = null }
        }
        return if (cancelled()) Result.NoSpeech else s.result
    }

    private fun cancel(s: Session) {
        // Seal the result before the service can report an error with stale partial words.
        s.finish(Result.NoSpeech)
        main.post { runCatching { s.recognizer?.cancel() } }
    }

    private fun begin(s: Session, language: String, onPartial: (String) -> Unit, onLevel: (Float) -> Unit, audio: AudioInput?) {
        if (s.finished) return
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            s.recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float): Unit = synchronized(s) {
                    if (s.finished) return@synchronized
                    // Google reports roughly -2..10 dB
                    onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                    if (rmsdB > LOUD_DB) s.lastLoudAt = System.currentTimeMillis()
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (s.finished) return
                    val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (!noSpeech) TLog.w(TAG, "recognizer error $error")
                    s.finish(when {
                        s.words.isNotBlank() -> Result.Text(s.words.trim())
                        noSpeech -> Result.NoSpeech
                        else -> Result.Failed(error)
                    })
                }
                override fun onResults(results: Bundle?) {
                    if (s.finished) return
                    val t = first(results)?.takeIf { it.isNotBlank() } ?: s.words
                    s.finish(if (t.isBlank()) Result.NoSpeech else Result.Text(t.trim()))
                }
                override fun onPartialResults(partial: Bundle?): Unit = synchronized(s) {
                    if (s.finished) return@synchronized
                    val t = first(partial) ?: return@synchronized
                    if (t.isNotBlank() && t != s.words) {
                        s.words = t
                        s.lastWordAt = System.currentTimeMillis()
                        onPartial(t)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            tag(language)?.let {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, it)
            }
            if (audio != null) {
                require(Build.VERSION.SDK_INT >= 33) { "recorded audio input needs Android 13+" }
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio.fd)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, audio.sampleRate)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, audio.channels)
            }
            sr.startListening(intent)
            audio?.onStarted?.invoke()
        } catch (t: Throwable) {
            TLog.w(TAG, "start failed", t)
            s.finish(Result.Failed(-1))
        }
    }

    /** Recorded 16-bit PCM fed to the recognizer instead of the microphone (test path, Android 13+). */
    class AudioInput(val fd: ParcelFileDescriptor, val sampleRate: Int, val channels: Int, val onStarted: () -> Unit)

    /**
     * Recognizes a WAV (16-bit PCM) with the system recognizer, through the same [listen] as live speech.
     * The PCM is streamed through a pipe at about real-time pace, as a microphone would deliver it.
     */
    fun recognizeWav(wav: ByteArray, language: String): Pair<Result, Long> {
        val w = Wav.parse(wav)
        val (read, write) = ParcelFileDescriptor.createPipe()
        val writer = Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    val bytesPerSec = w.sampleRate * w.channels * 2
                    val chunk = bytesPerSec / 10 // 100 ms
                    var i = w.dataStart
                    while (i < w.dataEnd) {
                        val n = minOf(chunk, w.dataEnd - i)
                        out.write(wav, i, n); out.flush()
                        i += n
                        Thread.sleep(100)
                    }
                    // a little silence so the recognizer sees the end of the utterance
                    val pad = ByteArray(chunk)
                    repeat(10) { out.write(pad); out.flush(); Thread.sleep(100) }
                }
            }.onFailure { TLog.w(TAG, "wav writer: ${it.message}") }
        }
        val started = System.currentTimeMillis()
        val r = try {
            listen(language, noSpeechTimeoutMs = 30_000, maxMs = 60_000,
                audio = AudioInput(read, w.sampleRate, w.channels) { writer.start() })
        } finally {
            runCatching { read.close() }
            if (!writer.isAlive && writer.state == Thread.State.NEW) runCatching { write.close() }
        }
        return r to (System.currentTimeMillis() - started)
    }

    /** Minimal WAV reader: 16-bit PCM only. */
    class Wav(val sampleRate: Int, val channels: Int, val dataStart: Int, val dataEnd: Int) {
        companion object {
            fun parse(b: ByteArray): Wav {
                fun le32(i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8) or ((b[i + 2].toInt() and 0xff) shl 16) or ((b[i + 3].toInt() and 0xff) shl 24)
                fun le16(i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
                require(b.size > 44 && String(b, 0, 4) == "RIFF" && String(b, 8, 4) == "WAVE") { "not a WAV file" }
                var i = 12
                var rate = 0; var ch = 0; var bits = 0; var fmt = 0
                while (i + 8 <= b.size) {
                    val id = String(b, i, 4); val len = le32(i + 4)
                    if (id == "fmt ") { fmt = le16(i + 8); ch = le16(i + 10); rate = le32(i + 12); bits = le16(i + 22) }
                    if (id == "data") {
                        require(fmt == 1 && bits == 16) { "WAV must be 16-bit PCM (got format $fmt, $bits bit)" }
                        return Wav(rate, ch, i + 8, minOf(b.size, i + 8 + len))
                    }
                    i += 8 + len + (len and 1)
                }
                error("WAV has no data chunk")
            }
        }
    }

    companion object {
        private const val TAG = "AndroidSTT"
        private const val LOUD_DB = 3f

        private fun first(b: Bundle?): String? =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        /** "de" -> "de-DE", "en" -> "en-US", "auto"/"" -> system default, else as given. */
        fun tag(language: String): String? = when (language.lowercase()) {
            "de" -> "de-DE"
            "en" -> "en-US"
            "", "auto" -> null
            else -> language
        }
    }
}
