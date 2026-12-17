package dev.trinity.intelligence

import dev.trinity.SetupGuide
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
    /** Enabled MCP servers as (id, url, token). */
    private val mcpServers: () -> List<Triple<String, String, String>> = { emptyList() },
) {
    private var toolCache: Pair<Long, List<McpTool>> = 0L to emptyList()
    private var toolCacheKey = ""

    /** Tools of all enabled MCP servers, cached for 5 minutes; unreachable servers are skipped. */
    suspend fun mcpTools(): List<McpTool> {
        val servers = mcpServers()
        if (servers.isEmpty()) return emptyList()
        val key = servers.joinToString { "${it.first}${it.second}" }
        if (key == toolCacheKey && System.currentTimeMillis() - toolCache.first < 300_000) return toolCache.second
        val all = servers.flatMap { (id, url, token) ->
            runCatching { McpClient.get(id, url, token).listTools() }
                .onFailure { TLog.w("Brain", "MCP server $url: ${it.message}"); McpClient.forget(id) }.getOrDefault(emptyList())
        }
        toolCache = System.currentTimeMillis() to all
        toolCacheKey = key
        return all
    }

    /**
     * Tool-using answer: lets the model call MCP tools (up to 4 rounds), then returns the final text.
     * Used when this device answers itself (local llama-server with --jinja, or an external endpoint).
     */
    private suspend fun answerWithTools(baseUrl: String, model: String, apiKey: String?, messages: List<ChatMessage>, tools: List<McpTool>, maxTokens: Int, onDelta: suspend (String) -> Unit): String {
        val servers = mcpServers()
        val serverIndex = servers.mapIndexed { i, s -> s.first to i }.toMap()
        val byName = tools.associateBy { McpClient.toolName(serverIndex[it.serverId] ?: 0, it.name) }
        val toolsJson = org.json.JSONArray().apply { tools.forEach { put(McpClient.toOpenAi(it, serverIndex[it.serverId] ?: 0)) } }
        val msgs = org.json.JSONArray().apply { messages.forEach { put(org.json.JSONObject().put("role", it.role).put("content", it.content)) } }
        repeat(4) { round ->
            val m = ChatClient.complete(baseUrl, model, msgs, if (round < 3) toolsJson else null, apiKey, maxTokens)
            val calls = m.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val text = m.optString("content").takeIf { it != "null" }.orEmpty()
                if (text.isNotEmpty()) onDelta(text)
                return text
            }
            msgs.put(org.json.JSONObject().put("role", "assistant").put("content", m.optString("content").takeIf { it != "null" }.orEmpty()).put("tool_calls", calls))
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val tool = byName[fn.getString("name")]
                val result = if (tool == null) "Unknown tool ${fn.getString("name")}" else runCatching {
                    val (_, url, token) = servers.first { it.first == tool.serverId }
                    val args = runCatching { org.json.JSONObject(fn.optString("arguments").ifBlank { "{}" }) }.getOrDefault(org.json.JSONObject())
                    TLog.i("Brain", "MCP tool ${tool.name}")
                    McpClient.get(tool.serverId, url, token).callTool(tool.name, args)
                }.getOrElse { "Tool failed: ${it.message}" }
                msgs.put(org.json.JSONObject().put("role", "tool").put("tool_call_id", call.optString("id")).put("content", result.take(4000)))
            }
        }
        return ""
    }

    val active = AtomicInteger(0)
    @Volatile var lastTokensPerSecond = 0f; private set
    @Volatile var lastSource = ""; private set
    /** Web sources behind the last answer (empty if none were used). */
    @Volatile var lastSources: List<WebResearch.Source> = emptyList(); private set
    /** Requests this device answers itself, without the LLM (timers, alarms, reminders); null = not one of them. */
    @Volatile var localCommand: ((String) -> String?)? = null
    /** Settings by voice (0.3.22): answers the request after applying it, or null if it is not one. */
    @Volatile var settingsCommand: (suspend (String) -> String?)? = null

    /**
     * Short deterministic completion (temperature 0) for helper prompts such as mapping a sentence to a
     * setting: this phone's model if loaded, else the cluster; null if no model answers.
     */
    suspend fun quick(messages: List<ChatMessage>, maxTokens: Int = 60): String? = runCatching {
        if (llama.state.value.ready) {
            active.incrementAndGet()
            try { ChatClient.stream(llama.baseUrl, llama.state.value.modelId, messages, null, maxTokens, 0f, localLlama = true) { }.text } finally { active.decrementAndGet() }
        } else if (cluster.canUseCluster && cluster.otherInferenceOnline()) {
            val sb = StringBuilder()
            val done = cluster.chat(messages, maxTokens, { d -> sb.append(d) }, { _ -> sb.clear() })
            if (done.error != null) null else sb.toString()
        } else null
    }.onFailure { TLog.w("Brain", "quick completion failed: ${it.message}") }.getOrNull()

    fun systemPrompt(): String {
        val c = store.current
        val s = c.system
        val lang = if (s.language == "en") "English" else "German"
        return s.personality.replace("{name}", s.assistantName) +
            "\nYour name is ${s.assistantName}. Default language: $lang." +
            "\nThe user is talking to you through the device \"${c.deviceName}\"" + (if (c.room.isNotBlank()) " in the room \"${c.room}\"." else ".") +
            (if (s.mcpServers.any { it.enabled }) "\nYou can use the provided tools (for example smart-home control) when the user asks for something they can do; otherwise answer directly."
            else "\nYou cannot control smart-home devices yet (no tools are connected); say so honestly if asked.")
    }

    fun buildMessages(userText: String, live: WebResearch.Findings? = null): List<ChatMessage> {
        val s = store.current.system
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", if (s.language == "en") Locale.ENGLISH else Locale.GERMAN).format(Date())
        return AnswerPrompt.messages(
            systemPrompt(), if (s.memoryEnabled) conversation.recent(12) else emptyList(),
            userText, now, live?.let { WebResearch.contextMessage(it, s.language) },
        )
    }

    /** Local inference used both for own requests and for requests the cluster routes to this device. */
    suspend fun serveLocal(messages: List<ChatMessage>, maxTokens: Int, onDelta: suspend (String) -> Unit): ChatResult {
        check(llama.state.value.ready) { "local model not loaded" }
        active.incrementAndGet()
        try {
            val r = ChatClient.stream(llama.baseUrl, llama.state.value.modelId, messages, null, maxTokens, 0.7f, localLlama = true, onDelta = onDelta)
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
        lastSources = emptyList()
        // Keep voice help available while the inference model is still downloading.
        if (SetupGuide.isHelp(userText)) {
            val text = SetupGuide.helpAnswer(SetupGuide.Language.from(c.system.language))
            lastSource = "help"
            onDelta(text)
            return text
        }
        // timers, alarms and reminders: understood and set here, deterministically, on this device
        runCatching { localCommand?.invoke(userText) }.onFailure { TLog.e("Brain", "local command", it) }.getOrNull()?.let { text ->
            lastSource = "timer"
            onDelta(text)
            remember(userText, text)
            return text
        }
        // settings by voice: applied here through the cluster sync, confirmed aloud
        runCatching { settingsCommand?.invoke(userText) }.onFailure { TLog.e("Brain", "settings command", it) }.getOrNull()?.let { text ->
            lastSource = "settings"
            onDelta(text)
            remember(userText, text)
            return text
        }
        // time and date come straight from the clock - fast and never made up
        val kind = WebResearch.classify(userText)
        if (kind == WebResearch.Kind.TIME || kind == WebResearch.Kind.DATE) {
            val text = WebResearch.clockAnswer(kind, c.system.language)
            lastSource = "clock"
            onDelta(text)
            remember(userText, text)
            return text
        }
        // live data (weather, news, web search) goes into the prompt before the model runs
        val live = if (kind != null) {
            val t0 = System.currentTimeMillis()
            WebResearch.research(userText, c.system.language, c.system.searchUrl).also {
                TLog.i("Web", if (it == null || it.failed) "research ($kind) found nothing" else "research ($kind) ${it.text.length} chars, ${it.sources.size} sources in ${System.currentTimeMillis() - t0} ms")
            }
        } else null
        lastSources = live?.sources.orEmpty()
        // weather and headlines are spoken straight from the data - small models garble or ignore them
        live?.spoken?.let { text ->
            lastSource = "web"
            onDelta(text)
            remember(userText, text)
            return text
        }
        val messages = buildMessages(userText, live)
        val maxTokens = 220
        val roles = effectiveRoles()
        val tools = runCatching { mcpTools() }.getOrDefault(emptyList())
        val text: String = when {
            c.inference == "external" && c.externalBaseUrl.isNotBlank() -> {
                lastSource = "external"
                if (tools.isNotEmpty()) answerWithTools(c.externalBaseUrl, c.externalModel, SecretBox.openString(c.externalApiKeyEnc), messages, tools, maxTokens, onDelta)
                else ChatClient.stream(c.externalBaseUrl, c.externalModel, messages, SecretBox.openString(c.externalApiKeyEnc), maxTokens, 0.7f, onDelta = onDelta).text
            }
            c.inference != "cluster" && Role.INFERENCE_WORKER in roles && llama.state.value.ready -> {
                lastSource = "local"
                if (tools.isNotEmpty()) {
                    active.incrementAndGet()
                    try { answerWithTools(llama.baseUrl, llama.state.value.modelId, null, messages, tools, maxTokens, onDelta) } finally { active.decrementAndGet() }
                } else serveLocal(messages, maxTokens, onDelta).text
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
        remember(userText, text)
        return text
    }

    private suspend fun remember(userText: String, text: String) {
        val c = store.current
        if (!c.system.memoryEnabled) return
        val now = System.currentTimeMillis()
        cluster.appendTurns(
            listOf(
                Turn(UUID.randomUUID().toString(), "user", userText, c.deviceId, c.deviceName, now),
                Turn(UUID.randomUUID().toString(), "assistant", text.trim(), c.deviceId, c.deviceName, now + 1),
            )
        )
    }
}
