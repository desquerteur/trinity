package dev.trinity.voice

import android.content.Context
import dev.trinity.core.DeviceProbe
import dev.trinity.core.NativeProcess
import dev.trinity.core.TLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Local speech-to-text with whisper.cpp. The model stays loaded in a whisper-server child process
 * bound to 127.0.0.1 only; each utterance is posted as a WAV file to /inference.
 */
class WhisperStt(private val context: Context, scope: CoroutineScope) {
    private val proc = NativeProcess(context, "STT", "whisperserver", scope)
    private val mutex = Mutex()
    private var modelPath: String? = null
    @Volatile var ready = false; private set

    fun available() = proc.available()

    suspend fun start(model: File): Boolean = mutex.withLock {
        if (ready && modelPath == model.path && proc.running) return true
        ready = false
        proc.start(
            listOf(
                "-m", model.path, "--host", "127.0.0.1", "--port", PORT.toString(),
                "-t", DeviceProbe.bigCores().coerceAtMost(4).toString(), "-nt", "-l", "auto",
            )
        )
        modelPath = model.path
        ready = NativeProcess.waitHealthy("http://127.0.0.1:$PORT/health", 60_000) { proc.running }
        // older whisper-server builds have no /health: fall back to the index page
        if (!ready) ready = NativeProcess.waitHealthy("http://127.0.0.1:$PORT/", 5_000) { proc.running }
        TLog.i(TAG, "whisper-server ready=$ready")
        ready
    }

    fun stop() { proc.stop(); ready = false }

    /** Transcribes 16 kHz mono PCM16. [language] "de", "en" or "auto". */
    suspend fun transcribe(pcm: ShortArray, language: String): String = withContext(Dispatchers.IO) {
        check(ready) { "speech recognition not ready" }
        val wav = toWav(pcm)
        val boundary = "----trinity${System.nanoTime()}"
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            fun field(name: String, value: String) {
                out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            }
            field("response_format", "json")
            field("temperature", "0.0")
            field("language", language)
            out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"u.wav\"\r\nContent-Type: audio/wav\r\n\r\n")
            out.write(wav)
            out.writeBytes("\r\n--$boundary--\r\n")
        }
        val c = URL("http://127.0.0.1:$PORT/inference").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 3000; c.readTimeout = 60_000
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code == 200) c.inputStream else c.errorStream).bufferedReader().readText()
        c.disconnect()
        check(code == 200) { "whisper-server HTTP $code: ${text.take(200)}" }
        cleanup(JSONObject(text).optString("text"))
    }

    companion object {
        const val PORT = 18081
        private const val TAG = "STT"

        /** Removes whisper's non-speech annotations like [Musik] or (laughs). */
        fun cleanup(s: String): String = s.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\*[^*]*\\*"), " ")
            .replace(Regex("\\s+"), " ").trim()

        fun toWav(pcm: ShortArray): ByteArray {
            val dataLen = pcm.size * 2
            val b = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt(36 + dataLen); b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
            b.putInt(SAMPLE_RATE); b.putInt(SAMPLE_RATE * 2); b.putShort(2); b.putShort(16)
            b.put("data".toByteArray()); b.putInt(dataLen)
            for (s in pcm) b.putShort(s)
            return b.array()
        }
    }
}
