package dev.trinity.intelligence

import android.content.Context
import dev.trinity.core.DeviceProbe
import dev.trinity.core.NativeProcess
import dev.trinity.core.TLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The local llama.cpp runtime: a llama-server child process with the GGUF model loaded, bound to
 * 127.0.0.1 so it is never reachable from the network directly (spec §15). Other devices reach it
 * only through the authenticated, encrypted cluster link; external apps through the API gateway.
 *
 * With [rpc] workers (combined compute) the model's layers are offloaded to the RPC workers of all
 * phones, split by their free memory; this process then only coordinates the computation.
 */
class LlamaRuntime(private val context: Context, scope: CoroutineScope) {
    private val proc = NativeProcess(context, "LLM", "llamaserver", scope)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    data class State(
        val modelId: String = "", val ready: Boolean = false, val loading: Boolean = false, val error: String? = null,
        /** RPC workers ("host:port") the model is split across; empty = this phone alone. */
        val rpc: List<String> = emptyList(),
        val cacheProfile: String = "default",
    )

    val baseUrl = "http://127.0.0.1:$PORT/v1"

    fun available() = proc.available()
    val running get() = proc.running

    // Keep rpcPeers advertised until the old process has really released its workers.
    internal fun invalidate() { _state.update { it.copy(ready = false, loading = false) } }

    /**
     * [remoteLayers]: with [rpc] workers, how many of the model's layers go to them; the rest stay on
     * this phone's CPU, read straight from the memory-mapped model file. File-backed pages can be
     * dropped and re-read under memory pressure, so the coordinator is not killed for its share
     * (0.3.25: a local RPC worker held ~900 MB of anonymous memory and lmkd killed Trinity on 3.6 GB
     * phones). 0 = all layers to the workers.
     */
    internal suspend fun start(
        modelId: String,
        model: File,
        rpc: List<String> = emptyList(),
        remoteLayers: Int = 0,
        cacheProfile: KvCacheProfile = KvCacheProfile.DEFAULT,
        disableReasoning: Boolean = false,
        publish: (() -> Unit) -> Boolean,
    ): Boolean = mutex.withLock {
        val profile = if (rpc.isEmpty()) cacheProfile else KvCacheProfile.DEFAULT
        if (!publish { _state.value = State(modelId, loading = true, rpc = rpc, cacheProfile = profile.id) }) return false
        var accepted = false
        var error: String? = null
        try {
            val threads = DeviceProbe.bigCores().coerceIn(2, 6)
            val args = mutableListOf(
                "-m", model.path, "--host", "127.0.0.1", "--port", PORT.toString(),
                "-c", (if (rpc.isEmpty()) 4096 else 2048).toString(), "-t", threads.toString(), "-np", "1",
                "--alias", modelId, "--no-webui", "--jinja",
            )
            if (rpc.isNotEmpty()) args += listOf("--rpc", rpc.joinToString(","), "-ngl", (if (remoteLayers > 0) remoteLayers else 99).toString())
            args += profile.args(DeviceProbe.cpuVariant, split = rpc.isNotEmpty())
            if (disableReasoning) args += listOf("--reasoning", "off")
            currentCoroutineContext().ensureActive()
            proc.start(args) { line ->
                KV_BUFFER.find(line)?.groupValues?.getOrNull(1)?.let { mb ->
                    TLog.i(TAG, "KV buffer: $mb MiB (profile ${profile.id})")
                }
            }
            // Split models first stream their layers to the other phones over Wi-Fi.
            val ok = NativeProcess.waitHealthy("http://127.0.0.1:$PORT/health", if (rpc.isEmpty()) 180_000 else 600_000) { proc.running }
            currentCoroutineContext().ensureActive()
            if (ok && proc.running) accepted = publish { _state.value = State(modelId, ready = true, rpc = rpc, cacheProfile = profile.id) }
            else error = proc.lastLines.takeLast(2).joinToString(" | ").ifEmpty { "llama-server did not start" }
            TLog.i(TAG, "llama-server ready=$accepted model=$modelId threads=$threads" + if (rpc.isEmpty()) "" else " split across ${rpc.joinToString()} ($remoteLayers layers remote, rest local)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "llama-server could not start"
            TLog.w(TAG, "llama-server start failed", e)
        } finally {
            if (!accepted) stopProcess()
        }
        error?.let { message -> publish { _state.value = State(modelId, error = message) } }
        accepted
    }

    /**
     * Measures generation speed of the loaded model with a fixed prompt (tokens/s from llama-server's
     * own timings); 0 if it fails. Used by compute mode "auto" to pick single vs combined.
     */
    fun benchmark(tokens: Int = 40): Float = runCatching {
        val body = org.json.JSONObject()
            .put("messages", org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("content", "Write three sentences about the mountains in Austria.")))
            .put("max_tokens", tokens).put("temperature", 0)
        val c = java.net.URL("$baseUrl/chat/completions").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 300_000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        org.json.JSONObject(text).optJSONObject("timings")?.optDouble("predicted_per_second", 0.0)?.toFloat() ?: 0f
    }.onFailure { TLog.w(TAG, "benchmark failed: ${it.message}") }.getOrDefault(0f)

    internal suspend fun stop() = mutex.withLock { stopProcess() }

    private suspend fun stopProcess() = withContext(NonCancellable + Dispatchers.IO) {
        try {
            proc.stop(waitForExit = true)
        } catch (e: Exception) {
            _state.update { it.copy(ready = false, loading = false, error = e.message ?: "llama-server did not stop") }
            throw e
        }
        _state.value = State()
    }

    companion object {
        const val PORT = 18080
        private val KV_BUFFER = Regex("""KV buffer size\s*=\s*(\d+(?:\.\d+)?) MiB""")
        private const val TAG = "LLM"
    }
}
