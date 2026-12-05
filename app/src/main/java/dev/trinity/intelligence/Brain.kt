package dev.trinity.intelligence

import dev.trinity.cluster.ClusterNode
import dev.trinity.cluster.Turn
import dev.trinity.core.ConfigStore
import dev.trinity.core.Role
import dev.trinity.core.SecretBox
import dev.trinity.core.TLog
import dev.trinity.memory.ConversationStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Trinity Intelligence Engine: builds the prompt from the shared identity and shared conversation,
 * then gets the answer from the best source - this device's llama.cpp, the cluster (another phone's
 * llama.cpp, load-balanced and re-dispatched on failure) or a user-configured OpenAI-compatible
 * endpoint. Paid cloud endpoints are only used if the user configured them explicitly.
 */
class Brain(
    private val store: ConfigStore,
    private val conversation: ConversationStore,
    private val cluster: ClusterNode,
    private val llama: LlamaRuntime,
    private val effectiveRoles: () -> Set<Role>,
    private val ensureLocalModel: suspend () -> Boolean,
) {
    val active = AtomicInteger(0)
    @Volatile var lastTokensPerSecond = 0f; private set
    @Volatile var lastSource = ""; private set

    fun systemPrompt(): String {
        val c = store.current
        val s = c.system
        val lang = if (s.language == "en") "English" else "German"
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", if (s.language == "en") Locale.ENGLISH else Locale.GERMAN).format(Date())
        return s.personality.replace("{name}", s.assistantName) +
            "\nYour name is ${s.assistantName}. Default language: $lang." +
            "\nCurrent local date and time: $now." +
            "\nThe user is talking to you through the device \"${c.deviceName}\"" + (if (c.room.isNotBlank()) " in the room \"${c.room}\"." else ".") +
            "\nYou cannot control smart-home devices yet; say so honestly if asked."
    }

    fun buildMessages(userText: String): List<ChatMessage> {
        val msgs = mutableListOf(ChatMessage("system", systemPrompt()))
        if (store.current.system.memoryEnabled) {
            conversation.recent(12).forEach { msgs += ChatMessage(if (it.role == "assistant") "assistant" else "user", it.text) }
        }
        msgs += ChatMessage("user", userText)
        return msgs
    }

    /** Local inference used both for own requests and for requests the cluster routes to this device. */
    suspend fun serveLocal(messages: List<ChatMessage>, maxTokens: Int, onDelta: suspend (String) -> Unit): ChatResult {
        check(llama.state.value.ready) { "local model not loaded" }
        active.incrementAndGet()
        try {
            val r = ChatClient.stream(llama.baseUrl, llama.state.value.modelId, messages, null, maxTokens, 0.7f, onDelta)
            if (r.tokensPerSecond > 0) lastTokensPerSecond = r.tokensPerSecond
            return r
        } finally { active.decrementAndGet() }
    }

    /**
     * Answers [userText]; [onDelta] receives streamed text, [onReset] is called when the cluster moved
     * the request to another node and the text so far is void. Returns the final answer.
     */
    suspend fun answer(userText: String, onDelta: suspend (String) -> Unit, onReset: suspend () -> Unit): String {
        val c = store.current
        val messages = buildMessages(userText)
        val maxTokens = 220
        val roles = effectiveRoles()
        val text: String = when {
            c.inference == "external" && c.externalBaseUrl.isNotBlank() -> {
                lastSource = "external"
                ChatClient.stream(c.externalBaseUrl, c.externalModel, messages, SecretBox.openString(c.externalApiKeyEnc), maxTokens, 0.7f, onDelta).text
            }
            c.inference != "cluster" && Role.INFERENCE_WORKER in roles && llama.state.value.ready -> {
                lastSource = "local"
                serveLocal(messages, maxTokens, onDelta).text
            }
            cluster.canUseCluster && (cluster.otherInferenceOnline() || llama.state.value.ready) -> {
                lastSource = "cluster"
                val sb = StringBuilder()
                val done = cluster.chat(messages, maxTokens, { d -> sb.append(d); onDelta(d) }, { _ -> sb.clear(); onReset() })
                if (done.error != null) {
                    TLog.w("Brain", "cluster answer failed: ${done.error}")
                    if (sb.isEmpty() && ensureLocalModel()) { lastSource = "local-fallback"; serveLocal(messages, maxTokens, onDelta).text }
                    else error(done.error)
                } else {
                    if (done.tokensPerSecond > 0) lastTokensPerSecond = done.tokensPerSecond
                    sb.toString()
                }
            }
            else -> {
                // standalone: nobody else can answer, so load the local model even on battery
                if (!ensureLocalModel()) error("No model available. Download a model or connect to your Trinity system.")
                lastSource = "local"
                serveLocal(messages, maxTokens, onDelta).text
            }
        }
        val now = System.currentTimeMillis()
        if (c.system.memoryEnabled) {
            cluster.appendTurns(
                listOf(
                    Turn(UUID.randomUUID().toString(), "user", userText, c.deviceId, c.deviceName, now),
                    Turn(UUID.randomUUID().toString(), "assistant", text.trim(), c.deviceId, c.deviceName, now + 1),
                )
            )
        }
        return text
    }
}
