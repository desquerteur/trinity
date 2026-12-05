package dev.trinity.intelligence

import android.content.Context
import dev.trinity.core.DeviceProbe
import dev.trinity.core.NativeProcess
import dev.trinity.core.TLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The local llama.cpp runtime: a llama-server child process with the GGUF model loaded, bound to
 * 127.0.0.1 so it is never reachable from the network directly (spec §15). Other devices reach it
 * only through the authenticated, encrypted cluster link; external apps through the API gateway.
 */
class LlamaRuntime(private val context: Context, scope: CoroutineScope) {
    private val proc = NativeProcess(context, "LLM", "llamaserver", scope)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    data class State(val modelId: String = "", val ready: Boolean = false, val loading: Boolean = false, val error: String? = null)

    val baseUrl = "http://127.0.0.1:$PORT/v1"

    fun available() = proc.available()

    suspend fun start(modelId: String, model: File, contextSize: Int = 4096): Boolean = mutex.withLock {
        val s = _state.value
        if (s.ready && s.modelId == modelId && proc.running) return true
        _state.value = State(modelId, ready = false, loading = true)
        val threads = DeviceProbe.bigCores().coerceIn(2, 6)
        val args = mutableListOf(
            "-m", model.path, "--host", "127.0.0.1", "--port", PORT.toString(),
            "-c", contextSize.toString(), "-t", threads.toString(), "-np", "1",
            "--alias", modelId, "--no-webui", "--jinja",
        )
        if (DeviceProbe.cpuVariant != "v8") args += listOf("-fa", "on")
        proc.start(args)
        val ok = NativeProcess.waitHealthy("http://127.0.0.1:$PORT/health", 180_000) { proc.running }
        _state.value = if (ok) State(modelId, ready = true) else State(modelId, error = proc.lastLines.takeLast(2).joinToString(" | ").ifEmpty { "llama-server did not start" })
        TLog.i(TAG, "llama-server ready=$ok model=$modelId threads=$threads")
        ok
    }

    suspend fun stop() = mutex.withLock {
        proc.stop()
        _state.value = State()
    }

    companion object {
        const val PORT = 18080
        private const val TAG = "LLM"
    }
}
