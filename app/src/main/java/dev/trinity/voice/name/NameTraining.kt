package dev.trinity.voice.name

import android.content.Context
import dev.trinity.cluster.ClusterNode
import dev.trinity.core.ConfigStore
import dev.trinity.core.TLog
import dev.trinity.voice.AudioInput
import dev.trinity.voice.Endpointer
import dev.trinity.voice.PiperTts
import dev.trinity.voice.VoicePipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.nio.ByteOrder

/**
 * Guided name training: records the user's takes of the name (on this phone, or as WAVs through the web
 * API), records room noise, builds the templates with [NameTrainer] and stores them in the shared system
 * config, so every phone of the system reacts to the name.
 */
class NameTraining(
    private val context: Context,
    private val store: ConfigStore,
    private val cluster: ClusterNode,
    private val tts: PiperTts,
    private val voice: VoicePipeline,
) {
    /** The prompts of the guided enrollment, one take each. */
    data class Prompt(val id: String, val de: String, val en: String)

    val prompts = listOf(
        Prompt("normal", "Sag den Namen ganz normal", "Say the name normally"),
        Prompt("loud", "Jetzt laut, wie quer durchs Zimmer", "Now loud, as if across the room"),
        Prompt("quiet", "Jetzt leise", "Now quietly"),
        Prompt("high", "Mit höherer Stimme", "In a higher voice"),
        Prompt("low", "Mit tieferer Stimme", "In a lower voice"),
        Prompt("fast", "Schnell", "Quickly"),
        Prompt("slow", "Langsam und gedehnt", "Slowly, drawn out"),
        Prompt("far", "Aus zwei, drei Metern Entfernung", "From two or three metres away"),
        Prompt("question", "Fragend, wie „Luna?“", "As a question"),
        Prompt("normal2", "Noch einmal ganz normal", "Once more, normally"),
    )

    private val takes = mutableListOf<ShortArray>()
    private var room: ShortArray? = null
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    data class State(val takes: Int = 0, val hasRoom: Boolean = false, val busy: String = "", val message: String = "", val lastLevelDb: Float = -96f)

    @Synchronized fun addTake(pcm: ShortArray) { takes += pcm; publish() }
    @Synchronized fun setRoom(pcm: ShortArray) { room = pcm; publish() }
    @Synchronized fun clear() { takes.clear(); room = null; publish("") }
    private fun publish(msg: String = _state.value.message) { _state.value = _state.value.copy(takes = takes.size, hasRoom = room != null, message = msg) }

    /** Records one take with the phone's microphone (voice loop paused). Returns null if nothing was said. */
    suspend fun recordTake(timeoutMs: Int = 6000): ShortArray? = withMic("take") { mic ->
        val ep = Endpointer(startMarginDb = 10f, endSilenceMs = 350, maxUtteranceMs = 3000)
        val pre = ArrayDeque<ShortArray>() // 400 ms before the start
        val out = ArrayList<ShortArray>()
        // learn the noise floor for 300 ms
        repeat(15) { ep.trackNoise(AudioInput.levelDb(mic.read())) }
        var tail = 0
        while (true) {
            val f = mic.read(); val lv = AudioInput.levelDb(f)
            _state.value = _state.value.copy(lastLevelDb = lv)
            val pcm = toShorts(f)
            when (ep.push(lv, 20, timeoutMs)) {
                Endpointer.Result.WAITING -> { pre.addLast(pcm); if (pre.size > 20) pre.removeFirst() }
                Endpointer.Result.SPEECH -> { if (out.isEmpty()) out += pre; out += pcm }
                Endpointer.Result.TIMEOUT_NO_SPEECH -> return@withMic null
                Endpointer.Result.END, Endpointer.Result.MAX_LENGTH -> { out += pcm; if (++tail >= 10) break }
            }
        }
        concatAll(out).also { addTake(it) }
    }

    /** Records [ms] of room noise (the user stays quiet) for the calibration. */
    suspend fun recordRoom(ms: Int = 4000): ShortArray? = withMic("room") { mic ->
        val out = ArrayList<ShortArray>()
        repeat(ms / 20) { out += toShorts(mic.read()) }
        concatAll(out).also { setRoom(it) }
    }

    private suspend fun <T> withMic(what: String, block: (AudioInput) -> T): T = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(busy = what)
        voice.paused = true
        Thread.sleep(400) // the voice loop releases the microphone within one frame / 300 ms
        val mic = AudioInput(echoCancel = true)
        try { mic.start(); block(mic) } finally {
            mic.stop(); voice.paused = false
            _state.value = _state.value.copy(busy = "", lastLevelDb = -96f)
        }
    }

    /** Builds and stores the name model from the collected takes. */
    suspend fun train(word: String): NameTrainer.Result = withContext(Dispatchers.Default) {
        val (t, r) = synchronized(this@NameTraining) { takes.toList() to room }
        require(t.size >= 3) { "Record at least 3 takes of the name first (have ${t.size})" }
        _state.value = _state.value.copy(busy = "training")
        try {
            val lang = store.current.system.language
            val fillers = NameTrainer.fillerWords(lang).mapNotNull { w -> tts.synthesize16k(w)?.let { NameTrainer.floatsTo16(it) } }
            if (fillers.isEmpty()) TLog.w("Name", "no voice for filler words – training without sentence augmentation")
            val res = NameTrainer.train(context, t, r, fillers)
            cluster.updateSystemConfig { s ->
                s.copy(
                    nameEnabled = true, nameTemplates = res.templates.map { SpeechEmbedder.encode(it) }, nameThreshold = res.threshold,
                    nameWord = word.ifBlank { s.assistantName }, nameTrainedAt = System.currentTimeMillis(),
                )
            }
            publish("Trained with ${res.takes} takes (threshold ${"%.2f".format(res.threshold)})")
            res
        } finally { _state.value = _state.value.copy(busy = "") }
    }

    /** Scores a clip against the stored model: (best score, effective threshold). */
    fun test(pcm: ShortArray, live: Boolean = false): Pair<Float, Float> {
        val s = store.current.system
        val templates = s.nameTemplates.mapNotNull { SpeechEmbedder.decode(it) }
        require(templates.isNotEmpty()) { "No name trained yet" }
        val score = SpeechEmbedder(context).use { emb ->
            if (!live) NameTrainer.bestScore(emb, pcm, templates)
            else {
                // exactly the live path: gated stream after 2 s of silence, as in the voice loop
                val st = emb.Stream(gated = true)
                var best = 0f
                val feed = NameTrainer.concat(ShortArray(32000), pcm)
                st.push(feed) { e -> best = maxOf(best, templates.maxOf { SpeechEmbedder.dot(e, it) }) }
                best
            }
        }
        return score to (s.nameThreshold - s.nameSensitivity)
    }

    suspend fun forget() {
        clear()
        cluster.updateSystemConfig { it.copy(nameEnabled = false, nameTemplates = emptyList(), nameThreshold = 0f, nameWord = "", nameTrainedAt = 0) }
    }

    companion object {
        fun toShorts(f: java.nio.ByteBuffer): ShortArray {
            val b = f.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            return ShortArray(b.remaining() / 2) { b.short }
        }
        fun concatAll(parts: List<ShortArray>): ShortArray {
            val out = ShortArray(parts.sumOf { it.size }); var o = 0
            parts.forEach { it.copyInto(out, o); o += it.size }
            return out
        }
        /** 16-bit mono PCM samples of a 16 kHz WAV. */
        fun wavPcm(wav: ByteArray): ShortArray {
            val w = dev.trinity.voice.AndroidStt.Wav.parse(wav)
            require(w.sampleRate == 16000 && w.channels == 1) { "WAV must be 16 kHz mono (got ${w.sampleRate} Hz, ${w.channels} ch)" }
            val b = java.nio.ByteBuffer.wrap(wav, w.dataStart, w.dataEnd - w.dataStart).order(ByteOrder.LITTLE_ENDIAN)
            return ShortArray(b.remaining() / 2) { b.short }
        }
    }
}
