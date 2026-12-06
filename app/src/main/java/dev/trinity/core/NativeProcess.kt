package dev.trinity.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Runs one of the bundled native servers (llama-server, whisper-server, ggml-rpc-server) as a
 * child process. The binaries are packaged as lib<name>_<variant>.so so Android extracts them to
 * nativeLibraryDir, the only place an app may execute files from (approach from DistAI).
 */
class NativeProcess(
    private val context: Context,
    private val tag: String,
    private val binaryBase: String,
    private val scope: CoroutineScope,
) {
    @Volatile private var process: Process? = null
    private var logJob: Job? = null
    @Volatile var lastLines: List<String> = emptyList(); private set

    fun binary(): File {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val preferred = File(dir, "lib${binaryBase}_${DeviceProbe.cpuVariant}.so")
        return if (preferred.exists()) preferred else File(dir, "lib${binaryBase}_v8.so")
    }

    fun available() = binary().exists()

    val running: Boolean get() = process?.isAlive == true

    @Synchronized
    fun start(args: List<String>, onLine: (String) -> Unit = {}) {
        stop()
        val bin = binary()
        require(bin.exists()) { "Native binary missing: ${bin.name}" }
        val cmd = listOf(bin.absolutePath) + args
        TLog.i(tag, "start ${bin.name} ${args.joinToString(" ").take(300)}")
        val p = ProcessBuilder(cmd)
            .directory(context.filesDir)
            .redirectErrorStream(true)
            .start()
        lastLines = emptyList()
        process = p
        logJob = scope.launch(Dispatchers.IO) {
            val ring = ArrayDeque<String>()
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    ring.addLast(line); while (ring.size > 40) ring.removeFirst()
                    if (process === p) lastLines = ring.toList()
                    onLine(line)
                }
            }
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            TLog.w(tag, "process exited with code $code; last: ${ring.takeLast(3).joinToString(" | ").take(400)}")
        }
    }

    @Synchronized
    fun stop(waitForExit: Boolean = false) {
        process?.let {
            TLog.i(tag, "stop")
            it.destroy()
            val unit = java.util.concurrent.TimeUnit.SECONDS
            if (waitForExit) {
                if (!it.waitFor(3, unit)) it.destroyForcibly()
                // Do not discard the handle (or allow another llama-server spawn) while it lives.
                check(it.waitFor(3, unit)) { "$tag process did not exit" }
            } else runCatching { if (!it.waitFor(3, unit)) it.destroyForcibly() }
        }
        process = null
        logJob?.cancel()
        logJob = null
    }

    companion object {
        /** Polls an HTTP health endpoint until it returns 200 or the timeout/process death. */
        suspend fun waitHealthy(url: String, timeoutMs: Long, alive: () -> Boolean): Boolean {
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end && alive()) {
                currentCoroutineContext().ensureActive()
                val ok = runCatching {
                    val c = URL(url).openConnection() as HttpURLConnection
                    try {
                        c.connectTimeout = 1000; c.readTimeout = 2000
                        c.responseCode == 200
                    } finally {
                        c.disconnect()
                    }
                }.getOrDefault(false)
                currentCoroutineContext().ensureActive()
                if (ok) return true
                delay(500)
            }
            return false
        }
    }
}
