package dev.trinity.intelligence

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedReader
import java.io.IOException

/**
 * Consume SSE without Android dependencies. Local llama streams must positively complete; EOF
 * alone can mean a shared-compute worker vanished. External endpoints retain legacy EOF tolerance.
 * No retry/replay is performed here: the callback may already have spoken partial output.
 */
internal suspend fun readChatStream(
    reader: BufferedReader,
    requireTerminal: Boolean,
    onChunk: suspend (JsonObject) -> Unit,
) {
    var terminal = false
    var eventType = ""
    val dataLines = mutableListOf<String>()

    suspend fun dispatch(): Boolean {
        val type = eventType
        eventType = ""
        val data = dataLines.joinToString("\n")
        val hasData = dataLines.isNotEmpty()
        dataLines.clear()
        // Never echo a provider's payload: errors can contain prompts or endpoint credentials.
        if (type == "error") throw IOException("LLM stream reported an error event")
        if (!hasData) return false
        if (data.trim() == "[DONE]") {
            terminal = true
            return true
        }
        val obj = try {
            Json.parseToJsonElement(data) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (obj == null) {
            if (requireTerminal) throw IOException("LLM stream contained malformed data")
            return false
        }
        if (obj["error"]?.let { it != JsonNull } == true) {
            throw IOException("LLM stream reported an error")
        }
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val reason = choice?.get("finish_reason") as? JsonPrimitive
        if (reason != null && reason != JsonNull && reason.isString && reason.content.isNotBlank()) {
            terminal = true
        }
        // Keep reading after finish_reason for llama timings/usage and possible error events.
        onChunk(obj)
        return false
    }

    while (true) {
        currentCoroutineContext().ensureActive()
        val line = reader.readLine()
        currentCoroutineContext().ensureActive()
        if (line == null) {
            // Some compatible servers omit the final blank line; a full terminal JSON record
            // is still positive completion. A truncated/malformed record fails in strict mode.
            dispatch()
            break
        }
        if (line.isEmpty()) {
            if (dispatch()) break
            continue
        }
        if (line.startsWith(":")) continue
        val field = line.substringBefore(':')
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (field) {
            "event" -> eventType = value
            "data" -> {
                dataLines += value
                // Preserve the original per-line parser for user-configured endpoints, some
                // of which omit SSE event separators. Strict local streams use full frames.
                if (!requireTerminal && dispatch()) break
            }
        }
    }
    currentCoroutineContext().ensureActive()
    if (requireTerminal && !terminal) throw IOException("LLM stream ended before completion")
}
