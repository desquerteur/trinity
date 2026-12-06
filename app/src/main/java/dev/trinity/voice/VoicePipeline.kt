package dev.trinity.voice

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.trinity.cluster.ClusterNode
import dev.trinity.core.ConfigStore
import dev.trinity.core.TLog
import dev.trinity.intelligence.Brain
import dev.trinity.intelligence.SentenceSplitter
import dev.trinity.intelligence.speakable
import dev.trinity.voice.wakeword.MicroWakeWordDetector
import dev.trinity.voice.wakeword.WakeWordCatalog
import dev.trinity.voice.wakeword.loadStop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/** States of the face (spec §5); each reflects a real system state. */
enum class EyeState { SLEEPING, IDLE, AWAKENING, LISTENING, UNDERSTANDING, THINKING, SPEAKING, HAPPY, CONFUSED, ERROR, MUTED, DISCONNECTED, ALERT }

data class VoiceStatus(
    val state: EyeState = EyeState.IDLE,
    val caption: String = "",
    val lastHeard: String = "",
    val lastAnswer: String = "",
    val micLevel: Float = 0f,
    val micActive: Boolean = false,
    /** Recognizer used for the last utterance: "google", "whisper" or "whisper (fallback: …)". */
    val sttUsed: String = "",
    /** Text heard by the recognizer in the last utterance, with how long recognition took. */
    val sttMs: Long = 0,
)

/**
 * Trinity Voice Engine: wake word -> arbitration -> recording with end-of-speech detection ->
 * whisper.cpp -> Brain (llama.cpp, streamed) -> Piper, sentence by sentence while the model is
 * still generating. Follow-up questions without a new wake word, barge-in with the wake word,
 * push-to-talk. Audio before the wake word never leaves the device and is never stored.
 */
