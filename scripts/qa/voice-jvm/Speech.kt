package android.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle

interface RecognitionListener {
    fun onReadyForSpeech(params: Bundle?)
    fun onBeginningOfSpeech()
    fun onRmsChanged(rmsdB: Float)
    fun onBufferReceived(buffer: ByteArray?)
    fun onEndOfSpeech()
    fun onError(error: Int)
    fun onResults(results: Bundle?)
    fun onPartialResults(partial: Bundle?)
    fun onEvent(eventType: Int, params: Bundle?)
}

class SpeechRecognizer {
    companion object {
        const val ERROR_NO_MATCH = 7
        const val ERROR_SPEECH_TIMEOUT = 6
        const val RESULTS_RECOGNITION = "results"
        fun isRecognitionAvailable(context: Context) = true
        fun createSpeechRecognizer(context: Context) = SpeechRecognizer()
        var start: (RecognitionListener) -> Unit = {}
        var cancelEvent: (RecognitionListener) -> Unit = {}
        var destroyed = 0
    }
    private lateinit var listener: RecognitionListener
    fun setRecognitionListener(l: RecognitionListener) { listener = l }
    fun startListening(intent: Intent) = start(listener)
    fun stopListening() {}
    fun cancel() = cancelEvent(listener)
    fun destroy() { destroyed++ }
}
object RecognizerIntent {
    const val ACTION_RECOGNIZE_SPEECH = "recognize"
    const val EXTRA_LANGUAGE_MODEL = "model"
    const val LANGUAGE_MODEL_FREE_FORM = "free"
    const val EXTRA_PARTIAL_RESULTS = "partial"
    const val EXTRA_CALLING_PACKAGE = "caller"
    const val EXTRA_MAX_RESULTS = "max"
    const val EXTRA_LANGUAGE = "language"
    const val EXTRA_LANGUAGE_PREFERENCE = "preference"
    const val EXTRA_AUDIO_SOURCE = "source"
    const val EXTRA_AUDIO_SOURCE_ENCODING = "encoding"
    const val EXTRA_AUDIO_SOURCE_SAMPLING_RATE = "rate"
    const val EXTRA_AUDIO_SOURCE_CHANNEL_COUNT = "channels"
}
