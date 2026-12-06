package dev.trinity.intelligence

import dev.trinity.core.TLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class ChatMessage(val role: String, val content: String)

data class ChatResult(val text: String, val tokens: Int, val tokensPerSecond: Float)

/**
 * Minimal OpenAI-compatible chat client with SSE streaming. Used for the local llama-server and
 * for user-configured endpoints (Ollama, LM Studio, external llama.cpp, cloud providers).
 */
object ChatClient {
    /** Non-streaming completion with OpenAI tools; returns the assistant message object. */
    suspend fun complete(
        baseUrl: String,
        model: String,
        messages: JSONArray,
        tools: JSONArray?,
        apiKey: String? = null,
        maxTokens: Int = 256,
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("max_tokens", maxTokens)
            put("temperature", 0.3)
            put("messages", messages)
            if (tools != null && tools.length() > 0) put("tools", tools)
        }
        val c = URL(baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 5000; c.readTimeout = 180_000
        c.setRequestProperty("Content-Type", "application/json")
        if (!apiKey.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $apiKey")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code == 200) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        if (code != 200) error("LLM HTTP $code ${text.take(200)}")
        JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
    }

    suspend fun stream(
        baseUrl: String,
        model: String,
        messages: List<ChatMessage>,
        apiKey: String? = null,
        maxTokens: Int = 256,
        temperature: Float = 0.7f,
        localLlama: Boolean = false,
        onDelta: suspend (String) -> Unit,
    ): ChatResult = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", temperature.toDouble())
            // llama.cpp defaults to true; state it explicitly for our own server only.
            if (localLlama) put("cache_prompt", true)
            put("messages", JSONArray().apply { messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) } })
        }
        val c = URL(baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 5000; c.readTimeout = 120_000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "text/event-stream")
        if (!apiKey.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $apiKey")
        val sb = StringBuilder()
        var tokens = 0
        var tps = 0f
        var timings: JSONObject? = null
        var firstDeltaNs = 0L
        val startNs = System.nanoTime()
        var streamStartNs = startNs
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) {
                val err = runCatching { c.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
                error("LLM HTTP $code ${err.take(200)}")
            }
            streamStartNs = System.nanoTime()
            c.inputStream.bufferedReader().use { r ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = r.readLine() ?: break
                    currentCoroutineContext().ensureActive()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val obj = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    obj.optJSONObject("timings")?.let {
                        timings = it
                        tps = it.optDouble("predicted_per_second", 0.0).toFloat()
                    }
                    val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    // org.json turns a JSON null into the string "null" (llama-server sends content:null in the first chunk)
                    val delta = choice.optJSONObject("delta")?.let { d -> if (d.isNull("content")) "" else d.optString("content", "") } ?: ""
                    if (delta.isNotEmpty()) {
                        if (firstDeltaNs == 0L && delta.isNotBlank()) firstDeltaNs = System.nanoTime()
                        tokens++
                        sb.append(delta)
                        onDelta(delta)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (localLlama) {
            val first = if (firstDeltaNs == 0L) -1 else (firstDeltaNs - startNs) / 1_000_000
            val prefill = timings?.optDouble("prompt_ms")
            val fresh = timings?.optInt("prompt_n", -1)
            val reused = timings?.optInt("cache_n", -1)
            TLog.i("LLM", "firstDeltaMs=$first prefillMs=$prefill freshPromptTokens=$fresh cachedPromptTokens=$reused")
        }
        if (tps == 0f && tokens > 0) tps = tokens / ((System.nanoTime() - streamStartNs) / 1e9f)
        ChatResult(sb.toString(), tokens, tps)
    }
}

/**
 * Splits streamed text into speakable pieces as soon as they are complete: sentences, and long
 * clauses at a comma (0.3.29: the first piece from 5 words, later ones from 9), so speech starts
 * while the model is still writing. A run of 22 words without any punctuation is cut at a space.
 */
class SentenceSplitter {
    private companion object {
        val abbreviations = setOf("dr", "prof", "bzw", "ca", "nr", "inkl", "etc", "mr", "mrs", "ms")
    }

    private val buf = StringBuilder()
    private var emitted = 0

    fun push(delta: String): List<String> {
        buf.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val idx = findBoundary(buf)
            if (idx < 0) break
            val s = buf.substring(0, idx + 1).trim()
            buf.delete(0, idx + 1)
            if (s.isNotBlank()) { out += s; emitted++ }
        }
        return out
    }

    fun flush(): String? = buf.toString().trim().also { buf.clear() }.ifBlank { null }

    /** Forget the text so far (the cluster moved the request to another node). */
    fun reset() { buf.clear(); emitted = 0 }

    private fun findBoundary(s: CharSequence): Int {
        var words = 0
        for (i in s.indices) {
            val ch = s[i]
            if (ch == '\n') return i
            if (ch == ' ' && i > 0 && s[i - 1] != ' ') {
                words++
                if (words >= 22) return i
            }
            if (ch == ',' && i + 1 < s.length && s[i + 1] == ' ') {
                // words before this comma: spaces counted so far + the word ending here
                if (words + 1 >= (if (emitted == 0) 5 else 9)) return i
            }
            if (ch == '.' || ch == '!' || ch == '?' || ch == ';' || ch == ':') {
                // need a following space to be sure the sentence ended (not "3.5" or "z.B.")
                if (i + 1 < s.length && s[i + 1] == ' ') {
                    if (ch == '.') {
                        val wordStart = s.lastIndexOf(' ', i - 1).let { if (it < 0) 0 else it + 1 }
                        val word = s.subSequence(wordStart, i)
                        // Keep initials, ordinals and common abbreviations in the same piece.
                        if (word.length <= 1 || word.all { it.isDigit() } || word.contains('.') ||
                            word.toString().lowercase() in abbreviations) continue
                    }
                    return i // short complete sentences start speaking without waiting for more text
                }
            }
        }
        return -1
    }

    private fun CharSequence.lastIndexOf(c: Char, from: Int): Int {
        var i = from
        while (i >= 0) { if (this[i] == c) return i; i-- }
        return -1
    }
}

/** Strips markdown that would be read aloud literally. */
fun speakable(s: String): String = s
    .replace(Regex("[*_`#>]+"), "")
    .replace(Regex("\\[(.*?)]\\(.*?\\)"), "$1")
    .replace(Regex("\\s+"), " ")
    .trim()
