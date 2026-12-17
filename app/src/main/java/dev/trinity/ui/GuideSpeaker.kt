package dev.trinity.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.trinity.SetupGuide.Language

/** Setup may start offline without a Piper model. Use only a locally installed Android voice. */
internal class GuideSpeaker(context: Context) {
    var speaking by mutableStateOf(false); private set
    var unavailable by mutableStateOf(false); private set
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var closed = false
    private var failed = false
    private var nextId = 0L
    private var currentId: String? = null
    private var pending: Pair<Language, String>? = null
    private val engine = TextToSpeech(context.applicationContext) { status ->
        main.post {
            if (closed) return@post
            ready = status == TextToSpeech.SUCCESS
            failed = !ready
            if (ready) attachListener()
            pending?.let { (language, text) -> pending = null; play(language, text) }
        }
    }

    private fun attachListener() {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { main.post { if (id == currentId) speaking = true } }
            override fun onDone(id: String) = finish(id, false)
            @Deprecated("Required by Android's UtteranceProgressListener")
            override fun onError(id: String) = finish(id, true)
            override fun onStop(id: String, interrupted: Boolean) = finish(id, false)
        })
    }

    private fun finish(id: String, error: Boolean) {
        main.post {
            if (id != currentId) return@post
            currentId = null
            speaking = false
            unavailable = error
        }
    }

    fun play(language: Language, text: String) {
        if (closed) return
        stop()
        if (!ready) {
            if (failed) unavailable = true else pending = language to text
            return
        }
        val voice = runCatching { engine.voices }
            .getOrNull().orEmpty().filter {
                !it.isNetworkConnectionRequired && it.locale.language == language.code &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }.maxWithOrNull(compareBy({ it.locale.country == language.locale.country }, { it.quality }, { it.name }))
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            unavailable = true
            return
        }
        val id = (++nextId).toString()
        currentId = id
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finish(id, true)
    }

    fun stop() {
        pending = null
        currentId = null
        speaking = false
        unavailable = false
        if (ready) engine.stop()
    }

    fun close() { closed = true; stop(); engine.shutdown() }
}
