package dev.trinity.voice

import android.content.Context
import android.content.Intent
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
    ): Result {
        val s = Session()
        main.post { begin(s, language, onPartial, onLevel) }

        // our own end-of-speech: level low + no new words for silenceMs; plus timeouts
        val start = System.currentTimeMillis()
        var stopRequested = false
        try {
            while (!s.done.await(50, TimeUnit.MILLISECONDS)) {
                val now = System.currentTimeMillis()
                val quiet = now - s.lastLoudAt > silenceMs
                when {
                    cancelled() -> { cancel(s); s.finish(Result.NoSpeech) }
                    s.words.isBlank() -> if (now - start > noSpeechTimeoutMs && quiet) { cancel(s); s.finish(Result.NoSpeech) }
                    !stopRequested && now - s.lastWordAt > silenceMs && quiet -> {
                        stopRequested = true
                        main.post { runCatching { s.recognizer?.stopListening() } } // final result follows
                    }
                    stopRequested && now - s.lastWordAt > silenceMs + 2500 -> s.finish(Result.Text(s.words.trim()))
                }
                if (now - start > maxMs) s.finish(if (s.words.isBlank()) Result.NoSpeech else Result.Text(s.words.trim()))
            }
        } catch (_: InterruptedException) {
            s.finish(Result.NoSpeech)
            Thread.currentThread().interrupt()
        } finally {
            main.post { runCatching { s.recognizer?.destroy() }; s.recognizer = null }
        }
        return s.result
    }

    private fun cancel(s: Session) { main.post { runCatching { s.recognizer?.cancel() } } }

    private fun begin(s: Session, language: String, onPartial: (String) -> Unit, onLevel: (Float) -> Unit) {
        if (s.finished) return
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            s.recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    // Google reports roughly -2..10 dB
                    onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                    if (rmsdB > LOUD_DB) s.lastLoudAt = System.currentTimeMillis()
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (!noSpeech) TLog.w(TAG, "recognizer error $error")
                    s.finish(when {
                        s.words.isNotBlank() -> Result.Text(s.words.trim())
                        noSpeech -> Result.NoSpeech
                        else -> Result.Failed(error)
                    })
                }
                override fun onResults(results: Bundle?) {
                    val t = first(results)?.takeIf { it.isNotBlank() } ?: s.words
                    s.finish(if (t.isBlank()) Result.NoSpeech else Result.Text(t.trim()))
                }
                override fun onPartialResults(partial: Bundle?) {
                    val t = first(partial) ?: return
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
            sr.startListening(intent)
        } catch (t: Throwable) {
            TLog.w(TAG, "start failed", t)
            s.finish(Result.Failed(-1))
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
