package dev.trinity.models

import android.content.Context
import dev.trinity.core.TLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val phase: String, // downloading | verifying | extracting | done | error
    val error: String? = null,
) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/** Resumable HTTPS downloads with SHA-256 verification and tar.bz2 extraction for voices. */
class Downloader(private val context: Context, private val scope: CoroutineScope) {
    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states
    private val jobs = mutableMapOf<String, Job>()

    @Synchronized
    fun ensure(spec: ModelSpec): Job? {
        if (ModelCatalog.isInstalled(context, spec)) {
            set(DownloadState(spec.id, spec.sizeBytes, spec.sizeBytes, "done"))
            return null
        }
        jobs[spec.id]?.takeIf { it.isActive }?.let { return it }
        val job = scope.launch(Dispatchers.IO) {
            try {
                download(spec)
                set(DownloadState(spec.id, spec.sizeBytes, spec.sizeBytes, "done"))
                TLog.i(TAG, "${spec.id} ready")
            } catch (t: Throwable) {
                TLog.e(TAG, "${spec.id} failed", t)
                set(DownloadState(spec.id, 0, spec.sizeBytes, "error", t.message ?: t.javaClass.simpleName))
            }
        }
        jobs[spec.id] = job
        return job
    }

    suspend fun await(spec: ModelSpec): Boolean {
        ensure(spec)?.join()
        return ModelCatalog.isInstalled(context, spec)
    }

    fun delete(spec: ModelSpec) {
        val p = ModelCatalog.localPath(context, spec)
        p.deleteRecursively(); File(p.path + ".verified").delete(); File(p.path + ".part").delete()
        _states.update { it - spec.id }
    }

    private fun set(s: DownloadState) = _states.update { it + (s.id to s) }

    private suspend fun download(spec: ModelSpec) = withContext(Dispatchers.IO) {
        val dir = ModelCatalog.dir(context)
        val target = ModelCatalog.localPath(context, spec)
        val part = File(dir, spec.url.substringAfterLast('/') + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (have > spec.sizeBytes) { part.delete(); have = 0 }
        var url = URL(spec.url)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "Trinity-Android")
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 8) {
                url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue
            }
            if (code == 416) { have = spec.sizeBytes; break }
            if (code != 200 && code != 206) error("HTTP $code for ${spec.url}")
            if (code == 200) have = 0
            break
        }
        if (have < spec.sizeBytes) {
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
                            set(DownloadState(spec.id, have, spec.sizeBytes, "downloading"))
                        }
                    }
                }
            }
        }
        conn.disconnect()
        if (part.length() != spec.sizeBytes) error("Incomplete download (${part.length()} of ${spec.sizeBytes} bytes)")
        set(DownloadState(spec.id, have, spec.sizeBytes, "verifying"))
        val digest = sha256(part)
        if (!digest.equals(spec.sha256, ignoreCase = true)) {
            part.delete()
            error("Checksum mismatch for ${spec.id}")
        }
        if (spec.archive) {
            set(DownloadState(spec.id, have, spec.sizeBytes, "extracting"))
            extractTarBz2(part, dir)
            part.delete()
            // espeak-ng-data in the package is not used (piper-phonemize embeds its own data)
            File(target, "espeak-ng-data").deleteRecursively()
        } else {
            target.delete()
            check(part.renameTo(target)) { "rename failed" }
            File(target.path + ".verified").writeText(spec.sha256)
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
