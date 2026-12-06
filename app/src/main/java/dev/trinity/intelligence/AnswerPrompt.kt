package dev.trinity.intelligence

import dev.trinity.cluster.Turn

/** Prompt layout for short spoken replies. This budget does not change stored/synced history. */
internal object AnswerPrompt {
    private const val MAX_HISTORY_PAIRS = 3
    private const val MAX_HISTORY_CHARS = 1_200

    fun messages(
        system: String,
        history: List<Turn>,
        question: String,
        localClock: String,
        researchContext: String? = null,
    ): List<ChatMessage> {
        val newestFirst = mutableListOf<Turn>()
        var remaining = MAX_HISTORY_CHARS
        var i = history.lastIndex
        while (i > 0 && newestFirst.size < 2 * MAX_HISTORY_PAIRS) {
            val answer = history[i]
            val user = history[i - 1]
            // Sync can deliver an incomplete or interleaved exchange. Don't feed orphaned turns
            // to chat templates or pair a question with a reply from a different device.
            if (user.role != "user" || answer.role != "assistant" || user.deviceId != answer.deviceId) {
                i--
                continue
            }
            val chars = user.text.length + answer.text.length
            if (chars > remaining) break // keep a suffix of the conversation, not unrelated old turns
            remaining -= chars
            newestFirst += answer
            newestFirst += user
            i -= 2
        }
        return buildList {
            // Search evidence stays in the system message; normal turns use only stable instructions.
            add(ChatMessage("system", system + (researchContext?.let { "\n\n$it" } ?: "")))
            newestFirst.asReversed().forEach { add(ChatMessage(it.role, it.text)) }
            // Put volatile time at the very end. Sharing the system/history prefix is how the
            // llama-server slot reuses KV; a changed clock near the front invalidates the rest.
            add(ChatMessage("user", "$question\n\nLocal date and time for this turn: $localClock."))
        }
    }
}
