package dev.trinity.cluster

import dev.trinity.core.ConfigStore
import dev.trinity.core.DeviceProbe
import dev.trinity.core.KnownMember
import dev.trinity.core.Role
import dev.trinity.core.SecretBox
import dev.trinity.core.SystemConfig
import dev.trinity.core.TLog
import dev.trinity.core.TrinityJson
import dev.trinity.intelligence.ChatMessage
import dev.trinity.intelligence.ChatResult
import dev.trinity.memory.ConversationStore
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.http.ContentType
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

/** Snapshot of the cluster as this device sees it (drives UI and voice decisions). */
data class ClusterView(
    val paired: Boolean = false,
    val systemName: String = "",
    val isCoordinator: Boolean = false,
    val coordinatorId: String? = null,
    val term: Long = 0,
    val connected: Boolean = false,
    val members: List<MemberInfo> = emptyList(),
    val lastEvent: String = "",
)

/**
 * The Trinity Cluster Engine on one device. Every device runs the same code: an embedded server
 * (WebSocket link + pairing endpoint) and, unless it is the coordinator, a client connection to the
 * coordinator. Implements membership, heartbeats, failure detection, reconnect, coordinator
 * election with terms, split-brain resolution, planned hand-over (portable mode), shared settings,
 * shared conversation context, wake-word arbitration and inference routing with re-dispatch.
 */
