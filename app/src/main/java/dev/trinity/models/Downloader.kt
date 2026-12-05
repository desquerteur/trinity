package dev.trinity.models

import android.content.Context
import dev.trinity.core.NetState
import dev.trinity.core.TLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class DownloadState(
    val id: String,
    val bytes: Long,
    val total: Long,
    val phase: String, // waiting | downloading | verifying | extracting | done | error
    val error: String? = null,
    /** Attempt number; downloads retry on their own with backoff and when the network returns. */
    val attempt: Int = 0,
) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Resumable downloads with SHA-256 verification and tar.bz2 extraction for voices.
 * Never hangs silently: without internet a download waits in phase "waiting" and starts the moment
 * the network is back; failures retry with backoff (5 s … 5 min) and keep the partial file, so the
 * next attempt resumes with an HTTP Range request. Models imported on another phone
 * (`trinity-peer://file`) are copied from that phone over the LAN.
 */
class Downloader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val net: StateFlow<NetState>? = null,
    /** base URLs ("http://ip:47800") of other online members, for LAN copies. */
    private val peerBases: () -> List<String> = { emptyList() },
) {
    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states
    private val jobs = mutableMapOf<String, Job>()
    private val specs = mutableMapOf<String, ModelSpec>()

    @Synchronized
    fun ensure(spec: ModelSpec): Job? {
        if (ModelCatalog.isInstalled(context, spec)) {
            set(DownloadState(spec.id, spec.sizeBytes, spec.sizeBytes, "done"))
            return null
        }
        jobs[spec.id]?.takeIf { it.isActive }?.let { return it }
        specs[spec.id] = spec
        val job = scope.launch(Dispatchers.IO) { runWithRetry(spec) }
        jobs[spec.id] = job
        return job
    }

    /** "Retry" button / network back: restarts every download that is not done, at once. */
    @Synchronized
    fun retryAll() {
        for ((id, s) in _states.value) if (s.phase == "error" || s.phase == "waiting") {
            jobs[id]?.cancel()
            jobs.remove(id)
            specs[id]?.let { ensure(it) }
        }
    }

    private suspend fun runWithRetry(spec: ModelSpec) {
        var attempt = 0
        while (scope.isActive) {
            attempt++
            try {
                download(spec, attempt)
                set(DownloadState(spec.id, spec.sizeBytes, spec.sizeBytes, "done"))
                TLog.i(TAG, "${spec.id} ready")
                return
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                val msg = friendly(t)
                val permanent = t is ChecksumException
                TLog.w(TAG, "${spec.id} attempt $attempt failed: $msg")
                val have = File(ModelCatalog.dir(context), spec.fileName + ".part").length()
                set(DownloadState(spec.id, have, spec.sizeBytes, "error", msg + if (permanent) "" else " – retrying automatically", attempt))
                if (permanent && attempt >= 2) return
                val wait = (5_000L shl (attempt - 1).coerceAtMost(6)).coerceAtMost(300_000L)
                // wake early when the network comes back
                val f = net
                if (f != null && !f.value.internet && spec.peerFile == null && !peers(spec)) {
                    // offline: skip the backoff and go again as soon as the network is back
                    set(DownloadState(spec.id, have, spec.sizeBytes, "waiting", "$msg – waiting for the network", attempt))
                    f.first { it.internet }
                } else withTimeoutOrNull(wait) { delay(wait) }
            }
        }
    }

    private suspend fun awaitInternet(spec: ModelSpec, attempt: Int) {
        val f = net ?: return
        if (f.value.internet) return
        set(DownloadState(spec.id, 0, spec.sizeBytes, "waiting", "No internet connection – waiting for the network", attempt))
        TLog.i(TAG, "${spec.id}: waiting for internet")
        f.first { it.internet }
    }

    suspend fun await(spec: ModelSpec): Boolean {
        ensure(spec)?.join()
        return ModelCatalog.isInstalled(context, spec)
    }

    fun delete(spec: ModelSpec) {
        synchronized(this) { jobs.remove(spec.id)?.cancel() }
        val p = ModelCatalog.localPath(context, spec)
        p.deleteRecursively(); File(p.path + ".verified").delete(); File(ModelCatalog.dir(context), spec.fileName + ".part").delete()
        _states.update { it - spec.id }
    }

    /** Copies a model file chosen by the user (app file picker or web upload) into the model folder. */
    fun importFile(spec: ModelSpec, input: java.io.InputStream, onProgress: (Long) -> Unit = {}): File {
        val target = ModelCatalog.localPath(context, spec)
        val part = File(target.path + ".import")
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        FileOutputStream(part).use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val r = input.read(buf); if (r < 0) break
                out.write(buf, 0, r); md.update(buf, 0, r); n += r
                if (n % (8 shl 20) < (1 shl 16)) onProgress(n)
            }
        }
        target.delete()
        check(part.renameTo(target)) { "rename failed" }
        File(target.path + ".verified").writeText(md.digest().joinToString("") { "%02x".format(it) })
        set(DownloadState(spec.id, n, n, "done"))
        return target
    }

    private fun set(s: DownloadState) = _states.update { it + (s.id to s) }

    private class ChecksumException(msg: String) : Exception(msg)

    private fun friendly(t: Throwable): String = when (t) {
        is java.net.UnknownHostException -> "No internet (cannot resolve ${t.message ?: "host"})"
        is java.net.SocketTimeoutException -> "Connection timed out"
        is java.net.ConnectException -> "Cannot connect (${t.message ?: ""})"
        is javax.net.ssl.SSLException -> "Secure connection failed (${t.message ?: ""}) – check date/time"
        else -> t.message ?: t.javaClass.simpleName
    }

    private fun peers(spec: ModelSpec) = peerSources(spec).isNotEmpty()

    /** LAN URLs of this model on the other members (they answer 404 until they have it complete). */
    private fun peerSources(spec: ModelSpec): List<String> {
        if (spec.archive) return emptyList() // voices are extracted folders; small, fetched from the internet
        val f = spec.peerFile ?: spec.fileName
        return peerBases().map { "${it.trimEnd('/')}/models/file/${java.net.URLEncoder.encode(f, "UTF-8")}" }
    }

    /**
     * Model sharing: try the other phones first (one phone downloads from the internet, the rest
     * copy it over Wi-Fi with the same SHA-256 check), then the internet URL.
     */
    private fun sources(spec: ModelSpec): List<String> {
        val peers = peerSources(spec)
        if (spec.peerFile != null) return peers.ifEmpty { throw IllegalStateException("No other Trinity device online that has this model") }
        return peers + spec.url
    }

    private suspend fun download(spec: ModelSpec, attempt: Int) = withContext(Dispatchers.IO) {
        var lastErr: Throwable? = null
        val peerSet = peerSources(spec).toSet()
        for (src in sources(spec)) {
            val peer = src in peerSet
            try {
                if (!peer) {
                    // with peers online, don't block on the internet: retry soon, a peer may finish first
                    if (peers(spec) && net?.value?.internet == false) error("No internet and no Trinity phone has this model yet")
                    awaitInternet(spec, attempt)
                }
                downloadFrom(spec, src, attempt)
                if (peer) TLog.i(TAG, "${spec.id} copied from a Trinity peer over the LAN")
                return@withContext
            } catch (t: CancellationException) { throw t } catch (t: ChecksumException) {
                if (!peer) throw t
                lastErr = t // a bad peer copy: try the next source
            } catch (t: Throwable) { lastErr = t }
        }
        throw lastErr ?: IllegalStateException("no source")
    }

    private suspend fun downloadFrom(spec: ModelSpec, src: String, attempt: Int) = withContext(Dispatchers.IO) {
        val dir = ModelCatalog.dir(context)
        val target = ModelCatalog.localPath(context, spec)
        val part = File(dir, spec.fileName + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (spec.sizeBytes > 0 && have > spec.sizeBytes) { part.delete(); have = 0 }
        var total = spec.sizeBytes
        var url = URL(src)
        var conn: HttpURLConnection
        var redirects = 0
        var complete = false
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = if ("/models/file/" in src) 3000 else 15000 // LAN peers answer fast or not at all
            conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "Trinity-Android")
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 8) {
                url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue
            }
            if (code == 416) { complete = true; break }
            if (code != 200 && code != 206) { conn.disconnect(); error("HTTP $code from ${url.host}") }
            if (code == 200) have = 0
            if (total <= 0) {
                val len = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                val range = conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                total = range ?: if (len > 0) have + len else 0
            }
            break
        }
        if (!complete) {
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(have); raf.seek(have)
                BufferedInputStream(conn.inputStream, 1 shl 16).use { input ->
                    val buf = ByteArray(1 shl 16)
                    var lastEmit = 0L
                    while (isActive) {
                        val n = input.read(buf)
                        if (n < 0) break
                        raf.write(buf, 0, n)
                        have += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 300) {
                            lastEmit = now
                            set(DownloadState(spec.id, have, total, "downloading", attempt = attempt))
                        }
                    }
                }
            }
        }
        conn.disconnect()
        if (total > 0 && part.length() != total) error("Incomplete download (${part.length()} of $total bytes)")
        set(DownloadState(spec.id, have, total, "verifying", attempt = attempt))
        val digest = sha256(part)
        if (spec.sha256.isNotBlank() && !digest.equals(spec.sha256, ignoreCase = true)) {
            part.delete()
            throw ChecksumException("Checksum mismatch for ${spec.id}")
        }
        if (spec.archive) {
            set(DownloadState(spec.id, have, total, "extracting", attempt = attempt))
            // Extract into a staging folder and move it into place only when complete: otherwise the
            // runtime sees the .onnx while it is still being written and fails to load it (0.3.x, A51).
            val staging = File(dir, ".extract-${spec.id}")
            staging.deleteRecursively()
            extractTarBz2(part, staging)
            staging.listFiles()?.forEach { top ->
                val dest = File(dir, top.name)
                dest.deleteRecursively()
                check(top.renameTo(dest)) { "move of ${top.name} failed" }
            }
            staging.deleteRecursively()
            part.delete()
            // keep espeak-ng-data: sherpa-onnx's Piper frontend requires it (crashes natively without it)
        } else {
            target.delete()
            check(part.renameTo(target)) { "rename failed" }
            File(target.path + ".verified").writeText(digest)
        }
    }

    companion object {
        private const val TAG = "Download"

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun extractTarBz2(archive: File, dest: File) {
            val root = dest.canonicalFile
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(archive.inputStream(), 1 shl 16))).use { tar ->
                while (true) {
                    val e = tar.nextEntry ?: break
                    val out = File(root, e.name).canonicalFile
                    require(out.path.startsWith(root.path)) { "Bad archive entry ${e.name}" }
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { tar.copyTo(it) }
                }
            }
        }
    }
}
