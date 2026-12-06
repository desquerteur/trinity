package dev.trinity.intelligence

import android.content.Context
import dev.trinity.core.DeviceProbe
import dev.trinity.core.NativeProcess
import dev.trinity.core.TLog
import kotlinx.coroutines.CoroutineScope
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Combined compute: llama.cpp's ggml-rpc-server lends this phone's RAM and CPU to the one model the
 * coordinator runs. The coordinator's llama-server connects to every phone's worker (itself included)
 * with --rpc and splits the model's layers across them by free memory.
 *
 * The RPC protocol has no authentication, so the worker only runs while the system is set to
 * combined compute, and only on the home network.
 */
class RpcWorker(private val context: Context, scope: CoroutineScope) {
    private val proc = NativeProcess(context, "RPC", "rpcserver", scope)

    val running get() = proc.running

    fun available() = proc.available()

    @Synchronized
    fun ensureRunning() {
        if (proc.running) return
        val threads = DeviceProbe.bigCores().coerceIn(2, 6)
        proc.start(listOf("-H", "0.0.0.0", "-p", PORT.toString(), "-t", threads.toString()))
        TLog.i(TAG, "rpc worker started on :$PORT with $threads threads")
    }

    @Synchronized
    fun stop() {
        if (!proc.running) return
        proc.stop()
        TLog.i(TAG, "rpc worker stopped")
    }

    companion object {
        const val PORT = 47810
        private const val TAG = "RPC"

        /** True when an RPC worker accepts connections at [host]:[port]. */
        fun reachable(host: String, port: Int = PORT, timeoutMs: Int = 800): Boolean = runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        }.getOrDefault(false)
    }
}
