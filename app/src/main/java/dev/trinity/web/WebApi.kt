package dev.trinity.web

import dev.trinity.TrinityRuntime
import dev.trinity.intelligence.KvCacheProfile
import dev.trinity.cluster.CLUSTER_PORT
import dev.trinity.cluster.Crypto
import dev.trinity.core.CustomModel
import dev.trinity.core.McpServer
import dev.trinity.core.SecretBox
import dev.trinity.core.TLog
import dev.trinity.intelligence.McpClient
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelKind
import dev.trinity.models.ModelSpec
import dev.trinity.voice.wakeword.WakeWordCatalog
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Local web UI (served by every device on :47800, by the coordinator also as http://trinity.local)
 * and its JSON API: system-wide settings go through the cluster (coordinator applies and pushes
 * them to all members), device settings apply to the device serving the page.
 */
class WebApi(private val rt: TrinityRuntime) {

    fun install(r: Routing) = with(r) {
        get("/") { call.respondBytes(page(), ContentType.Text.Html) }
        get("/index.html") { call.respondBytes(page(), ContentType.Text.Html) }

        get("/api/state") { guarded { ok(state()) } }
        get("/api/log") { guarded { ok(JSONObject().put("lines", JSONArray(dev.trinity.core.TLog.lines.value.takeLast(300)))) } }

        post("/api/system") {
            guarded {
                val b = body()
                rt.cluster.updateSystemConfig { s ->
                    s.copy(
                        assistantName = b.optString("assistantName", s.assistantName).trim().ifBlank { s.assistantName },
                        personality = b.optString("personality", s.personality).ifBlank { s.personality },
                        language = b.optString("language", s.language).takeIf { it in setOf("de", "en") } ?: s.language,
                        voiceId = b.optString("voiceId", s.voiceId).takeIf { ModelCatalog.byId(it)?.kind == ModelKind.TTS } ?: s.voiceId,
                        wakeWord = b.optString("wakeWord", s.wakeWord),
                        llmModelId = b.optString("llmModelId", s.llmModelId).takeIf { ModelCatalog.byId(it)?.kind == ModelKind.LLM } ?: s.llmModelId,
                        sttModelId = b.optString("sttModelId", s.sttModelId).takeIf { ModelCatalog.byId(it)?.kind == ModelKind.STT } ?: s.sttModelId,
                        sttEngine = b.optString("sttEngine", s.sttEngine).takeIf { it in setOf("android", "whisper") } ?: s.sttEngine,
                        memoryEnabled = if (b.has("memoryEnabled")) b.getBoolean("memoryEnabled") else s.memoryEnabled,
                        computeBench = if (b.optBoolean("resetBench")) emptyMap() else s.computeBench,
                        computeAuto = if (b.optBoolean("resetBench")) "single" else s.computeAuto,
                        computeMode = b.optString("computeMode", s.computeMode).takeIf { it in setOf("auto", "single", "combined") } ?: s.computeMode,
                        searchUrl = b.optString("searchUrl", s.searchUrl).trim().takeIf { it.isEmpty() || it.startsWith("http") } ?: s.searchUrl,
                    ).let { sharedFrom(b, it) }
                }
                ok(JSONObject())
            }
        }

        post("/api/pin") {
            guarded {
                val pin = body().optString("pin").trim()
                rt.cluster.updateSystemConfig { it.copy(webPinHash = if (pin.isEmpty()) "" else pinHash(pin)) }
                ok(JSONObject().put("pinSet", pin.isNotEmpty()))
            }
        }

        post("/api/device") {
            guarded {
                val b = body()
                if (b.has("kvCacheProfile")) require(KvCacheProfile.valid(b.getString("kvCacheProfile"))) {
                    "Unknown KV cache profile"
                }
                rt.store.update { c ->
                    c.copy(
                        deviceName = b.optString("deviceName", c.deviceName).trim().ifBlank { c.deviceName },
                        room = b.optString("room", c.room).trim(),
                        inference = b.optString("inference", c.inference).takeIf { it in setOf("auto", "local", "cluster", "external") } ?: c.inference,
                        kvCacheProfile = b.optString("kvCacheProfile", c.kvCacheProfile),
                        externalBaseUrl = b.optString("externalBaseUrl", c.externalBaseUrl).trim(),
                        externalModel = b.optString("externalModel", c.externalModel).trim(),
                        externalApiKeyEnc = b.optString("externalApiKey", "").trim().let { if (it.isEmpty()) c.externalApiKeyEnc else if (it == "-") "" else SecretBox.sealString(it) },
                        portableMode = if (b.has("portableMode")) b.getBoolean("portableMode") else c.portableMode,
                        muted = if (b.has("muted")) b.getBoolean("muted") else c.muted,
                        wakeSensitivity = if (b.has("wakeSensitivity")) b.getDouble("wakeSensitivity").toFloat().coerceIn(-0.2f, 0.2f) else c.wakeSensitivity,
                        remoteHosts = b.optJSONArray("remoteHosts")?.let { a -> (0 until a.length()).map { a.getString(it).trim() }.filter { it.isNotEmpty() } } ?: c.remoteHosts,
                        keepScreenOn = if (b.has("keepScreenOn")) b.getBoolean("keepScreenOn") else c.keepScreenOn,
                        kiosk = if (b.has("kiosk")) b.getBoolean("kiosk").also { require(!it || dev.trinity.admin.DeviceControl.isOwner(rt.context)) { "Kiosk mode needs Trinity as device owner on this phone" } } else c.kiosk,
                    )
                }
                if (b.has("keepScreenOn")) dev.trinity.admin.DeviceControl.applyStayOn(rt.context)
                // speaking rate, follow-up and update channel are shared by all devices since 0.3.4
                if (b.has("speechRate") || b.has("followUpSeconds") || b.has("updateChannel")) rt.cluster.updateSystemConfig { s -> sharedFrom(b, s) }
                rt.cluster.nudge()
                ok(JSONObject())
            }
        }

        post("/api/models/custom") {
            guarded {
                val b = body()
                val url = b.optString("url").trim()
                val kind = b.optString("kind", "LLM").uppercase()
                require(url.startsWith("https://") || url.startsWith("http://")) { "URL must start with http:// or https://" }
                require(kind == "LLM" || kind == "STT") { "kind must be LLM or STT" }
                val id = addCustom(kind, b.optString("title").trim(), url, b.optString("sha256").trim().lowercase(), b.optLong("sizeBytes", 0))
                ok(JSONObject().put("id", id))
            }
        }

        post("/api/models/custom/delete") {
            guarded {
                val id = body().optString("id")
                ModelCatalog.byId(id)?.takeIf { it.custom }?.let { rt.downloader.delete(it) }
                rt.cluster.updateSystemConfig { s -> s.copy(customModels = s.customModels.filter { it.id != id }) }
                ok(JSONObject())
            }
        }

        post("/api/models/upload") {
            guarded {
                val kind = call.request.queryParameters["kind"].orEmpty().uppercase().ifBlank { "LLM" }
                val name = call.request.queryParameters["name"].orEmpty().substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "model.bin" }
                require(kind == "LLM" || kind == "STT") { "kind must be LLM or STT" }
                val id = importModel(kind, name) { call.receiveChannel().toInputStream() }
                ok(JSONObject().put("id", id))
            }
        }

        post("/api/models/download") { guarded { ModelCatalog.byId(body().optString("id"))?.let { rt.downloader.ensure(it) } ?: error("unknown model"); ok(JSONObject()) } }
        post("/api/models/delete") { guarded { ModelCatalog.byId(body().optString("id"))?.let { rt.downloader.delete(it) } ?: error("unknown model"); ok(JSONObject()) } }
        post("/api/models/retry") { guarded { rt.downloader.retryAll(); ok(JSONObject()) } }

        post("/api/mcp") {
            guarded {
                val arr = body().optJSONArray("servers") ?: JSONArray()
                val old = rt.store.current.system.mcpServers.associateBy { it.id }
                val next = (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) }
                    val url = o.optString("url").trim()
                    require(url.startsWith("http://") || url.startsWith("https://")) { "MCP URL must start with http:// or https://" }
                    val tok = if (o.isNull("token")) "" else o.optString("token")
                    McpClient.forget(id)
                    McpServer(
                        id = id, name = o.optString("name").trim().ifBlank { url.substringAfter("://").substringBefore('/') }, url = url,
                        enabled = o.optBoolean("enabled", true),
                        tokenEnc = when (tok) { "" -> old[id]?.tokenEnc ?: ""; "-" -> ""; else -> rt.cluster.sealShared(tok) },
                    )
                }
                rt.cluster.updateSystemConfig { it.copy(mcpServers = next) }
                ok(JSONObject())
            }
        }

        get("/api/mcp/tools") {
            guarded {
                val id = call.request.queryParameters["id"].orEmpty()
                val s = rt.store.current.system.mcpServers.firstOrNull { it.id == id } ?: error("unknown server")
                McpClient.forget(id)
                val tools = McpClient.get(s.id, s.url, rt.cluster.openShared(s.tokenEnc)).listTools()
                ok(JSONObject().put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("name", it.name).put("description", it.description)) } }))
            }
        }

        post("/api/chat") {
            guarded {
                val b = body()
                val text = b.optString("text").trim()
                require(text.isNotEmpty()) { "empty message" }
                val answer = rt.brain.answer(text, {}, {})
                // "speak": true reads the answer aloud on this phone (web UI "ask aloud", voice output test)
                if (b.optBoolean("speak", false)) rt.voice.announce(dev.trinity.intelligence.speakable(answer))
                val sources = org.json.JSONArray().apply { rt.brain.lastSources.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) } }
                ok(JSONObject().put("answer", answer).put("source", rt.brain.lastSource).put("sources", sources))
            }
        }

        // timers, alarms and reminders of the phone serving the page
        get("/api/timers") { guarded { ok(timersJson()) } }
        // settings by voice (0.3.22): what can be changed by saying it
        get("/api/settings/voice") { guarded { ok(JSONObject().put("settings", rt.voiceSettings.registryJson())) } }
        post("/api/timers") {
            guarded {
                val b = body()
                val text = b.optString("text").trim()
                val answer = if (text.isNotEmpty()) rt.timers.handle(text) ?: error("Not understood as a timer, alarm or reminder – try \"10 Minuten Nudeln\" or \"Erinnere mich morgen um 8 an den Müll\"")
                else {
                    val s = b.optLong("seconds", 0)
                    require(s in 1..86_400) { "seconds must be between 1 and 86400" }
                    rt.timers.setTimer(s * 1000, b.optString("label").trim().take(40))
                }
                ok(timersJson().put("answer", answer))
            }
        }
        post("/api/timers/cancel") {
            guarded {
                val b = body()
                if (b.optBoolean("all")) rt.timers.cancelAll() else require(rt.timers.cancel(b.optString("id"))) { "no such timer" }
                ok(timersJson())
            }
        }
        post("/api/timers/stop") {
            guarded {
                // Older clients send {} or no body. Never treat a read error as an untargeted Stop.
                val request = JSONObject(call.receiveText().ifBlank { "{}" })
                val id = if (request.has("id")) {
                    val value = request.opt("id")
                    require(value is String && value.isNotBlank()) { "Expected a non-empty timer ID" }
                    value
                } else null
                val stopped = rt.timers.stopRinging(id)
                ok(timersJson().put("stopped", stopped))
            }
        }

        // test path: a WAV (16-bit PCM) through the real system recognizer instead of the microphone (Android 13+)
        post("/api/debug/stt") {
            guarded {
                val lang = call.request.queryParameters["lang"].orEmpty().ifBlank { rt.store.current.system.language }
                val wav = withContext(Dispatchers.IO) { call.receiveChannel().toInputStream().use { it.readBytes() } }
                require(wav.size <= 8 * 1024 * 1024) { "WAV larger than 8 MB" }
                val (r, ms) = withContext(Dispatchers.IO) { rt.androidStt.recognizeWav(wav, lang) }
                val o = JSONObject().put("ms", ms).put("lang", lang)
                when (r) {
                    is dev.trinity.voice.AndroidStt.Result.Text -> o.put("text", r.text)
                    is dev.trinity.voice.AndroidStt.Result.NoSpeech -> o.put("text", "").put("noSpeech", true)
                    is dev.trinity.voice.AndroidStt.Result.Failed -> o.put("text", "").put("error", r.error)
                }
                TLog.i("Web", "debug stt ($lang, ${wav.size / 1024} KB): \"${o.optString("text")}\" in $ms ms")
                ok(o)
            }
        }

        // feeds text into the real voice loop as if it had just been recognized: LLM -> streamed TTS
        // aloud on this phone (tests without a person). GET returns the current/last turn's timing.
        post("/api/debug/ask") {
            guarded {
                val b = JSONObject(call.receiveText())
                val text = b.optString("text").trim()
                require(text.isNotEmpty()) { "text missing" }
                rt.voice.debugAsk(text)
                ok(JSONObject().put("queued", text))
            }
        }
        get("/api/debug/ask") {
            guarded {
                val timing = rt.voice.lastAnswerTiming
                ok(JSONObject()
                    .put("startedMs", timing?.startedMs ?: 0L)
                    .put("firstTextMs", timing?.firstTextMs ?: 0L)
                    .put("firstPieceMs", timing?.firstPieceMs ?: 0L)
                    // Retain the old debug field name; it measures the first PCM write.
                    .put("firstWordMs", timing?.firstPcmMs ?: 0L)
                    .put("lastAnswer", rt.voice.status.value.lastAnswer))
            }
        }

        // name training: takes and room noise as 16 kHz mono WAVs (or recorded on the phone), then train / test
        post("/api/name/take") {
            guarded {
                val nt = rt.nameTraining
                if (call.request.queryParameters["record"] == "1") require(nt.recordTake() != null) { "No speech heard" }
                else nt.addTake(dev.trinity.voice.name.NameTraining.wavPcm(withContext(Dispatchers.IO) { call.receiveChannel().toInputStream().use { it.readBytes() } }))
                ok(nameJson())
            }
        }
        post("/api/name/room") {
            guarded {
                val nt = rt.nameTraining
                if (call.request.queryParameters["record"] == "1") nt.recordRoom()
                else nt.setRoom(dev.trinity.voice.name.NameTraining.wavPcm(withContext(Dispatchers.IO) { call.receiveChannel().toInputStream().use { it.readBytes() } }))
                ok(nameJson())
            }
        }
        post("/api/name/train") {
            guarded {
                val r = rt.nameTraining.train(body().optString("word").trim())
                ok(nameJson().put("looMin", r.looMin.toDouble()).put("looMean", r.looMean.toDouble()).put("room", r.room.toDouble()).put("rejected", r.rejected))
            }
        }
        post("/api/name/test") {
            guarded {
                val pcm = dev.trinity.voice.name.NameTraining.wavPcm(withContext(Dispatchers.IO) { call.receiveChannel().toInputStream().use { it.readBytes() } })
                val live = call.request.queryParameters["live"] == "1"
                val (score, thr) = withContext(Dispatchers.Default) { rt.nameTraining.test(pcm, live) }
                ok(JSONObject().put("score", score.toDouble()).put("threshold", thr.toDouble()).put("hit", score >= thr))
            }
        }
        post("/api/name") {
            guarded {
                val b = body()
                if (b.optBoolean("clearTakes")) rt.nameTraining.clear()
                if (b.optBoolean("forget")) rt.nameTraining.forget()
                if (b.has("enabled") || b.has("sensitivity")) rt.cluster.updateSystemConfig { s ->
                    s.copy(
                        nameEnabled = if (b.has("enabled")) b.getBoolean("enabled") && s.nameTemplates.isNotEmpty() else s.nameEnabled,
                        nameSensitivity = if (b.has("sensitivity")) b.getDouble("sensitivity").toFloat().coerceIn(-0.05f, 0.05f) else s.nameSensitivity,
                    )
                }
                ok(nameJson())
            }
        }

        post("/api/update/check") { guarded { rt.updates.check(manual = true); ok(JSONObject()) } }
        post("/api/update/install") { guarded { rt.updates.downloadAndInstall(); ok(JSONObject()) } }
    }

    // ------------------------------------------------------------------ actions shared with the app UI

    /** Adds a model by URL for the whole system; returns its id. */
    suspend fun addCustom(kind: String, title: String, url: String, sha256: String = "", size: Long = 0): String {
        val id = ModelCatalog.customId(url)
        val m = CustomModel(id, kind, title.ifBlank { url.substringAfterLast('/').substringBefore('?') }, url, sha256, size)
        rt.cluster.updateSystemConfig { s -> s.copy(customModels = s.customModels.filter { it.id != id } + m) }
        ModelCatalog.setCustom(rt.store.current.system.customModels)
        TLog.i("Web", "custom $kind model added: ${m.title}")
        return id
    }

    /** Imports a model file on this device and shares it with the others over the LAN. */
    suspend fun importModel(kind: String, name: String, open: suspend () -> java.io.InputStream): String {
        val url = ModelSpec.PEER_SCHEME + "${rt.store.current.deviceId.take(6)}-$name"
        val id = ModelCatalog.customId(url)
        val spec = ModelSpec(id, ModelKind.valueOf(kind), name, url, 0, "", "user-supplied", custom = true)
        val input = open()
        val file = withContext(Dispatchers.IO) { input.use { rt.downloader.importFile(spec, it) } }
        val m = CustomModel(id, kind, name, url, sha256 = java.io.File(file.path + ".verified").readText().trim(), sizeBytes = file.length())
        rt.cluster.updateSystemConfig { s -> s.copy(customModels = s.customModels.filter { it.id != id } + m) }
        ModelCatalog.setCustom(rt.store.current.system.customModels)
        TLog.i("Web", "imported $kind model $name (${file.length() / 1048576} MB)")
        return id
    }

    // ------------------------------------------------------------------ helpers

    private var pageCache: ByteArray? = null
    private fun page(): ByteArray = pageCache ?: runCatching { rt.context.assets.open("web/index.html").use { it.readBytes() } }
        .getOrElse { "<h1>Trinity</h1><p>Web UI missing in this build.</p>".toByteArray() }.also { pageCache = it }

    private suspend fun RoutingCall.bodyText() = runCatching { receiveText() }.getOrDefault("")

    private suspend fun io.ktor.server.routing.RoutingContext.body(): JSONObject =
        call.bodyText().let { if (it.isBlank()) JSONObject() else JSONObject(it) }

    private suspend fun io.ktor.server.routing.RoutingContext.guarded(block: suspend io.ktor.server.routing.RoutingContext.() -> JSONObject) {
        val hash = rt.store.current.system.webPinHash
        if (hash.isNotEmpty()) {
            val pin = call.request.headers["X-Trinity-Pin"] ?: call.request.queryParameters["pin"] ?: ""
            if (pinHash(pin) != hash) {
                call.respondText(JSONObject().put("ok", false).put("error", "PIN required").toString(), ContentType.Application.Json, HttpStatusCode.Unauthorized)
                return
            }
        }
        val res = runCatching { block() }
        val out = res.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: it.javaClass.simpleName) }
        call.respondText(out.toString(), ContentType.Application.Json, if (res.isSuccess) HttpStatusCode.OK else HttpStatusCode.BadRequest)
    }

    private fun ok(o: JSONObject) = o.put("ok", true)

    private fun pinHash(pin: String) = Crypto.sha256("trinity-web:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    fun urls(): Pair<String, String> {
        val ip = rt.net.state.value.lanAddresses.firstOrNull() ?: dev.trinity.core.DeviceProbe.primaryIp() ?: "127.0.0.1"
        val suffix = if (rt.cluster.port80) "" else ":$CLUSTER_PORT"
        return "http://$ip$suffix/" to "http://${LOCAL_NAME}$suffix/"
    }

    private fun nameJson(): JSONObject {
        val s = rt.store.current.system
        val st = rt.nameTraining.state.value
        return JSONObject().put("enabled", s.nameEnabled).put("word", s.nameWord).put("trained", s.nameTemplates.isNotEmpty())
            .put("templates", s.nameTemplates.size).put("threshold", s.nameThreshold.toDouble()).put("sensitivity", s.nameSensitivity.toDouble())
            .put("trainedAt", s.nameTrainedAt).put("pendingTakes", st.takes).put("hasRoom", st.hasRoom).put("busy", st.busy).put("message", st.message)
            .put("prompts", JSONArray().apply { rt.nameTraining.prompts.forEach { put(JSONObject().put("id", it.id).put("text", if (s.language == "en") it.en else it.de)) } })
    }

    private fun timersJson(): JSONObject {
        val now = System.currentTimeMillis()
        val de = rt.store.current.system.language != "en"
        val alert = rt.timers.ringing.value
        return JSONObject()
            .put("timers", JSONArray().apply {
                rt.timers.items.value.forEach { t ->
                    put(JSONObject().put("id", t.id).put("kind", t.kind).put("label", t.label).put("title", dev.trinity.timers.TimerText.title(t, de))
                        .put("fireAt", t.fireAt).put("remainingMs", (t.fireAt - now).coerceAtLeast(0)).put("durationMs", t.durationMs))
                }
            })
            .put("ringingId", alert?.id ?: "")
            .put("ringing", alert?.let { dev.trinity.timers.TimerText.title(it, de) } ?: "")
    }

    private fun state(): JSONObject {
        val c = rt.store.current
        val s = c.system
        val v = rt.cluster.view.value
        val (webUrl, localName) = urls()
        val net = rt.net.state.value
        val upd = rt.updates.state.value
        val downloads = rt.downloader.states.value
        return JSONObject()
            .put("device", JSONObject().put("deviceId", c.deviceId).put("deviceName", c.deviceName).put("room", c.room)
                .put("isCoordinator", v.isCoordinator).put("versionName", rt.updates.versionName).put("versionCode", rt.updates.versionCode)
                .put("addresses", JSONArray(net.lanAddresses.ifEmpty { dev.trinity.core.DeviceProbe.ipv4Addresses() }))
                .put("webUrl", webUrl).put("localName", localName))
            .put("voice", rt.voice.status.value.let { vs ->
                JSONObject().put("state", vs.state.name).put("lastHeard", vs.lastHeard).put("lastAnswer", vs.lastAnswer)
                    .put("sttUsed", vs.sttUsed).put("sttMs", vs.sttMs).put("googleAvailable", rt.androidStt.available())
            })
            .put("system", JSONObject().put("version", s.version).put("assistantName", s.assistantName).put("personality", s.personality)
                .put("language", s.language).put("voiceId", s.voiceId).put("wakeWord", s.wakeWord).put("llmModelId", s.llmModelId)
                .put("sttModelId", s.sttModelId).put("sttEngine", s.sttEngine).put("speechRate", s.speechRate.toDouble()).put("followUpSeconds", s.followUpSeconds).put("eyeColor", String.format("#%06X", s.eyeColor and 0xFFFFFF)).put("eyeShape", s.eyeShape).put("animationSpeed", s.animationSpeed.toDouble()).put("standby", s.standby).put("standbyAfterSeconds", s.standbyAfterSeconds).put("nightMode", s.nightMode).put("updateChannel", s.updateChannel).put("memoryEnabled", s.memoryEnabled).put("arbitrationWindowMs", s.arbitrationWindowMs).put("computeMode", s.computeMode).put("computeAuto", s.computeAuto)
                .put("computeBench", JSONObject().apply { s.computeBench.forEach { (k, v) -> put(k, v.toDouble()) } })
                .put("pinSet", s.webPinHash.isNotEmpty()))
            .put("cluster", JSONObject().put("paired", v.paired).put("systemName", v.systemName).put("term", v.term)
                .put("coordinatorId", v.coordinatorId ?: "").put("connected", v.connected).put("lastEvent", v.lastEvent)
                .put("members", JSONArray().apply {
                    v.members.forEach { m ->
                        val st = m.status
                        put(JSONObject().put("deviceId", m.deviceId).put("name", m.name).put("room", m.room).put("online", m.online)
                            .put("roles", JSONArray(m.roles.map { it.name }))
                            .put("webUrl", st.addresses.firstOrNull()?.let { "http://$it:$CLUSTER_PORT/" } ?: "")
                            .put("status", JSONObject().put("model", st.model).put("androidSdk", st.androidSdk).put("cores", st.cores)
                                .put("ramTotalMb", st.ramTotalMb).put("ramFreeMb", st.ramFreeMb).put("storageFreeMb", st.storageFreeMb)
                                .put("batteryPercent", st.batteryPercent).put("charging", st.charging).put("temperatureC", st.temperatureC.toDouble())
                                .put("llmModel", st.llmModel).put("llmReady", st.llmReady).put("sttReady", st.sttReady).put("ttsReady", st.ttsReady)
                                .put("tokensPerSecond", st.tokensPerSecond.toDouble()).put("activeRequests", st.activeRequests).put("draining", st.draining)
                                .put("addresses", JSONArray(st.addresses)).put("appVersionName", st.appVersionName)
                                .put("rpcPort", st.rpcPort).put("rpcPeers", JSONArray(st.rpcPeers))))
                    }
                }))
            .put("models", JSONArray().apply {
                ModelCatalog.all.forEach { m ->
                    put(JSONObject().put("id", m.id).put("kind", m.kind.name).put("title", m.title).put("sizeBytes", m.sizeBytes).put("ramMb", m.ramMb)
                        .put("language", m.language).put("custom", m.custom).put("installed", ModelCatalog.isInstalled(rt.context, m)).put("url", m.url))
                }
            })
            .put("downloads", JSONArray().apply {
                downloads.values.forEach { d -> put(JSONObject().put("id", d.id).put("phase", d.phase).put("bytes", d.bytes).put("total", d.total).put("error", d.error ?: "")) }
            })
            .put("wakeWords", JSONArray().apply { WakeWordCatalog.list(rt.context).forEach { put(JSONObject().put("id", it.id).put("phrase", it.phrase)) } })
            .put("mcp", JSONArray().apply {
                s.mcpServers.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("enabled", it.enabled).put("hasToken", it.tokenEnc.isNotEmpty())) }
            })
            .put("localModel", rt.llama.state.value.let { ls ->
                JSONObject().put("ready", ls.ready && rt.llama.running).put("loading", ls.loading)
                    .put("cacheProfile", ls.cacheProfile)
            })
            .put("deviceSettings", JSONObject().put("inference", c.inference).put("externalBaseUrl", c.externalBaseUrl)
                .put("kvCacheProfile", c.kvCacheProfile).put("externalModel", c.externalModel)
                .put("hasExternalKey", c.externalApiKeyEnc.isNotEmpty()).put("portableMode", c.portableMode).put("muted", c.muted)
                .put("wakeSensitivity", c.wakeSensitivity.toDouble()).put("speechRate", s.speechRate.toDouble()).put("followUpSeconds", s.followUpSeconds)
                .put("remoteHosts", JSONArray(c.remoteHosts)).put("updateChannel", s.updateChannel).put("room", c.room).put("deviceName", c.deviceName))
            .put("update", JSONObject().put("current", rt.updates.versionName).put("phase", upd.phase).put("message", upd.message)
                .put("offer", upd.offer?.let { JSONObject().put("versionName", it.versionName).put("notes", it.notes) } ?: JSONObject.NULL))
            .put("name", nameJson())
            .put("admin", dev.trinity.admin.DeviceControl.status(rt.context).put("keepScreenOn", c.keepScreenOn))
            .put("network", JSONObject().put("online", net.internet).put("wifi", net.lan).put("ssid", "").put("wifiBand", net.wifiBand))
            .also { o -> timersJson().let { t -> o.put("timers", t.get("timers")).put("ringing", t.get("ringing")).put("ringingId", t.get("ringingId")) } }
    }

    companion object {
        const val LOCAL_NAME = "trinity.local"
    }
}

