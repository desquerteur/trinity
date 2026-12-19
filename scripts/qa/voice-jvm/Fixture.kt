import android.content.Context
import android.media.AudioTrack
import android.os.Bundle
import android.speech.SpeechRecognizer as Service
import android.speech.RecognitionListener
import dev.trinity.voice.AndroidStt
import dev.trinity.voice.PiperTts
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.nio.file.Files

fun main() = runBlocking {
    val dir = Files.createTempDirectory("voice-fixture").toFile()
    val context = Context(dir)
    val stt = AndroidStt(context)
    val failures = mutableListOf<String>()
    var total = 0
    suspend fun test(name: String, body: suspend () -> Unit) {
        total++
        Service.start = {}
        Service.cancelEvent = {}
        Service.destroyed = 0
        AudioTrack.tracks.clear()
        AudioTrack.onWrite = { _, n -> n }
        try {
            withTimeout(4000) { body() }
            println("PASS $name")
        } catch (e: Throwable) {
            failures.add(name)
            println("FAIL $name: $e")
        }
    }
    suspend fun voice() = PiperTts(context).also { it.load(dir, "test") }
    fun pieces() = Channel<String>(1).apply { trySend("answer"); close() }
    try {
        dir.resolve("espeak-ng-data").mkdir()
        test("pre-cancelled turn never opens the mic") {
            Service.start = { error("must not start") }
            check(stt.listen("de", 100, cancelled = { true }) === AndroidStt.Result.NoSpeech)
        }
        test("cancel wins over a synchronous service error even with partial text") {
            var started = false
            Service.start = { it.onPartialResults(Bundle("unfinished")); started = true }
            Service.cancelEvent = { it.onError(5) }
            val result = stt.listen("de", 100, cancelled = { started })
            check(result === AndroidStt.Result.NoSpeech) { result }
            check(Service.destroyed == 1)
        }
        test("late partial and RMS after final cannot overwrite the next wake") {
            lateinit var old: RecognitionListener
            val captions = mutableListOf<String>()
            val levels = mutableListOf<Float>()
            Service.start = { old = it; it.onResults(Bundle("one")); it.onError(2) }
            check(stt.listen("de", 100, onPartial = captions::add, onLevel = levels::add) == AndroidStt.Result.Text("one"))
            Service.start = {
                it.onPartialResults(Bundle("two"))
                it.onRmsChanged(4f)
                old.onPartialResults(Bundle("late"))
                old.onRmsChanged(10f)
                old.onResults(Bundle("late"))
                it.onResults(Bundle("two"))
            }
            check(stt.listen("de", 100, onPartial = captions::add, onLevel = levels::add) == AndroidStt.Result.Text("two"))
            check(captions == listOf("two") && levels == listOf(0.5f)) { "$captions $levels" }
            check(Service.destroyed == 2)
        }
        test("timeout drops callbacks and a genuine failure still permits fallback") {
            lateinit var old: RecognitionListener
            var updates = 0
            Service.start = { old = it }
            check(stt.listen("de", 0, onPartial = { updates++ }, onLevel = { updates++ }) === AndroidStt.Result.NoSpeech)
            old.onPartialResults(Bundle("late"))
            old.onRmsChanged(7f)
            Service.start = { it.onError(2) }
            check(stt.listen("de", 100) == AndroidStt.Result.Failed(2))
            check(updates == 0) { "late updates: $updates" }
        }
        test("Stop during write, then new speech, never revives old PCM") {
            val tts = voice()
            var stalePcm = false
            AudioTrack.onWrite = { track, n ->
                if (track === AudioTrack.tracks.first() && track.offsets.size == 1) {
                    tts.stop()
                    runBlocking { tts.speak("next") }
                    4
                } else n
            }
            tts.speakStream(pieces(), 1f, onFirstPcm = { stalePcm = true })
            val (old, next) = AudioTrack.tracks
            check(old.paused && old.flushed && old.released && next.released)
            check(!stalePcm && old.offsets == listOf(0)) { "stale=$stalePcm offsets=${old.offsets}" }
            check(next.playbackHeadPosition == 16)
        }
        test("Stop unblocks a stream even when the producer stays open") {
            val tts = voice()
            val open = Channel<String>(1)
            open.trySend("answer")
            AudioTrack.onWrite = { _, _ -> tts.stop(); 0 }
            try { tts.speakStream(open, 1f) } finally { open.cancel() }
            check(AudioTrack.tracks.single().released)
        }
        test("announcement retries short writes and drains only accepted frames") {
            val tts = voice()
            AudioTrack.onWrite = { _, n -> minOf(4, n) }
            tts.speak("short writes")
            check(AudioTrack.tracks.single().offsets == listOf(0, 4, 8, 12))
        }
        test("normal stream reports first PCM once and releases") {
            var events = 0
            voice().speakStream(pieces(), 1f, onFirstPcm = { events++ })
            check(events == 1 && AudioTrack.tracks.single().released)
        }
    } finally { dir.deleteRecursively() }
    check(failures.isEmpty()) { "${failures.size}/$total failed: $failures" }
    println("$total/$total passed")
}