class VoicePipeline(
    private val context: Context,
    private val store: ConfigStore,
    private val cluster: ClusterNode,
    private val brain: Brain,
    private val stt: WhisperStt,
    private val androidStt: AndroidStt,
    private val tts: PiperTts,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
) {
    private val _status = MutableStateFlow(VoiceStatus())
    val status: StateFlow<VoiceStatus> = _status
    @Volatile private var pushToTalk = false
    private var lastPeakLog = 0L
    @Volatile private var cancelTurn = false
    private var thread: Thread? = null
    private var detector: MicroWakeWordDetector? = null
    private var detectorKey = ""
    @Volatile var lastInteraction = System.currentTimeMillis(); private set

    // name training: the trained name works like a second wake word
    private var nameSpotter: dev.trinity.voice.name.NameSpotter? = null
    private var nameKey = ""
    private var lastNameLog = 0L
    /** True while the name training records takes: the voice loop releases the microphone. */
    @Volatile var paused = false

    /** Monotonic offsets for the current/last turn; zero means that stage has not happened. */
    class AnswerTiming internal constructor(val startedMs: Long = SystemClock.elapsedRealtime()) {
        internal val text = AtomicLong(0)
        internal val piece = AtomicLong(0)
        internal val pcm = AtomicLong(0)
        val firstTextMs: Long get() = text.get()
        val firstPieceMs: Long get() = piece.get()
        val firstPcmMs: Long get() = pcm.get()
        internal fun mark(stage: AtomicLong) {
            stage.compareAndSet(0, (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1))
        }
    }

    @Volatile var lastAnswerTiming: AnswerTiming? = null; private set
    @Volatile private var debugText: String? = null

    /** Feeds [text] into the voice loop as if it had just been recognized (tests without a person). */
    fun debugAsk(text: String) { debugText = text }

    /** Loads Whisper on demand when the system recognizer fails (it is not kept in RAM otherwise). */
    @Volatile var ensureWhisper: (suspend () -> Boolean)? = null

    private fun updateNameSpotter(c: dev.trinity.core.DeviceConfig) {
        val s = c.system
        val key = if (s.nameEnabled && s.nameTemplates.isNotEmpty()) "${s.nameTrainedAt}/${s.nameThreshold}/${s.nameSensitivity}/${s.nameTemplates.size}" else ""
        if (key == nameKey) return
        nameSpotter?.close(); nameSpotter = null; nameKey = key
        if (key.isEmpty()) return
        // trainings from before 0.3.27 could be calibrated to 0.99, out of reach of the user's own voice
        // (live ~0.94); use 0.92 for those right away, without waiting for the config migration
        val base = if (s.nameThreshold >= 0.985f) 0.92f else s.nameThreshold
        val thr = (base - s.nameSensitivity).coerceIn(0.7f, 0.995f)
        nameSpotter = runCatching {
            val t = s.nameTemplates.mapNotNull { dev.trinity.voice.name.SpeechEmbedder.decode(it) }
            dev.trinity.voice.name.NameSpotter(context, t, thr)
        }.onFailure { TLog.e(TAG, "name spotter", it) }.getOrNull()
        TLog.i(TAG, "name \"${s.nameWord}\" active (${s.nameTemplates.size} templates, threshold ${"%.3f".format(thr)})")
    }

    fun start() {
        if (thread?.isAlive == true) return
        thread = Thread({ runLoop() }, "trinity-voice").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() { thread?.interrupt(); thread = null }

    fun triggerPushToTalk() { pushToTalk = true; lastInteraction = System.currentTimeMillis() }

    /** Stops a ringing timer, or speaking / the current turn (tap on the eyes while Trinity talks). */
    fun interrupt() { if (stopRing()) return; cancelTurn = true; tts.stop() }

    // ------------------------------------------------------------------ ringing timers and alarms

    @Volatile private var ringStop = false
    @Volatile var ringing = false; private set
    private val ringMutex = kotlinx.coroutines.sync.Mutex()
    private var stopDetector: MicroWakeWordDetector? = null

    /**
     * Rings a timer/alarm/reminder: a chime and [text], repeated with the alert face until [stopRing]
     * ("Stopp", the wake word, a tap, the notification) or after [dev.trinity.timers.TimerManager.RING_MS].
     * A second timer that fires meanwhile rings right after this one.
     */
    suspend fun ring(text: String) {
        ringMutex.lock()
        try {
            ringStop = false
            ringing = true
            lastInteraction = System.currentTimeMillis()
            set(EyeState.ALERT, text)
            // after a reboot the voice loads a few seconds after the node starts
            var waited = 0
            while (!tts.ready && waited < 30_000 && !ringStop) { kotlinx.coroutines.delay(250); waited += 250 }
            val until = System.currentTimeMillis() + dev.trinity.timers.TimerManager.RING_MS
            var round = 0
            while (!ringStop && round < 12 && System.currentTimeMillis() < until) {
                set(EyeState.ALERT, text)
                kotlinx.coroutines.withContext(Dispatchers.IO) { chime() }
                if (ringStop) break
                if (tts.ready) runCatching { tts.speak(text, store.current.system.speechRate) }.onFailure { TLog.e(TAG, "ring tts", it) }
                round++
                var p = 0
                while (!ringStop && p < 2500) { kotlinx.coroutines.delay(100); p += 100 }
                lastInteraction = System.currentTimeMillis()
            }
            TLog.i(TAG, "ring ended after $round round(s)${if (ringStop) " (stopped)" else ""}")
        } finally {
            ringing = false
            ringStop = false
            if (_status.value.state == EyeState.ALERT) set(EyeState.HAPPY, "")
            lastInteraction = System.currentTimeMillis()
            ringMutex.unlock()
            if (_status.value.state == EyeState.HAPPY) { kotlinx.coroutines.delay(600); if (_status.value.state == EyeState.HAPPY) set(EyeState.IDLE, "") }
        }
    }

    /** Silences a ringing timer; false if nothing rang. */
    fun stopRing(): Boolean {
        if (!ringing) return false
        ringStop = true
        tts.stop()
        TLog.i(TAG, "ring stopped")
        return true
    }

    private fun chime() {
        runCatching {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 90)
            repeat(3) {
                if (ringStop) return@repeat
                tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 160)
                Thread.sleep(320)
            }
            Thread.sleep(150)
            tg.release()
        }
    }

    /** Detector for "Stop" (bundled microWakeWord model), only run while something rings. */
    private fun stopDetectorOrNull(): MicroWakeWordDetector? = stopDetector ?: runCatching {
        MicroWakeWordDetector(listOf(WakeWordCatalog.loadStop(context)))
    }.onFailure { TLog.w(TAG, "stop word model: ${it.message}") }.getOrNull().also { stopDetector = it }

    /** Speaks an announcement (from another device or the coordinator). */
    fun announce(text: String) {
        scope.launch(Dispatchers.Default) {
            if (!tts.ready) return@launch
            set(EyeState.SPEAKING, text)
            runCatching { tts.speak(text, store.current.system.speechRate) }
            set(EyeState.IDLE)
        }
    }

    private fun set(s: EyeState, caption: String = _status.value.caption) {
        _status.value = _status.value.copy(state = s, caption = caption)
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun runLoop() {
        val mic = AudioInput(echoCancel = true)
        val ep = Endpointer()
        try {
            while (!Thread.currentThread().isInterrupted) {
                val c = store.current
                if (c.muted || !hasMic() || !enabled() || paused) {
                    mic.stop()
                    _status.value = _status.value.copy(micActive = false, micLevel = 0f)
                    set(if (c.muted || !hasMic()) EyeState.MUTED else EyeState.IDLE)
                    Thread.sleep(300)
                    continue
                }
                val key = "${c.system.wakeWord}/${c.wakeSensitivity}"
                if (detector == null || key != detectorKey) {
                    detector?.close()
                    detector = MicroWakeWordDetector(listOf(WakeWordCatalog.load(context, c.system.wakeWord, c.wakeSensitivity)))
                    detectorKey = key
                    TLog.i(TAG, "wake word ${c.system.wakeWord}")
                }
                updateNameSpotter(c)
                try { mic.start() } catch (t: Throwable) { TLog.e(TAG, "mic", t); set(EyeState.ERROR, "Microphone unavailable"); Thread.sleep(2000); continue }
                _status.value = _status.value.copy(micActive = true)
                if (_status.value.state == EyeState.MUTED || _status.value.state == EyeState.ERROR) set(EyeState.IDLE, "")

                val frame = mic.read()
                val level = AudioInput.levelDb(frame)
                _status.value = _status.value.copy(micLevel = ((level + 60f) / 60f).coerceIn(0f, 1f))
                debugText?.let { dbg ->
                    debugText = null
                    TLog.i(TAG, "debug ask: $dbg")
                    lastInteraction = System.currentTimeMillis()
                    _status.value = _status.value.copy(lastHeard = dbg, caption = dbg, sttUsed = "debug", sttMs = 0)
                    answer(mic, dbg)
                    runCatching { runBlocking { cluster.voiceSession(false) } }
                    detector!!.reset()
                    if (_status.value.state !in setOf(EyeState.ERROR, EyeState.CONFUSED)) set(EyeState.IDLE)
                    continue
                }
                var triggered = false
                var confidence = 1f
                val manual = pushToTalk
                if (manual) { pushToTalk = false; triggered = true }
                else {
                    ep.trackNoise(level)
                    val det = detector!!.detect(frame.duplicate().order(ByteOrder.LITTLE_ENDIAN))
                    val nameHit = nameSpotter?.let { ns -> runCatching { ns.process(frame) }.getOrNull() }
                    if (det != null) { triggered = true; confidence = det.probability; TLog.i(TAG, "wake word (p=${"%.2f".format(det.probability)})") }
                    else if (nameHit != null) { triggered = true; confidence = nameHit; TLog.i(TAG, "name heard (score ${"%.3f".format(nameHit)})") }
                    else if (nameSpotter != null && System.currentTimeMillis() - lastNameLog > 3000) {
                        lastNameLog = System.currentTimeMillis()
                        val p = nameSpotter!!.takePeak()
                        val thr = nameSpotter!!.threshold
                        if (p >= thr - 0.05f) TLog.i(TAG, "name near-miss ${"%.3f".format(p)} (threshold ${"%.3f".format(thr)})")
                    }
                    if (det == null && nameHit == null && System.currentTimeMillis() - lastPeakLog > 3000) {
                        lastPeakLog = System.currentTimeMillis()
                        val (peak, cut) = detector!!.takePeak()
                        if (peak >= cut * 0.5f) TLog.i(TAG, "wake near-miss p=${"%.2f".format(peak)} (cutoff ${"%.2f".format(cut)})")
                    }
                }
                // while a timer rings, "Stopp", the wake word or a tap silences it (no conversation starts)
                if (ringing) {
                    val stopWord = stopDetectorOrNull()?.detect(frame.duplicate().order(ByteOrder.LITTLE_ENDIAN)) != null
                    if (triggered || stopWord) {
                        TLog.i(TAG, if (stopWord) "stop word heard" else "wake word / tap while ringing")
                        stopRing()
                        detector!!.reset()
                        continue
                    }
                }
                if (!triggered) continue

                lastInteraction = System.currentTimeMillis()
                set(EyeState.AWAKENING, "")
                val snr = ep.snrDb(level)
                val win = manual || runBlocking { cluster.arbitrate(confidence, level, snr, inSession = false) }
                if (!win) {
                    TLog.i(TAG, "wake not granted on this device")
                    detector!!.reset()
                    set(EyeState.IDLE, "")
                    continue
                }
                conversation(mic, ep)
                detector!!.reset()
                lastInteraction = System.currentTimeMillis()
                if (_status.value.state !in setOf(EyeState.ERROR, EyeState.CONFUSED)) set(EyeState.IDLE)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            TLog.e(TAG, "voice loop crashed", t)
            set(EyeState.ERROR, t.message ?: "voice error")
        } finally {
            mic.stop()
            detector?.close(); detector = null
            stopDetector?.close(); stopDetector = null
            nameSpotter?.close(); nameSpotter = null; nameKey = ""
        }
    }

    /** One or more turns: listen, transcribe, answer, then listen again for a follow-up. */
    private fun conversation(mic: AudioInput, ep: Endpointer) {
        try { conversationTurns(mic, ep) }
        finally { runCatching { runBlocking { cluster.voiceSession(false) } } }
    }

    private fun conversationTurns(mic: AudioInput, ep: Endpointer) {
        var followUp = false
        while (!Thread.currentThread().isInterrupted) {
            val c = store.current
            if (followUp && c.system.followUpSeconds <= 0) return
            cancelTurn = false
            // this phone owns the voice while the conversation lasts: other phones that hear "Luna"
            // meanwhile lose the arbitration (0.3.30)
            runCatching { runBlocking { cluster.voiceSession(true) } }
            val prompt = if (followUp) {
                if (c.system.language == "en") "Listening for a follow-up" else "Ich höre auf eine Nachfrage"
            } else ""
            TLog.i(TAG, "command capture: " + if (followUp) "follow-up" else "wake or tap")
            set(EyeState.LISTENING, prompt)
            playCue()
            val timeout = if (followUp) c.system.followUpSeconds * 1000 else 7000
            var text: String? = null
            val googleAvailable = androidStt.available()
            var useWhisper = c.system.sttEngine == "whisper" || !googleAvailable
            var used = if (c.system.sttEngine != "whisper" && !googleAvailable) "whisper (fallback: no system recognizer)" else if (useWhisper) "whisper" else "google"
            val t0 = System.currentTimeMillis()
            if (!useWhisper) {
                when (val r = listenSystem(mic, c.system.language, timeout)) {
                    is AndroidStt.Result.Text -> text = r.text
                    AndroidStt.Result.NoSpeech -> if (followUp || cancelTurn) return else { set(EyeState.CONFUSED, "?"); Thread.sleep(1200); return }
                    is AndroidStt.Result.Failed -> {
                        TLog.w(TAG, "system recognizer failed (${r.error}), falling back to whisper")
                        useWhisper = true
                        used = "whisper (fallback: system recognizer error ${r.error})"
                        set(EyeState.LISTENING, prompt)
                    }
                }
                if (cancelTurn) return
            }
            if (useWhisper) {
                val pcm = record(mic, ep, timeout) ?: return
                if (cancelTurn) return
                if (!stt.ready) runCatching { runBlocking { ensureWhisper?.invoke() } }
                if (!stt.ready) { set(EyeState.ERROR, "Speech recognition is not ready yet"); speakSafe(notReadyText()); return }
                set(EyeState.UNDERSTANDING, "")
                text = runCatching { runBlocking { stt.transcribe(pcm, c.system.language) } }
                    .onFailure { TLog.e(TAG, "stt", it) }.getOrNull()
            }
            if (text.isNullOrBlank() || text.length < 2) {
                if (followUp) return
                set(EyeState.CONFUSED, "?")
                Thread.sleep(1200)
                return
            }
            val ms = System.currentTimeMillis() - t0
            TLog.i(TAG, "heard ${text.length} chars via $used in $ms ms")
            _status.value = _status.value.copy(lastHeard = text, caption = text, sttUsed = used, sttMs = ms)
            when (answer(mic, text)) {
                AnswerEnd.DONE -> followUp = true
                AnswerEnd.WAKE_AGAIN -> followUp = false
                AnswerEnd.STOP -> return
            }
        }
    }

    /**
     * One utterance through the Android system recognizer. Our own microphone is released while
     * it listens (the recognizer needs the mic) and taken back afterwards for barge-in.
     */
    private fun listenSystem(mic: AudioInput, language: String, timeoutMs: Int): AndroidStt.Result {
        mic.stop()
        try {
            return androidStt.listen(
                language = language,
                noSpeechTimeoutMs = timeoutMs,
                silenceMs = 1500, // Noriel: people pause mid-sentence; 0.9 s cut them off
                cancelled = { cancelTurn || Thread.currentThread().isInterrupted },
                onPartial = { p -> _status.value = _status.value.copy(state = EyeState.LISTENING, caption = p) },
                onLevel = { l -> _status.value = _status.value.copy(micLevel = l) },
            )
        } finally {
            try { mic.start() } catch (t: Throwable) { TLog.e(TAG, "mic restart", t) }
        }
    }

    /** Records until end of speech; null if nobody spoke. */
    private fun record(mic: AudioInput, ep: Endpointer, noSpeechTimeoutMs: Int): ShortArray? {
        ep.reset()
        val out = ShortArrayBuilder()
        // short pre-roll is not kept: recording starts after the wake word / cue
        while (!Thread.currentThread().isInterrupted && !cancelTurn) {
            val f = mic.read()
            val level = AudioInput.levelDb(f)
            _status.value = _status.value.copy(micLevel = ((level + 60f) / 60f).coerceIn(0f, 1f))
            out.add(f)
            when (ep.push(level, 20, noSpeechTimeoutMs)) {
                Endpointer.Result.TIMEOUT_NO_SPEECH -> return null
                Endpointer.Result.END, Endpointer.Result.MAX_LENGTH -> return out.toArray()
                else -> {}
            }
        }
        return null
    }

    /** Streams TTS, then reports whether the turn ended, was stopped or was interrupted by a wake. */
    private enum class AnswerEnd { DONE, WAKE_AGAIN, STOP }

    private fun answer(mic: AudioInput, userText: String): AnswerEnd {
        val timing = AnswerTiming()
        lastAnswerTiming = timing
        set(EyeState.THINKING, userText)
        val sentences = Channel<String>(Channel.UNLIMITED)
        val full = StringBuilder()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val splitter = SentenceSplitter()
        val gen: Job = scope.launch(Dispatchers.IO) {
            try {
                brain.answer(
                    userText,
                    onDelta = { d ->
                        if (d.isNotBlank()) timing.mark(timing.text)
                        full.append(d)
                        splitter.push(d).forEach { sentences.send(it) }
                    },
                    onReset = { full.clear(); splitter.reset() },
                )
                splitter.flush()?.let { sentences.send(it) }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                sentences.close()
            }
        }
        // 0.3.29: one TTS session per answer – the next piece is synthesized while the current one
        // plays, so speech starts after the first clause and runs without gaps
        val speaker: Job = scope.launch(Dispatchers.Default) {
            if (!tts.ready) { for (s in sentences) { }; return@launch }
            val pieces = Channel<String>(Channel.UNLIMITED)
            val pump = launch {
                for (s in sentences) {
                    if (cancelTurn) break
                    val clean = speakable(s)
                    if (clean.isNotBlank()) {
                        timing.mark(timing.piece)
                        pieces.send(clean)
                    }
                }
                pieces.close()
            }
            try {
                tts.speakStream(
                    pieces, store.current.system.speechRate,
                    onPiece = { p -> set(EyeState.SPEAKING, p) },
                    onFirstPcm = {
                        timing.mark(timing.pcm)
                        TLog.i(TAG, "firstPcmMs=${timing.firstPcmMs} firstTextMs=${timing.firstTextMs} firstPieceMs=${timing.firstPieceMs} source=${brain.lastSource}")
                    },
                )
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                TLog.e(TAG, "tts", t)
            } finally {
                pump.cancel()
            }
        }
        // keep listening for the wake word while thinking/speaking: barge-in
        val det = detector!!
        det.reset()
        // 0.3.30: the "Stopp" detector fired on the tail of the user's own question and aborted every
        // answer (14:35, A05s) – off until it is tuned with real recordings; "Hey Luna" or a tap interrupt
        val stopDet: MicroWakeWordDetector? = null
        var stopWord = false
        var wakeAgain = false
        var lastPing = System.currentTimeMillis()
        while ((gen.isActive || speaker.isActive) && !Thread.currentThread().isInterrupted) {
            val f = mic.read()
            if (cancelTurn) break
            // long answers (big models): keep the conversation claimed at the coordinator
            if (System.currentTimeMillis() - lastPing > 10_000) { lastPing = System.currentTimeMillis(); scope.launch { runCatching { cluster.voiceSession(true) } } }
            if (det.detect(f.duplicate().order(ByteOrder.LITTLE_ENDIAN)) != null) {
                TLog.i(TAG, "barge-in")
                wakeAgain = true
                cancelTurn = true
                break
            }
            // "Stopp" ends generation and speech; the conversation ends too (0.3.29)
            if (stopDet?.detect(f.duplicate().order(ByteOrder.LITTLE_ENDIAN)) != null) {
                TLog.i(TAG, "stop word while answering")
                stopWord = true; cancelTurn = true
                break
            }
        }
        if (stopWord) {
            tts.stop(); gen.cancel(); speaker.cancel()
            cancelTurn = false
            set(EyeState.IDLE, "")
            return AnswerEnd.STOP
        }
        if (Thread.currentThread().isInterrupted) {
            tts.stop(); gen.cancel(); speaker.cancel()
            return AnswerEnd.STOP
        }
        if (cancelTurn) {
            tts.stop(); gen.cancel(); speaker.cancel()
            cancelTurn = false
            return if (wakeAgain) AnswerEnd.WAKE_AGAIN else AnswerEnd.STOP
        }
        failure.get()?.let {
            TLog.e(TAG, "answer failed", it)
            set(EyeState.ERROR, it.message ?: "error")
            speakSafe(if (store.current.system.language == "en") "Sorry, I could not get an answer." else "Entschuldige, ich konnte gerade keine Antwort bekommen.")
            return AnswerEnd.STOP
        }
        _status.value = _status.value.copy(lastAnswer = full.toString())
        set(EyeState.HAPPY)
        Thread.sleep(250)
        return AnswerEnd.DONE
    }

    private fun notReadyText() = if (store.current.system.language == "en") "I am still loading my speech models." else "Ich lade noch meine Sprachmodelle."

    private fun speakSafe(t: String) {
        if (!tts.ready) return
        runCatching { runBlocking { tts.speak(t, store.current.system.speechRate) } }
    }

    private fun playCue() {
        runCatching {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 35)
            tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 80)
            Thread.sleep(90)
            tg.release()
        }
    }

    private class ShortArrayBuilder {
        private var data = ShortArray(16000 * 4)
        private var n = 0
        fun add(b: java.nio.ByteBuffer) {
            val sb = b.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val k = sb.remaining()
            if (n + k > data.size) data = data.copyOf(maxOf(data.size * 2, n + k))
            sb.get(data, n, k); n += k
        }
        fun toArray(): ShortArray = data.copyOf(n)
    }

    companion object { private const val TAG = "Voice" }
}