/** The settings every device shares since 0.3.4, taken from a web request body where present. */
private fun sharedFrom(b: JSONObject, s: dev.trinity.core.SystemConfig): dev.trinity.core.SystemConfig = s.copy(
    speechRate = if (b.has("speechRate")) b.getDouble("speechRate").toFloat().coerceIn(0.6f, 1.6f) else s.speechRate,
    followUpSeconds = if (b.has("followUpSeconds")) b.getInt("followUpSeconds").coerceIn(0, 30) else s.followUpSeconds,
    updateChannel = b.optString("updateChannel", s.updateChannel).takeIf { it in setOf("prerelease", "stable") } ?: s.updateChannel,
    eyeColor = b.optString("eyeColor", "").removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { 0xFF000000L or it } ?: s.eyeColor,
    eyeShape = b.optString("eyeShape", s.eyeShape).takeIf { it in setOf("soft", "round", "narrow") } ?: s.eyeShape,
    animationSpeed = if (b.has("animationSpeed")) b.getDouble("animationSpeed").toFloat().coerceIn(0.5f, 2f) else s.animationSpeed,
    standby = b.optString("standby", s.standby).takeIf { it in setOf("eyes", "eyes_dim", "black", "clock", "clock_date") } ?: s.standby,
    standbyAfterSeconds = if (b.has("standbyAfterSeconds")) b.getInt("standbyAfterSeconds").coerceIn(10, 3600) else s.standbyAfterSeconds,
    nightMode = if (b.has("nightMode")) b.getBoolean("nightMode") else s.nightMode,
)