class ClusterNode(
    private val store: ConfigStore,
    private val conversation: ConversationStore,
    private val discovery: Discovery,
    private val scope: CoroutineScope,
    private val selfInfo: () -> MemberInfo,
) {
    private val _view = MutableStateFlow(ClusterView())
    val view: StateFlow<ClusterView> = _view

    /** Serves a chat request on this device's local model (set by the runtime). */
    var localServe: (suspend (List<ChatMessage>, Int, suspend (String) -> Unit) -> ChatResult)? = null
    var onAnnounce: (String) -> Unit = {}
    /** This device's installed APK, served to peers that update over the LAN (set by the runtime). */
    var apkFile: () -> java.io.File? = { null }
    /** Web UI and its JSON API, mounted on the same server (set by the runtime before [start]). */
    var extraRoutes: io.ktor.server.routing.Routing.() -> Unit = {}

    @Volatile private var server: EmbeddedServer<*, *>? = null
    @Volatile private var listenerFailed = AtomicBoolean()
    val listening get() = server != null && !listenerFailed.get()
    private var reportedUnavailable = false
    private var server80: EmbeddedServer<*, *>? = null
    /** Port the web UI is reachable on without a port suffix (80) if Android allowed binding it. */
    @Volatile var port80 = false; private set
    private val client = HttpClient(ClientCIO) { install(ClientWebSockets) { pingIntervalMillis = 5000 } }
    private var codec: FrameCodec? = null
    private var systemId = ""
    private var loopJob: Job? = null
    private val stateMutex = Mutex()

    // ---- coordinator state ----
    @Volatile private var isCoordinator = false
    @Volatile private var term = 0L
    @Volatile private var coordinatorId: String? = null
    private val peers = ConcurrentHashMap<String, Peer>() // deviceId -> session (coordinator side)
    private val members = ConcurrentHashMap<String, MemberInfo>()
    private var pairing: PairingWindow? = null

    // ---- member state ----
    @Volatile private var upstream: Peer? = null
    @Volatile private var lastCoordinatorContact = 0L
    private val pendingChats = ConcurrentHashMap<String, PendingChat>()
    private val pendingWakes = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private class Peer(val deviceId: String, val session: DefaultWebSocketSession, val codec: FrameCodec) {
        val sendMutex = Mutex()
        suspend fun send(m: Msg) = runCatching {
            sendMutex.withLock { session.send(Frame.Text(codec.seal(TrinityJson.encodeToString(Msg.serializer(), m)))) }
        }.isSuccess
    }

    private class PendingChat(
        val onDelta: suspend (String) -> Unit,
        val onReset: suspend (String) -> Unit,
        val done: CompletableDeferred<Msg.ChatDone>,
    )

    /** Coordinator bookkeeping of a routed request. */
    private data class Routed(val req: Msg.ChatRequest, var servedBy: String, val tried: MutableSet<String>, var job: Job? = null)
    private val routed = ConcurrentHashMap<String, Routed>()

    // ===================================================================== lifecycle

    @Synchronized
    fun start() {
        discovery.startDiscovery()
        reloadIdentity()
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.IO) { mainLoop() }
    }

    @Synchronized
    fun stop() {
        loopJob?.cancel()
        scope.launch { upstream?.send(Msg.Bye(store.current.deviceId, "stopped")) }
        stopServers()
        discovery.stop()
    }

    private fun stopServers() {
        runCatching { server?.stop(500, 1000) }.onFailure { TLog.w(TAG, "cluster shutdown", it) }
        server = null
        runCatching { server80?.stop(200, 500) }.onFailure { TLog.w(TAG, "web shutdown", it) }
        server80 = null
        port80 = false
    }

    /** Seals a secret with the system key so it can be part of the shared settings. */
    fun sealShared(plain: String): String {
        if (plain.isEmpty()) return ""
        val key = SecretBox.open(store.current.systemKeyEnc) ?: return ""
        return Crypto.enc(Crypto.seal(key, plain.toByteArray(), "trinity-shared".toByteArray()))
    }

    fun openShared(sealed: String): String {
        if (sealed.isEmpty()) return ""
        val key = SecretBox.open(store.current.systemKeyEnc) ?: return ""
        return runCatching { Crypto.open(key, Crypto.dec(sealed), "trinity-shared".toByteArray())?.toString(Charsets.UTF_8) }.getOrNull() ?: ""
    }

    private fun reloadIdentity() {
        val c = store.current
        systemId = c.systemId
        codec = if (c.systemId.isNotEmpty()) SecretBox.open(c.systemKeyEnc)?.let { FrameCodec(c.systemId, it) } else null
        term = maxOf(term, c.term)
        publish()
    }

    val paired get() = codec != null

    // ===================================================================== creating / joining

    /** Creates a new Trinity system with this device as first coordinator. */
    suspend fun createSystem(name: String) {
        val id = UUID.randomUUID().toString()
        val key = Crypto.random(32)
        store.update { it.copy(systemId = id, systemName = name, systemKeyEnc = SecretBox.seal(key), term = 1, knownMembers = emptyList()) }
        reloadIdentity()
        becomeCoordinator(1, "system created")
    }

    fun openPairing(): PairingWindow {
        val w = PairingWindow(store.current.systemName)
        pairing = w
        TLog.i(TAG, "pairing window open until ${w.expiresAt}")
        return w
    }

    fun closePairing() { pairing = null }

    /** Joins an existing system via QR invite or one-time code. Returns null on success, else an error. */
    suspend fun join(hosts: List<String>, port: Int, mode: String, secret: ByteArray): String? = withContext(Dispatchers.IO) {
        val c = store.current
        val pc = PairingClient(mode, secret, c.deviceId)
        val body = TrinityJson.encodeToString(PairRequest.serializer(), pc.request(c.deviceName, c.room))
        var lastErr = "no address reachable"
        // probe every address at once (an invite lists Wi-Fi, mobile and VPN addresses; probing them one
        // after the other made a join wait several seconds per dead address), reachable ones first
        val probes = kotlinx.coroutines.coroutineScope {
            hosts.distinct().map { h ->
                async {
                    h to runCatching {
                        val c = URL("http://${hostPort(h, port)}/info").openConnection() as HttpURLConnection
                        c.connectTimeout = 2500; c.readTimeout = 2500
                        val t = c.inputStream.bufferedReader().readText(); c.disconnect()
                        org.json.JSONObject(t)
                    }
                }
            }.map { it.await() }
        }.sortedBy { (_, r) -> if (r.getOrNull()?.optBoolean("pairing") == true) 0 else if (r.isSuccess) 1 else 2 }
        for ((h, probe) in probes) {
            val info = probe.getOrNull()
            if (info == null) {
                val e = probe.exceptionOrNull()
                lastErr = "No Trinity device answers at ${hostPort(h, port)} (${e?.javaClass?.simpleName}: ${e?.message ?: ""}). " +
                    "Check that the address matches the one shown under \"Add device\" on the other phone, that both phones are on the same Wi-Fi " +
                    "(not a guest network) and that the router does not isolate Wi-Fi clients (\"AP/client isolation\")."
                TLog.w(TAG, "join: $h:$port unreachable: ${e?.message}")
                continue
            }
            if (!info.optBoolean("pairing", false)) {
                lastErr = "${info.optString("name", h)} answers, but it is not ready to pair. Open \"Add device\" on it and keep that screen open."
                continue
            }
            try {
                val conn = URL("http://${hostPort(h, port)}/pair").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 4000; conn.readTimeout = 10000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
                val text = (if (conn.responseCode == 200) conn.inputStream else conn.errorStream).bufferedReader().readText()
                conn.disconnect()
                val resp = TrinityJson.decodeFromString(PairResponse.serializer(), text)
                val grant = pc.open(resp)
                store.update {
                    it.copy(
                        systemId = grant.systemId, systemName = grant.systemName,
                        systemKeyEnc = SecretBox.seal(Crypto.dec(grant.systemKey)), term = grant.term,
                        knownMembers = grant.members, system = grant.system,
                    )
                }
                term = grant.term
                isCoordinator = false
                coordinatorId = grant.coordinatorId
                reloadIdentity()
                TLog.i(TAG, "joined system ${grant.systemName}")
                return@withContext null
            } catch (t: Throwable) {
                lastErr = t.message ?: t.javaClass.simpleName
                TLog.w(TAG, "join via $h failed: $lastErr")
            }
        }
        lastErr
    }

    /** Leaves the system: forgets key, role and members (other devices see this one go offline). */
    suspend fun leave() {
        runCatching { upstream?.send(Msg.Bye(store.current.deviceId, "left")) }
        runCatching { upstream?.session?.close() }
        upstream = null
        if (isCoordinator) {
            // let the others elect a new coordinator right away instead of waiting for the timeout
            bestOtherCandidate()?.let { t -> runCatching { broadcast(Msg.Handover(t.deviceId, term + 1, t.status.addresses), except = null) } }
        }
        peers.values.forEach { runCatching { it.session.close() } }
        store.update { it.copy(systemId = "", systemName = "", systemKeyEnc = "", term = 0, knownMembers = emptyList(), system = SystemConfig()) }
        isCoordinator = false
        coordinatorId = null
        term = 0
        pairing = null
        pendingHandoverAddrs = emptyList()
        members.clear(); peers.clear(); routed.clear()
        reloadIdentity()
        _view.value = ClusterView()
        TLog.i(TAG, "left the system")
    }

    // ===================================================================== server

    // Owned by the IO loop. A cancelled loop must never rebind after stop or a new start.
    @Synchronized
    private fun ensureListener(owner: Job): Boolean {
        if (!owner.isActive) return false
        if (!listening) {
            discovery.unadvertise()
            stopServers()
            startServer()
        }
        if (!listening) return false
        advertise()
        return true
    }

    private fun startServer() {
        // A busy port can throw from CIO.start itself (including a wrapped cancellation),
        // not just from its child coroutines. Probe first, then handle the actual bind race.
        val failed = AtomicBoolean()
        listenerFailed = failed
        val guard = kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
            failed.set(true) // a delayed callback cannot invalidate a newer listener
            TLog.e(TAG, "cluster server error: ${t.message}")
        }
        try {
            java.net.ServerSocket(CLUSTER_PORT).close()
            server = guardedServer(CLUSTER_PORT, guard) { module() }
        } catch (e: Exception) {
            if (!reportedUnavailable) TLog.w(TAG, "cluster port :$CLUSTER_PORT unavailable; retrying in 5 s", e)
            reportedUnavailable = true
            return
        }
        reportedUnavailable = false
        TLog.i(TAG, "cluster server on :$CLUSTER_PORT")
        // Web UI without a port in the URL, if this Android build lets apps bind port 80.
        // Probe synchronously first: Ktor binds asynchronously, and a failed bind there would be an
        // uncaught exception that kills the app (0.2.0 crashed this way on phones that refuse port 80).
        val canBind80 = runCatching { java.net.ServerSocket(80).close() }
            .onFailure { TLog.i(TAG, "port 80 not available (${it.message}); web UI on :$CLUSTER_PORT") }.isSuccess
        server80 = if (!canBind80) null else runCatching {
            val guard = kotlinx.coroutines.CoroutineExceptionHandler { _, t -> TLog.w(TAG, "port 80 server stopped: ${t.message}"); port80 = false }
            guardedServer(80, guard) { routing { extraRoutes() } }
        }.onFailure { TLog.i(TAG, "port 80 server failed (${it.message})") }.getOrNull()
        port80 = server80 != null
        if (port80) TLog.i(TAG, "web UI also on :80")
    }

    /** Embedded server whose coroutines report errors to [guard] instead of crashing the process. */
    private fun guardedServer(port: Int, guard: kotlinx.coroutines.CoroutineExceptionHandler, mod: io.ktor.server.application.Application.() -> Unit): EmbeddedServer<*, *> =
        embeddedServer(CIO, io.ktor.server.application.serverConfig {
            parentCoroutineContext = guard
            module(mod)
        }) {
            val p = port
            connector { this.port = p; this.host = "0.0.0.0" }
        }.also { it.start(wait = false) }

    private fun io.ktor.server.application.Application.module() {
            install(ServerWebSockets) {
                pingPeriodMillis = 5000L
                timeoutMillis = 15000L
                maxFrameSize = 8L * 1024 * 1024
            }
            routing {
                get("/info") {
                    val c = store.current
                    call.response.headers.append("Access-Control-Allow-Origin", "*")
                    call.respondText(
                        """{"app":"trinity","v":$PROTOCOL_VERSION,"did":${quote(c.deviceId)},"name":${quote(c.deviceName)},"sys":"${Discovery.systemTag(c.systemId)}",""" +
                            """"sysname":${quote(c.systemName)},"coord":$isCoordinator,"term":$term,"pairing":${pairing != null && pairing?.closed != true}}""",
                        ContentType.Application.Json,
                    )
                }
                // Models imported on this phone (file picker / web upload), copied by the other members.
                get("/models/file/{name}") {
                    val name = call.parameters["name"].orEmpty()
                    val f = modelFile(name)
                    if (f == null) call.respondText("not found", status = io.ktor.http.HttpStatusCode.NotFound)
                    else call.respondFile(f)
                }
                post("/pair") {
                    val w = pairing
                    val resp = if (w == null || !paired) PairResponse(false, "no pairing window open")
                    else {
                        val req = runCatching { TrinityJson.decodeFromString(PairRequest.serializer(), call.receiveText()) }.getOrNull()
                        if (req == null) PairResponse(false, "bad request")
                        else w.handle(req) { grantFor(req) }.also { r ->
                            if (r.ok) { pairing = null; TLog.i(TAG, "paired new device ${req.name}"); event("New device paired: ${req.name}") }
                        }
                    }
                    call.respondText(TrinityJson.encodeToString(PairResponse.serializer(), resp), ContentType.Application.Json)
                }
                // In-app update over the LAN: the APK is public (same file as the GitHub release); the
                // receiving phone checks size, SHA-256 and the signing certificate before installing.
                get("/update/apk") {
                    val f = apkFile()
                    if (f == null || !f.canRead()) call.respondText("not available", status = io.ktor.http.HttpStatusCode.NotFound)
                    else call.respondFile(f)
                }
                webSocket("/link") { handleIncoming(this) }
                extraRoutes()
            }
    }

    /** Resolves a served model file: only user-imported models listed as trinity-peer:// are shared. */
    var modelFile: (String) -> java.io.File? = { null }

    private fun grantFor(req: PairRequest): PairGrant {
        val c = store.current
        val key = SecretBox.open(c.systemKeyEnc) ?: error("no system key")
        val me = selfInfo()
        val known = (members.values.filter { it.deviceId != req.deviceId }.map { KnownMember(it.deviceId, it.name, it.status.addresses, it.port) } +
            KnownMember(me.deviceId, me.name, me.status.addresses, me.port)).distinctBy { it.deviceId }
        return PairGrant(c.systemId, c.systemName, Crypto.enc(key), term, coordinatorId ?: me.deviceId, known, c.system)
    }

    private suspend fun handleIncoming(ws: DefaultWebSocketSession) {
        val codec = this.codec ?: run { ws.close(); return }
        val first = withTimeoutOrNull(5000) { ws.incoming.receive() } as? Frame.Text ?: run { ws.close(); return }
        val hello = codec.open(first.readText())?.let { decode(it) } as? Msg.Hello ?: run {
            TLog.w(TAG, "rejected unauthenticated link"); ws.close(); return
        }
        if (kotlin.math.abs(System.currentTimeMillis() - hello.ts) > 5 * 60_000) { ws.close(); return }
        val peer = Peer(hello.member.deviceId, ws, codec)
        if (!isCoordinator) {
            val coordAddrs = coordinatorId?.let { id -> members[id]?.status?.addresses } ?: emptyList()
            peer.send(Msg.Welcome(PROTOCOL_VERSION, selfInfo(), false, term, coordinatorId, coordAddrs, now()))
            ws.close(); return
        }
        peers[peer.deviceId]?.session?.let { runCatching { it.close() } }
        peers[peer.deviceId] = peer
        members[peer.deviceId] = hello.member.copy(online = true, lastSeen = now())
        rememberMember(hello.member)
        peer.send(Msg.Welcome(PROTOCOL_VERSION, selfInfo(), true, term, store.current.deviceId, selfInfo().status.addresses, now()))
        peer.send(Msg.History(conversation.recent(60)))
        broadcastState()
        event("${hello.member.name} connected")
        try {
            for (f in ws.incoming) {
                if (f !is Frame.Text) continue
                val m = codec.open(f.readText())?.let { decode(it) } ?: continue
                onCoordinatorMessage(peer, m)
            }
        } finally {
            if (peers[peer.deviceId] === peer) {
                peers.remove(peer.deviceId)
                members[peer.deviceId]?.let { members[peer.deviceId] = it.copy(online = false) }
                event("${hello.member.name} disconnected")
                onMemberLost(peer.deviceId)
                broadcastState()
            }
        }
    }

    // ===================================================================== coordinator logic

    private suspend fun onCoordinatorMessage(peer: Peer, m: Msg) {
        when (m) {
            is Msg.Heartbeat -> {
                val wasDraining = members[peer.deviceId]?.status?.draining == true
                members[peer.deviceId] = m.member.copy(online = true, lastSeen = now())
                if (!wasDraining && m.member.status.draining) onMemberLost(peer.deviceId, "draining")
            }
            is Msg.WakeEvent -> onWake(m)
            is Msg.ChatRequest -> if (m.target == null) route(m) else Unit
            is Msg.ChatDelta -> relayDelta(m)
            is Msg.ChatDone -> relayDone(m)
            is Msg.ChatCancel -> cancelRouted(m.reqId)
            is Msg.TurnsAppend -> {
                val fresh = conversation.append(m.turns)
                if (fresh.isNotEmpty()) broadcast(Msg.TurnsAppend(fresh), except = null)
            }
            // timers are merged, never replaced: a member's full config may carry a stale timer list
            is Msg.SetSystemConfig -> applySystemConfigAsCoordinator(
                dev.trinity.core.TimerMerge.merge(m.system.copy(timers = store.current.system.timers, timerGone = store.current.system.timerGone), m.system.timers, m.system.timerGone, now())
            )
            is Msg.TimersMerge -> mergeTimersAsCoordinator(m.timers, m.gone)
            is Msg.VoiceSession -> onSession(m.deviceId, m.active)
            is Msg.Announce -> { broadcast(m, except = null); onAnnounce(m.text) }
            is Msg.Bye -> { peer.session.close() }
            else -> {}
        }
    }

    private suspend fun becomeCoordinator(newTerm: Long, reason: String) = stateMutex.withLock {
        term = maxOf(newTerm, term + if (isCoordinator) 0 else 0)
        isCoordinator = true
        coordinatorId = store.current.deviceId
        upstream?.let { runCatching { it.session.close() } }
        upstream = null
        store.update { it.copy(term = term) }
        TLog.i(TAG, "now coordinator (term $term): $reason")
        event("This device is now the coordinator ($reason)")
        members[store.current.deviceId] = selfInfo().copy(online = true, lastSeen = now())
        publish()
    }

    private suspend fun stepDown(reason: String) = stateMutex.withLock {
        if (!isCoordinator) return@withLock
        isCoordinator = false
        TLog.i(TAG, "stepping down: $reason")
        event("Coordinator role handed over ($reason)")
        peers.values.forEach { runCatching { it.session.close() } }
        peers.clear()
        publish()
    }

    private suspend fun broadcast(m: Msg, except: String?) {
        for ((id, p) in peers) if (id != except) p.send(m)
    }

    private suspend fun broadcastState() {
        if (!isCoordinator) return
        members[store.current.deviceId] = selfInfo().copy(online = true, lastSeen = now())
        val s = Msg.ClusterState(store.current.deviceId, term, members.values.sortedBy { it.name }, store.current.system, now())
        broadcast(s, except = null)
        store.update { c -> c.copy(knownMembers = members.values.map { KnownMember(it.deviceId, it.name, it.status.addresses, it.port) }) }
        publish()
    }

    private suspend fun applySystemConfigAsCoordinator(sys: SystemConfig) {
        val next = sys.copy(version = maxOf(sys.version, store.current.system.version) + 1)
        store.update { it.copy(system = next) }
        broadcastState()
    }

    // ---- arbitration ----
    private class WakeGroup(val events: MutableList<Msg.WakeEvent>, var decidedAt: Long? = null)
    private val wakeLock = Any()
    private var wakeGroup: WakeGroup? = null
    private var sessionOwner: String? = null
    private var sessionSeen = 0L

    private fun onSession(deviceId: String, active: Boolean) = synchronized(wakeLock) {
        if (active && (sessionOwner == null || sessionOwner == deviceId || now() - sessionSeen >= 30_000)) {
            sessionOwner = deviceId
            sessionSeen = now()
        } else if (!active && sessionOwner == deviceId) {
            sessionOwner = null
        }
    }

    /** Tells the coordinator that this device is in a conversation (true) or finished (false). */
    suspend fun voiceSession(active: Boolean) {
        if (!paired) return
        val me = store.current.deviceId
        if (isCoordinator) onSession(me, active) else upstream?.send(Msg.VoiceSession(me, active))
    }

    private suspend fun mergeTimersAsCoordinator(timers: List<dev.trinity.core.SharedTimer>, gone: Map<String, Long>) {
        val cur = store.current.system
        val next = dev.trinity.core.TimerMerge.merge(cur, timers, gone, now())
        if (next.timers != cur.timers || next.timerGone != cur.timerGone) applySystemConfigAsCoordinator(next)
    }

    /** Merges this device's timers and tombstones into the shared config (through the coordinator). */
    suspend fun mergeTimers(timers: List<dev.trinity.core.SharedTimer>, gone: Map<String, Long>) {
        if (isCoordinator || !paired) mergeTimersAsCoordinator(timers, gone)
        else if (upstream?.send(Msg.TimersMerge(timers, gone)) != true) {
            // offline: keep it locally; it is sent again when the link comes back (onConnected)
            store.update { it.copy(system = dev.trinity.core.TimerMerge.merge(it.system, timers, gone, now())) }
        }
    }

    /** Called after this device connected to a coordinator (e.g. to send what changed while offline). */
    @Volatile var onConnected: (suspend () -> Unit)? = null

    private suspend fun onWake(e: Msg.WakeEvent) {
        val window = store.current.system.arbitrationWindowMs.toLong().coerceIn(150, 250)
        var rejection: String? = null
        val group = synchronized(wakeLock) {
            val t = now()
            val owner = sessionOwner
            val previous = wakeGroup
            val decidedAt = previous?.decidedAt
            when {
                owner != null && owner != e.deviceId && t - sessionSeen < 30_000 && members[owner]?.online == true -> {
                    rejection = "busy"
                    null
                }
                previous != null && decidedAt == null -> {
                    previous.events.add(e)
                    null
                }
                decidedAt != null && t - decidedAt < 3000 -> {
                    rejection = "late"
                    null
                }
                else -> WakeGroup(mutableListOf(e)).also { wakeGroup = it }
            }
        }
        rejection?.let { sendWakeResult(e.deviceId, Msg.WakeResult(e.eventId, "", it)) }
        if (group == null) return
        scope.launch {
            delay(window)
            val (events, winner) = synchronized(wakeLock) {
                val events = group.events.toList()
                val winner = Arbitration.pick(events) ?: return@launch
                group.decidedAt = now()
                sessionOwner = winner.deviceId
                sessionSeen = now()
                events to winner
            }
            val session = UUID.randomUUID().toString().take(8)
            TLog.i(TAG, "arbitration: ${events.size} device(s) heard the wake word, winner ${members[winner.deviceId]?.name ?: winner.deviceId}")
            for (event in events) {
                sendWakeResult(event.deviceId, Msg.WakeResult(event.eventId, if (event.eventId == winner.eventId) winner.deviceId else "", session))
            }
        }
    }

    private suspend fun sendWakeResult(to: String, r: Msg.WakeResult) {
        if (to == store.current.deviceId) pendingWakes.remove(r.eventId)?.complete(r.winnerDeviceId == to)
        else peers[to]?.send(r)
    }

    // ---- inference routing ----
    private fun inferenceNodes(requester: String) = members.values.filter { it.online && Role.INFERENCE_WORKER in it.roles }.map {
        InferenceRouter.Node(
            it.deviceId, it.status.llmReady, it.status.draining, it.status.activeRequests, it.status.tokensPerSecond,
            it.status.charging, it.status.temperatureC, it.deviceId == requester,
        )
    }

    private suspend fun route(req: Msg.ChatRequest, prev: Routed? = null) {
        members[store.current.deviceId] = selfInfo().copy(online = true, lastSeen = now())
        val tried = prev?.tried ?: mutableSetOf()
        val node = InferenceRouter.pick(inferenceNodes(req.fromDevice), exclude = tried)
        if (node == null) {
            routed.remove(req.reqId)
            deliverDone(req.fromDevice, Msg.ChatDone(req.reqId, "", 0f, "No device with a loaded model is available"))
            return
        }
        tried += node.deviceId
        val r = prev ?: Routed(req, node.deviceId, tried)
        r.servedBy = node.deviceId
        routed[req.reqId] = r
        TLog.i(TAG, "request ${req.reqId.take(6)} from ${members[req.fromDevice]?.name} -> ${members[node.deviceId]?.name}")
        if (node.deviceId == store.current.deviceId) {
            r.job = scope.launch(Dispatchers.IO) { serveLocally(req) { m -> onCoordinatorLocalResult(m) } }
        } else {
            val ok = peers[node.deviceId]?.send(req.copy(target = node.deviceId)) == true
            if (!ok) onMemberLost(node.deviceId, "unreachable")
        }
    }

    private suspend fun onCoordinatorLocalResult(m: Msg) {
        when (m) {
            is Msg.ChatDelta -> relayDelta(m)
            is Msg.ChatDone -> relayDone(m)
            else -> {}
        }
    }

    private suspend fun relayDelta(m: Msg.ChatDelta) {
        val r = routed[m.reqId] ?: return
        deliver(r.req.fromDevice, m)
    }

    private suspend fun relayDone(m: Msg.ChatDone) {
        val r = routed.remove(m.reqId) ?: return
        deliverDone(r.req.fromDevice, m)
    }

    private suspend fun cancelRouted(reqId: String) {
        val r = routed.remove(reqId) ?: return
        r.job?.cancel()
        if (r.servedBy != store.current.deviceId) peers[r.servedBy]?.send(Msg.ChatCancel(reqId))
    }

    /** A member disconnected or started draining: re-dispatch the requests it was serving. */
    private suspend fun onMemberLost(deviceId: String, why: String = "offline") {
        for (r in routed.values.filter { it.servedBy == deviceId }) {
            TLog.i(TAG, "re-dispatching ${r.req.reqId.take(6)}: ${members[deviceId]?.name} $why")
            deliver(r.req.fromDevice, Msg.ChatReset(r.req.reqId, "moved: ${members[deviceId]?.name ?: deviceId} $why"))
            if (r.tried.size >= 3) { routed.remove(r.req.reqId); deliverDone(r.req.fromDevice, Msg.ChatDone(r.req.reqId, "", 0f, "no node could finish the request")) }
            else route(r.req, r)
        }
        // requests issued by the lost member are dropped
        for (r in routed.values.filter { it.req.fromDevice == deviceId }) cancelRouted(r.req.reqId)
    }

    private suspend fun deliver(to: String, m: Msg) {
        if (to == store.current.deviceId) onMemberSideMessage(m) else peers[to]?.send(m)
    }

    private suspend fun deliverDone(to: String, m: Msg.ChatDone) = deliver(to, m)

    // ===================================================================== serving (any node)

    private val localJobs = ConcurrentHashMap<String, Job>()

    private suspend fun serveLocally(req: Msg.ChatRequest, emit: suspend (Msg) -> Unit) {
        val serve = localServe
        if (serve == null) { emit(Msg.ChatDone(req.reqId, store.current.deviceId, 0f, "no local model")); return }
        try {
            val res = serve(req.messages, req.maxTokens) { d -> emit(Msg.ChatDelta(req.reqId, d)) }
            emit(Msg.ChatDone(req.reqId, store.current.deviceId, res.tokensPerSecond))
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            emit(Msg.ChatDone(req.reqId, store.current.deviceId, 0f, t.message ?: "inference failed"))
        }
    }

    // ===================================================================== member logic

    private suspend fun onMemberSideMessage(m: Msg) {
        when (m) {
            is Msg.ClusterState -> {
                lastCoordinatorContact = now()
                if (m.term >= term && !isCoordinator) { term = m.term; coordinatorId = m.coordinatorId }
                members.clear(); m.members.forEach { members[it.deviceId] = it }
                if (m.system.version > store.current.system.version) store.update { it.copy(system = m.system) }
                store.update { c -> c.copy(term = term, knownMembers = m.members.map { KnownMember(it.deviceId, it.name, it.status.addresses, it.port) }) }
                publish()
            }
            is Msg.History -> conversation.replace(m.turns)
            is Msg.TurnsAppend -> conversation.append(m.turns)
            is Msg.WakeResult -> pendingWakes.remove(m.eventId)?.complete(m.winnerDeviceId == store.current.deviceId)
            is Msg.ChatDelta -> pendingChats[m.reqId]?.onDelta?.invoke(m.text)
            is Msg.ChatReset -> pendingChats[m.reqId]?.onReset?.invoke(m.reason)
            is Msg.ChatDone -> pendingChats.remove(m.reqId)?.done?.complete(m)
            is Msg.ChatRequest -> if (m.target == store.current.deviceId) {
                localJobs[m.reqId] = scope.launch(Dispatchers.IO) {
                    serveLocally(m) { out -> upstream?.send(out) }
                    localJobs.remove(m.reqId)
                }
            }
            is Msg.ChatCancel -> localJobs.remove(m.reqId)?.cancel()
            is Msg.Handover -> {
                term = maxOf(term, m.term)
                if (m.to == store.current.deviceId) becomeCoordinator(m.term, "hand-over")
                else {
                    coordinatorId = m.to
                    pendingHandoverAddrs = m.addresses
                    upstream?.session?.let { runCatching { it.close() } }
                }
            }
            is Msg.Announce -> onAnnounce(m.text)
            else -> {}
        }
    }

    @Volatile private var pendingHandoverAddrs: List<String> = emptyList()
    /** Wait before a phone on battery takes the coordinator role as a fallback (jitter against two at once). */
    private val fallbackAfterMs = 15_000L + kotlin.random.Random.nextLong(0, 6_000)

    private suspend fun mainLoop() {
        var lastBeat = 0L
        var lastNsdCheck = 0L
        val owner = checkNotNull(currentCoroutineContext()[Job])
        while (owner.isActive) {
            try {
                if (!ensureListener(owner)) {
                    delay(5000)
                    continue
                }
                if (!paired) { delay(1000); continue }
                val me = selfInfo()
                val eligible = Role.COORDINATOR in me.roles
                if (isCoordinator) {
                    // planned hand-over when this device may no longer coordinate (portable mode)
                    if (!eligible) {
                        val target = bestOtherCandidate()
                        if (target != null) {
                            val addrs = target.status.addresses
                            TLog.i(TAG, "handing coordinator role to ${target.name}")
                            broadcast(Msg.Handover(target.deviceId, term + 1, addrs), except = null)
                            term += 1
                            coordinatorId = target.deviceId
                            pendingHandoverAddrs = addrs
                            stepDown("this device left its charger")
                        }
                    }
                    if (now() - lastBeat >= 2000) {
                        lastBeat = now()
                        expireMembers()
                        broadcastState()
                    }
                    if (now() - lastNsdCheck >= 5000) {
                        lastNsdCheck = now()
                        checkRivalCoordinators()
                    }
                    delay(250)
                } else {
                    val up = upstream
                    if (up != null && up.session.isActiveSession()) {
                        if (now() - lastBeat >= 2000) {
                            lastBeat = now()
                            if (!up.send(Msg.Heartbeat(me, now()))) runCatching { up.session.close() }
                        }
                        if (now() - lastCoordinatorContact > 8000) {
                            TLog.w(TAG, "coordinator silent for 8 s, reconnecting")
                            runCatching { up.session.close() }
                            upstream = null
                        }
                        delay(250)
                    } else {
                        upstream = null
                        publish()
                        if (!connectToCoordinator()) {
                            val silentFor = now() - lastCoordinatorContact
                            // Portable mode takes the coordinator role away on battery. If every phone that may
                            // coordinate is on battery (common: nobody docked yet), the system would have no
                            // coordinator at all. Then a phone that *wants* the role takes it anyway after a
                            // longer wait; it hands it over as soon as a docked phone shows up (see above).
                            val fallback = !eligible && Role.COORDINATOR in store.current.wantedRoles && silentFor > fallbackAfterMs
                            if (silentFor > 8000 && (eligible || fallback) && noBetterCandidateReachable(me)) {
                                becomeCoordinator(term + 1, if (eligible) "previous coordinator unreachable" else "no docked device can coordinate; taking the role on battery")
                            } else delay(1500)
                        }
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                TLog.w(TAG, "loop error", t)
                delay(2000)
            }
        }
    }

    private fun DefaultWebSocketSession.isActiveSession() = this.isActive

    private fun expireMembers() {
        val t = now()
        for ((id, m) in members) if (id != store.current.deviceId && m.online && t - m.lastSeen > 8000 && peers[id] == null) members[id] = m.copy(online = false)
    }

    private fun bestOtherCandidate(): MemberInfo? {
        val me = store.current.deviceId
        val cands = members.values.filter { it.online && it.deviceId != me && peers.containsKey(it.deviceId) }
        val best = Election.best(cands.map { Election.Candidate(it.deviceId, it.roles, it.status.charging, it.status.ramTotalMb, it.priority) })
        return best?.let { b -> cands.first { it.deviceId == b.deviceId } }
    }

    /** Split-brain protection: yield to a coordinator of the same system with a higher (term, rank). */
    private suspend fun checkRivalCoordinators() {
        val tag = Discovery.systemTag(systemId)
        val me = selfInfo()
        val myCand = Election.Candidate(me.deviceId, me.roles, me.status.charging, me.status.ramTotalMb, me.priority)
        for (d in discovery.found.value.values) {
            if (d.systemTag != tag || !d.coordinator || d.deviceId == me.deviceId) continue
            val other = members[d.deviceId]
            val otherCand = Election.Candidate(d.deviceId, setOf(Role.COORDINATOR), other?.status?.charging ?: true, other?.status?.ramTotalMb ?: 0, other?.priority ?: 0)
            if (Election.shouldYield(term, myCand, d.term, otherCand)) {
                TLog.w(TAG, "second coordinator ${d.deviceName} (term ${d.term}) found; yielding")
                coordinatorId = d.deviceId
                pendingHandoverAddrs = listOf(d.host)
                stepDown("another coordinator has priority")
                return
            }
        }
        // mDNS is unreliable on many phones (Samsung drops multicast), so two coordinators could live on
        // side by side for good, each with its own settings. Ask the known members that are not connected
        // to us directly whether they coordinate too.
        val c = store.current
        val unconnected = c.knownMembers.filter { it.deviceId != me.deviceId && peers[it.deviceId] == null }
        if (unconnected.isEmpty()) return
        val rivals = withContext(Dispatchers.IO) {
            unconnected.flatMap { k -> k.addresses.filter { it.isNotBlank() && it !in me.status.addresses }.map { k to it } }.mapNotNull { (k, host) ->
                runCatching {
                    val conn = java.net.URL("http://$host:${k.port}/info").openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 1200; conn.readTimeout = 1200
                    val body = try { if (conn.responseCode == 200) conn.inputStream.bufferedReader().readText() else "" } finally { conn.disconnect() }
                    val j = org.json.JSONObject(body)
                    if (j.optString("sys") == tag && j.optBoolean("coord") && j.optString("did") == k.deviceId) Triple(k, host, j.optLong("term")) else null
                }.getOrNull()
            }
        }
        for ((k, host, otherTerm) in rivals) {
            val other = members[k.deviceId]
            val otherCand = Election.Candidate(k.deviceId, setOf(Role.COORDINATOR), other?.status?.charging ?: true, other?.status?.ramTotalMb ?: 0, other?.priority ?: 0)
            if (Election.shouldYield(term, myCand, otherTerm, otherCand)) {
                TLog.w(TAG, "second coordinator ${k.name} (term $otherTerm) found at $host without mDNS; yielding")
                coordinatorId = k.deviceId
                pendingHandoverAddrs = listOf(host)
                stepDown("another coordinator has priority")
                return
            }
        }
    }

    /** Before self-promotion: ask every better-ranked known member whether it coordinates or is alive. */
    private suspend fun noBetterCandidateReachable(me: MemberInfo): Boolean {
        val myCand = Election.Candidate(me.deviceId, me.roles, me.status.charging, me.status.ramTotalMb, me.priority)
        val better = members.values.filter { it.deviceId != me.deviceId && Role.COORDINATOR in it.roles }
            .filter { Election.rankOrder.compare(Election.Candidate(it.deviceId, it.roles, it.status.charging, it.status.ramTotalMb, it.priority), myCand) > 0 }
        for (b in better) {
            for (a in b.status.addresses) {
                val alive = withTimeoutOrNull(1500) {
                    runCatching {
                        val c = URL("http://${hostPort(a, b.port)}/info").openConnection() as HttpURLConnection
                        c.connectTimeout = 1200; c.readTimeout = 1200
                        val ok = c.responseCode == 200; c.disconnect(); ok
                    }.getOrDefault(false)
                } ?: false
                if (alive) return false
            }
        }
        return true
    }

    private fun candidateAddresses(): List<Pair<String, Int>> {
        val c = store.current
        val tag = Discovery.systemTag(c.systemId)
        val out = mutableListOf<Pair<String, Int>>()
        pendingHandoverAddrs.forEach { out += it to CLUSTER_PORT }
        discovery.found.value.values.filter { it.systemTag == tag && it.coordinator && it.deviceId != c.deviceId }
            .sortedByDescending { it.term }.forEach { out += it.host to it.port }
        coordinatorId?.let { id -> c.knownMembers.firstOrNull { it.deviceId == id }?.let { k -> k.addresses.forEach { out += it to k.port } } }
        discovery.found.value.values.filter { it.systemTag == tag && it.deviceId != c.deviceId }.forEach { out += it.host to it.port }
        c.remoteHosts.forEach { h -> val p = h.substringAfterLast(':', "").toIntOrNull(); out += h.substringBeforeLast(':').let { if (p == null) h else it } to (p ?: CLUSTER_PORT) }
        c.knownMembers.filter { it.deviceId != c.deviceId }.forEach { k -> k.addresses.forEach { out += it to k.port } }
        return out.distinct().filter { it.first.isNotBlank() && it.first !in DeviceProbe.ipv4Addresses() }
    }

    private suspend fun connectToCoordinator(): Boolean {
        val codec = this.codec ?: return false
        // check all candidates at once with a short TCP connect, so dead addresses (old IPs, mobile
        // data, VPN) don't cost 2.5 s each one after the other; keep the original order among the live ones
        val cands = candidateAddresses().take(12)
        val live = withContext(Dispatchers.IO) {
            kotlinx.coroutines.coroutineScope {
                cands.map { (h, p) ->
                    async {
                        runCatching { java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(h, p), 1200) }; true }.getOrDefault(false)
                    }
                }.map { it.await() }
            }
        }
        for ((host, port) in cands.filterIndexed { i, _ -> live[i] }) {
            val session = withTimeoutOrNull(2500) {
                runCatching { client.webSocketSession(host = host, port = port, path = "/link") }.getOrNull()
            } ?: continue
            val peer = Peer("coordinator", session, codec)
            if (!peer.send(Msg.Hello(PROTOCOL_VERSION, selfInfo(), term, now()))) { runCatching { session.close() }; continue }
            val welcome = withTimeoutOrNull(4000) {
                (session.incoming.receive() as? Frame.Text)?.let { codec.open(it.readText()) }?.let { decode(it) }
            } as? Msg.Welcome
            if (welcome == null) { runCatching { session.close() }; continue }
            if (!welcome.isCoordinator) {
                runCatching { session.close() }
                if (welcome.coordinatorAddresses.isNotEmpty() && welcome.coordinatorId != store.current.deviceId) pendingHandoverAddrs = welcome.coordinatorAddresses
                continue
            }
            upstream = peer
            pendingHandoverAddrs = emptyList()
            coordinatorId = welcome.member.deviceId
            term = maxOf(term, welcome.term)
            lastCoordinatorContact = now()
            members[welcome.member.deviceId] = welcome.member
            TLog.i(TAG, "connected to coordinator ${welcome.member.name} at $host")
            event("Connected to ${welcome.member.name}")
            publish()
            onConnected?.let { cb -> scope.launch { runCatching { cb() }.onFailure { TLog.w(TAG, "onConnected: ${it.message}") } } }
            scope.launch(Dispatchers.IO) {
                try {
                    for (f in session.incoming) {
                        if (f !is Frame.Text) continue
                        val m = codec.open(f.readText())?.let { decode(it) } ?: continue
                        lastCoordinatorContact = now()
                        onMemberSideMessage(m)
                    }
                } finally {
                    if (upstream === peer) {
                        upstream = null
                        TLog.w(TAG, "link to coordinator closed")
                        // pending requests: tell callers so they can fall back
                        pendingChats.keys.toList().forEach { id -> pendingChats.remove(id)?.done?.complete(Msg.ChatDone(id, "", 0f, "link lost")) }
                        publish()
                    }
                }
            }
            return true
        }
        return false
    }

    // ===================================================================== public API used by voice/brain

    /** True if this device should answer the wake word it just heard (coordinated arbitration). */
    suspend fun arbitrate(confidence: Float, levelDb: Float, snrDb: Float, inSession: Boolean): Boolean {
        val c = store.current
        if (!paired) return true
        val leader = isCoordinator
        val link = upstream
        if ((!leader && link == null) || (leader && peers.isEmpty())) {
            // With no score exchange, docked devices use the same remembered roster, not their
            // different views of who is online. Portable use deliberately remains available.
            val portable = c.portableMode && !selfInfo().status.charging
            return Arbitration.allowIsolated(c.deviceId, c.knownMembers.map { it.deviceId }, portable)
        }
        val ev = Msg.WakeEvent(UUID.randomUUID().toString(), c.deviceId, confidence, levelDb, snrDb, now(), inSession, c.priority)
        val d = CompletableDeferred<Boolean>()
        pendingWakes[ev.eventId] = d
        try {
            if (leader) onWake(ev) else if (link?.send(ev) != true) return false
            // The coordinator might have granted another device the turn; never self-elect on timeout.
            return withTimeoutOrNull(1500L) { d.await() } ?: false
        } finally {
            pendingWakes.remove(ev.eventId)
        }
    }

    /** Whether some other online member can serve inference right now. */
    fun otherInferenceOnline(): Boolean = members.values.any {
        it.online && it.deviceId != store.current.deviceId && Role.INFERENCE_WORKER in it.roles && it.status.llmReady && !it.status.draining
    }

    val canUseCluster get() = paired && (isCoordinator || upstream != null)

    /** Runs a chat request on the cluster (load-balanced, re-dispatched on failure). */
    suspend fun chat(messages: List<ChatMessage>, maxTokens: Int, onDelta: suspend (String) -> Unit, onReset: suspend (String) -> Unit): Msg.ChatDone {
        val req = Msg.ChatRequest(UUID.randomUUID().toString(), store.current.deviceId, messages, maxTokens)
        val done = CompletableDeferred<Msg.ChatDone>()
        pendingChats[req.reqId] = PendingChat(onDelta, onReset, done)
        try {
            if (isCoordinator) route(req) else if (upstream?.send(req) != true) return Msg.ChatDone(req.reqId, "", 0f, "not connected")
            return withTimeoutOrNull(180_000) { done.await() } ?: Msg.ChatDone(req.reqId, "", 0f, "timeout")
        } finally {
            if (pendingChats.remove(req.reqId) != null) {
                if (isCoordinator) cancelRouted(req.reqId) else upstream?.send(Msg.ChatCancel(req.reqId))
            }
        }
    }

    suspend fun appendTurns(turns: List<Turn>) {
        conversation.append(turns)
        if (isCoordinator) broadcast(Msg.TurnsAppend(turns), except = null) else upstream?.send(Msg.TurnsAppend(turns))
    }

    suspend fun updateSystemConfig(transform: (SystemConfig) -> SystemConfig) {
        val next = transform(store.current.system)
        if (isCoordinator || !paired) applySystemConfigAsCoordinator(next)
        else {
            store.update { it.copy(system = next) } // optimistic; coordinator confirms with a new version
            upstream?.send(Msg.SetSystemConfig(next))
        }
    }

    suspend fun announce(text: String) {
        val m = Msg.Announce(text, store.current.deviceId)
        if (isCoordinator) broadcast(m, except = null) else upstream?.send(m)
    }

    /** Called by the runtime when local state (roles/power/model) changed, to push it at once. */
    fun nudge() {
        scope.launch {
            val me = selfInfo()
            if (isCoordinator) { members[me.deviceId] = me.copy(online = true, lastSeen = now()); broadcastState() }
            else upstream?.send(Msg.Heartbeat(me, now()))
            publish()
        }
    }

    // ===================================================================== helpers

    private fun advertise() {
        val c = store.current
        discovery.advertise(
            c.deviceId, CLUSTER_PORT,
            mapOf(
                "app" to "trinity", "v" to PROTOCOL_VERSION.toString(), "did" to c.deviceId,
                "name" to c.deviceName, "sys" to Discovery.systemTag(c.systemId), "sysname" to c.systemName,
                "coord" to if (isCoordinator) "1" else "0", "term" to term.toString(),
            )
        )
    }

    private fun rememberMember(m: MemberInfo) {
        store.updateAsync { c -> c.copy(knownMembers = (c.knownMembers.filter { it.deviceId != m.deviceId } + KnownMember(m.deviceId, m.name, m.status.addresses, m.port))) }
    }

    private fun publish() {
        val c = store.current
        val me = selfInfo()
        val list = (members.values.filter { it.deviceId != me.deviceId } + me.copy(online = true, lastSeen = now())).sortedBy { it.name }
        _view.value = _view.value.copy(
            paired = paired, systemName = c.systemName, isCoordinator = isCoordinator,
            coordinatorId = if (isCoordinator) me.deviceId else coordinatorId, term = term, connected = isCoordinator || upstream != null, members = list,
        )
    }

    private fun event(s: String) { _view.value = _view.value.copy(lastEvent = s) }

    private fun decode(s: String): Msg? = runCatching { TrinityJson.decodeFromString(Msg.serializer(), s) }
        .onFailure { TLog.w(TAG, "bad message: ${it.message}") }.getOrNull()

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TAG = "Cluster"
        fun hostPort(h: String, port: Int) = if (h.contains(':') && !h.startsWith("[")) "[$h]:$port" else "$h:$port"
        private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
