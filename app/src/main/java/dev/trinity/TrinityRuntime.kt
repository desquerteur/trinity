package dev.trinity

import android.content.Context
import dev.trinity.cluster.ClusterNode
import dev.trinity.cluster.Discovery
import dev.trinity.cluster.MemberInfo
import dev.trinity.core.ConfigStore
import dev.trinity.core.DeviceProbe
import dev.trinity.core.DeviceStatus
import dev.trinity.core.PowerMonitor
import dev.trinity.core.Role
import dev.trinity.core.RolePolicy
import dev.trinity.core.TLog
import dev.trinity.intelligence.Brain
import dev.trinity.intelligence.KvCacheProfile
import dev.trinity.intelligence.LlamaRuntime
import dev.trinity.intelligence.GgufInfo
import dev.trinity.intelligence.ModelStartup
import dev.trinity.intelligence.SplitRecovery
import dev.trinity.intelligence.RpcWorker
import dev.trinity.memory.ConversationStore
import dev.trinity.models.Downloader
import dev.trinity.models.ModelCatalog
import dev.trinity.models.ModelSpec
import dev.trinity.models.ModelKind
import dev.trinity.update.UpdateManager
import dev.trinity.voice.PiperTts
import dev.trinity.voice.VoicePipeline
import dev.trinity.voice.WhisperStt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Wires the engines together on one device and keeps them in line with the device's effective
 * roles. Lives in the Application, independent of any Activity (spec §18); the foreground
 * [dev.trinity.service.TrinityService] keeps the process alive.
 */
class TrinityRuntime(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = ConfigStore(context, scope)
    val power = PowerMonitor(context)
    val net = dev.trinity.core.NetworkMonitor(context).also { it.start() }
    val downloader = Downloader(context, scope, net.state) {
        cluster.view.value.members.filter { it.online && it.deviceId != store.current.deviceId }
            .flatMap { m -> m.status.addresses.map { "http://${ClusterNode.hostPort(it, m.port)}" } }
    }
    val conversation = ConversationStore(context)
    val discovery = Discovery(context)
    val llama = LlamaRuntime(context, scope)
    val rpc = RpcWorker(context, scope)
    val stt = WhisperStt(context, scope)
    val androidStt = dev.trinity.voice.AndroidStt(context)
    /** True when the active speech recognizer can take an utterance now. */
    fun sttReadyNow(): Boolean = (store.current.system.sttEngine != "whisper" && androidStt.available()) || stt.ready
    val tts = PiperTts(context)

    private val _roles = MutableStateFlow<Set<Role>>(emptySet())
    /** Roles this device holds right now (portable mode can change them at any time). */
    val roles: StateFlow<Set<Role>> = _roles

    val cluster = ClusterNode(store, conversation, discovery, scope) { selfInfo() }
    val brain = Brain(store, conversation, cluster, llama, { _roles.value }, { ensureLocalModel() }) {
        store.current.system.mcpServers.filter { it.enabled }.map { Triple(it.id, it.url, cluster.openShared(it.tokenEnc)) }
    }
    val web = dev.trinity.web.WebApi(this)
    private val mdns = dev.trinity.cluster.MdnsResponder(
        hostName = { dev.trinity.web.WebApi.LOCAL_NAME },
        active = { cluster.listening && cluster.view.value.isCoordinator },
        addresses = { net.state.value.lanAddresses.ifEmpty { DeviceProbe.ipv4Addresses() } },
    )

    init {
        cluster.extraRoutes = { web.install(this) }
        cluster.modelFile = { name ->
            // imported models by their peer name, catalog/URL models by file name (not voice archives)
            val spec = ModelCatalog.all.firstOrNull { it.peerFile == name } ?: ModelCatalog.all.firstOrNull { !it.archive && it.fileName == name }
            spec?.let { ModelCatalog.localPath(context, it) }?.takeIf { it.isFile && ModelCatalog.isInstalled(context, spec) }
        }
        ModelCatalog.setCustom(store.current.system.customModels)
        scope.launch { store.config.collect { ModelCatalog.setCustom(it.system.customModels) } }
        mdns.start()
    }

    /**
     * Leaves the Trinity system completely: cluster membership, role, keys and peers are forgotten,
     * the background service stops and the app returns to setup (create or join again).
     */
    suspend fun leaveSystem() {
        TLog.i("Runtime", "leaving the system")
        cluster.leave()
        store.update { it.copy(onboarded = false) }
        runCatching { context.startService(android.content.Intent(context, dev.trinity.service.TrinityService::class.java).setAction(dev.trinity.service.TrinityService.ACTION_STOP)) }
            .onFailure { stop() }
    }
    val voice = VoicePipeline(context, store, cluster, brain, stt, androidStt, tts, scope) { store.current.onboarded }
    val updates = UpdateManager(context, scope, { store.current.system.updateChannel == "prerelease" }, { cluster.view.value.members }, { store.current.deviceId })
    val timers = dev.trinity.timers.TimerManager(context, scope, { store.current.system.language }, { store.current.system.assistantName })
    val nameTraining = dev.trinity.voice.name.NameTraining(context, store, cluster, tts, voice)

    val voiceSettings = dev.trinity.settings.VoiceSettings(this)

    init {
        brain.localCommand = { timers.handle(it) }
        brain.settingsCommand = { voiceSettings.handle(it) }
        voice.ensureWhisper = {
            val spec = ModelCatalog.byId(store.current.system.sttModelId)
            if (spec != null && ModelCatalog.isInstalled(context, spec) && stt.available()) stt.start(ModelCatalog.localPath(context, spec)) else false
        }
        timers.ringer = { _, text -> voice.ring(text) }
        timers.stopper = { voice.stopRing() }
        // 0.3.30: timers belong to the whole system – merged through the coordinator, tombstones for
        // deletes and stops, re-sent after a reconnect
        timers.push = { t, g -> cluster.mergeTimers(t, g) }
        cluster.onConnected = { timers.resync() }
        scope.launch {
            store.config.map { it.system.timers to it.system.timerGone }.distinctUntilChanged()
                .collect { (t, g) -> runCatching { timers.onSystem(t, g) }.onFailure { TLog.w("Timer", "sync in: ${it.message}") } }
        }
    }

    private val _portableEvent = MutableStateFlow("")
    val portableEvent: StateFlow<String> = _portableEvent

    @Volatile private var draining = false
    /** Model loaded on demand (standalone fallback) stays loaded until this time. */
    private var onDemandUntil = 0L
    private var onDemandPolicy: ModelPolicy? = null
    @Volatile private var started = false
    private var supervisor: Job? = null

    private data class Worker(val id: String, val addresses: List<String>, val port: Int)
    private data class ModelPolicy(
        val systemId: String,
        val enabled: Boolean,
        val wanted: ModelSpec?,
        val computeMode: String,
        val mode: String,
        val kvCacheProfile: KvCacheProfile,
        val worker: Boolean,
        val combined: Boolean,
        val follower: Boolean,
        val term: Long,
        val peers: List<Worker>,
    )
    private data class ModelPlan(val policy: ModelPolicy, val spec: ModelSpec, val split: Boolean)
    private val splitRecovery = SplitRecovery<ModelPlan>(::now) // protected by modelStartup
    private val modelStartup = ModelStartup<ModelPlan>(
        CoroutineScope(scope.coroutineContext + Dispatchers.IO),
        invalidate = { splitRecovery.invalidateServing(); llama.invalidate() },
        stop = llama::stop,
        ready = { plan ->
            splitRecovery.ready(plan, llama.state.value.ready, llama.running, brain.active.get())
        },
        valid = { plan -> modelPolicy() == plan.policy },
        onError = { TLog.w("Compute", "model lifecycle", it) },
        start = ::startModel,
    )

    private fun now() = android.os.SystemClock.elapsedRealtime()

    fun selfInfo(): MemberInfo {
        val c = store.current
        val p = power.state.value
        val (tot, free) = DeviceProbe.memInfoMb(context)
        val ls = llama.state.value
        return MemberInfo(
            deviceId = c.deviceId, name = c.deviceName.ifBlank { DeviceProbe.modelName() }, room = c.room,
            roles = _roles.value, priority = c.priority,
            status = DeviceStatus(
                model = DeviceProbe.modelName(), androidSdk = android.os.Build.VERSION.SDK_INT,
                cpuVariant = DeviceProbe.cpuVariant, cores = DeviceProbe.cores(), bigCores = DeviceProbe.bigCores(),
                ramTotalMb = tot, ramFreeMb = free, storageFreeMb = DeviceProbe.storageFreeMb(context),
                batteryPercent = p.batteryPercent, charging = p.charging, temperatureC = p.temperatureC,
                cpuLoad = DeviceProbe.cpuLoad(),
                llmModel = ls.modelId, llmReady = ls.ready && llama.running && Role.INFERENCE_WORKER in _roles.value && !draining,
                sttReady = sttReadyNow(), ttsReady = tts.ready,
                tokensPerSecond = brain.lastTokensPerSecond, activeRequests = brain.active.get(), draining = draining,
                addresses = DeviceProbe.ipv4Addresses(),
                rpcPort = if (rpc.running) RpcWorker.PORT else 0,
                rpcPeers = ls.rpc,
                appVersionCode = updates.versionCode, appVersionName = updates.versionName,
                apkSha256 = updates.ownApkSha256, apkSize = updates.ownApkSize,
            ),
        )
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        TLog.i("Runtime", "start on ${DeviceProbe.modelName()} (${DeviceProbe.cpuVariant}, ${DeviceProbe.cores()} cores)")
        power.start()
        cluster.localServe = { msgs, max, onDelta -> brain.serveLocal(msgs, max, onDelta) }
        cluster.onAnnounce = { voice.announce(it) }
        cluster.apkFile = { updates.ownApk() }
        cluster.start()
        recomputeRoles()
        supervisor = scope.launch {
            launch(Dispatchers.IO) { superviseLoop("model", ::reconcileModel) }
            launch { llama.state.collect { cluster.nudge() } }
            launch { power.state.collect { recomputeRoles() } }
            launch { store.config.collect { recomputeRoles() } }
            superviseLoop("runtime", ::reconcile)
        }
        voice.start()
        updates.start()
        timers.start()
    }

    /** Applies portable mode: effective roles from wanted roles, power state and the cluster. */
    fun recomputeRoles() {
        val c = store.current
        val p = power.state.value
        val next = RolePolicy.effectiveRoles(c.wantedRoles, c.portableMode, p, cluster.otherInferenceOnline(), c.portableLocalInferenceMinBattery)
        val prev = _roles.value
        if (next == prev) return
        _roles.value = next
        if (prev.isNotEmpty()) {
            val msg = when {
                Role.INFERENCE_WORKER in prev && Role.INFERENCE_WORKER !in next -> "Off the charger: this phone is now a voice satellite; answers come from the other Trinity devices."
                Role.INFERENCE_WORKER !in prev && Role.INFERENCE_WORKER in next -> "Back on the charger: this phone computes answers again."
                Role.COORDINATOR in prev && Role.COORDINATOR !in next -> "Coordinator role handed to a docked device."
                else -> "Roles: ${next.joinToString { it.name.lowercase() }}"
            }
            _portableEvent.value = msg
            TLog.i("Portable", "roles ${prev.map { it.name }} -> ${next.map { it.name }} (charging=${p.charging}, battery=${p.batteryPercent}%)")
        }
        cluster.nudge()
    }

    /** Keeps models and native servers in line with the roles. */
    private suspend fun superviseLoop(name: String, reconcile: suspend () -> Unit) {
        while (currentCoroutineContext().isActive) {
            try {
                reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TLog.w("Runtime", "reconcile $name", e)
            }
            delay(3000)
        }
    }

    private suspend fun reconcile() {
        val c = store.current
        if (!c.onboarded) return
        val roles = _roles.value
        // 0.3.4 migration: the coordinator (or a lone device) carries its old per-device look and
        // voice settings over into the shared system config once, so nobody loses their choices.
        if (!c.system.sharedSeeded && (cluster.view.value.isCoordinator || c.systemId.isEmpty())) {
            cluster.updateSystemConfig {
                it.copy(
                    speechRate = c.speechRate, followUpSeconds = c.followUpSeconds, eyeColor = c.eyeColor,
                    eyeShape = c.eyeShape, animationSpeed = c.animationSpeed, standby = c.standby,
                    standbyAfterSeconds = c.standbyAfterSeconds, nightMode = c.nightMode,
                    updateChannel = c.updateChannel, sharedSeeded = true,
                )
            }
        }
        // 0.3.27: trainings from 0.3.19–0.3.26 could be calibrated to the 0.99 cap, above anything the
        // user's own voice reaches (Noriel's live "Luna" scored 0.94). Bring those to a usable 0.92 once.
        if (cluster.view.value.isCoordinator && store.current.system.nameEnabled && store.current.system.nameThreshold >= 0.985f) {
            TLog.w("Name", "threshold ${store.current.system.nameThreshold} from an older calibration is out of reach; using 0.92")
            cluster.updateSystemConfig { it.copy(nameThreshold = 0.92f) }
        }
        val sys = store.current.system
        // speech models: every voice satellite needs STT + TTS locally (audio never leaves the device)
        if (Role.VOICE_SATELLITE in roles || Role.STANDALONE in roles) {
            ModelCatalog.byId(sys.sttModelId)?.let { spec ->
                // Whisper stays out of RAM while the system recognizer does the work (0.3.25); it loads
                // on demand if that one fails (voice.ensureWhisper)
                val whisperNeeded = sys.sttEngine == "whisper" || !androidStt.available()
                if (ModelCatalog.isInstalled(context, spec)) { if (whisperNeeded && !stt.ready && stt.available()) stt.start(ModelCatalog.localPath(context, spec)) }
                else downloader.ensure(spec)
            }
            ModelCatalog.byId(sys.voiceId)?.let { spec ->
                if (ModelCatalog.isInstalled(context, spec)) tts.load(ModelCatalog.localPath(context, spec), spec.id)
                else downloader.ensure(spec)
            }
        }
        val llmSpec = ModelCatalog.byId(sys.llmModelId)
        if (sys.computeMode == "auto" && cluster.view.value.isCoordinator && llmSpec != null &&
            Role.INFERENCE_WORKER in roles && c.inference != "external") autoCompute(llmSpec)
    }

    /**
     * Compute mode "auto", run by the coordinator: measure this phone alone, then all docked phones
     * together, store both speeds in the shared config and keep the faster. A model too big for one
     * phone goes straight to combined. A new phone set or model gets measured again.
     */
    @Volatile private var autoCombinedSince = 0L

    private suspend fun autoCompute(spec: dev.trinity.models.ModelSpec) {
        val sys = store.current.system
        val ls = llama.state.value
        if (!ls.ready || !llama.running || ls.modelId != spec.id || brain.active.get() > 0) return
        val policy = modelPolicy()
        if (!policy.enabled || !policy.worker || policy.wanted != spec || policy.computeMode != "auto") return
        val combinedFailed = synchronized(modelStartup) {
            modelPlan(policy, onDemand = false)?.let { splitRecovery.attempted(it) } == true
        }
        fun stillCurrent() = modelPolicy() == policy && llama.state.value === ls
        val me = store.current.deviceId
        val phones = 1 + cluster.view.value.members.count {
            it.deviceId != me && it.online && !it.status.draining && Role.INFERENCE_WORKER in it.roles
        }
        val singleKey = "${spec.id}|single"
        val combinedKey = "${spec.id}|combined$phones"
        val (ramTotal, _) = DeviceProbe.memInfoMb(context)
        val tooBig = spec.ramMb > 0 && spec.ramMb > ramTotal * 0.6
        if (sys.computeAuto == "combined") { if (autoCombinedSince == 0L) autoCombinedSince = System.currentTimeMillis() }
        else autoCombinedSince = 0L
        suspend fun choose(next: String, why: String) {
            if (sys.computeAuto == next || !stillCurrent()) return
            TLog.i("Compute", "auto: $next ($why)")
            cluster.updateSystemConfig { it.copy(computeAuto = next) }
        }
        suspend fun record(key: String, tps: Float) {
            if (!stillCurrent()) return
            TLog.i("Compute", "auto: measured $key = ${"%.2f".format(tps)} tok/s")
            cluster.updateSystemConfig { it.copy(computeBench = it.computeBench + (key to tps)) }
        }
        when {
            phones < 2 -> choose("single", "no other phone to share with")
            tooBig && sys.computeAuto != "combined" -> choose("combined", "model needs ${spec.ramMb} MB, this phone has $ramTotal MB")
            tooBig -> if (ls.rpc.size == phones - 1 && combinedKey !in sys.computeBench) record(combinedKey, llama.benchmark())
            sys.computeAuto == "single" && ls.rpc.isEmpty() && singleKey !in sys.computeBench ->
                record(singleKey, llama.benchmark())
            sys.computeAuto == "single" && combinedKey !in sys.computeBench ->
                choose("combined", "measuring $phones phones together")
            // the combined start fell back to this phone alone: combined does not work with this set
            // (the other phones need a moment to start their workers, so only a real failed start or
            // three minutes without workers count)
            sys.computeAuto == "combined" && ls.rpc.isEmpty() && combinedKey !in sys.computeBench &&
                (combinedFailed || System.currentTimeMillis() - autoCombinedSince > 180_000) -> record(combinedKey, 0f)
            sys.computeAuto == "combined" && ls.rpc.size == phones - 1 && combinedKey !in sys.computeBench ->
                record(combinedKey, llama.benchmark())
            singleKey in sys.computeBench && combinedKey in sys.computeBench -> {
                val single = sys.computeBench.getValue(singleKey)
                val together = sys.computeBench.getValue(combinedKey)
                // combined must be clearly faster to be worth the Wi-Fi traffic and the extra phone
                if (together > single * 1.1f) choose("combined", "%.1f vs %.1f tok/s".format(together, single))
                else choose("single", "%.1f vs %.1f tok/s together".format(single, together))
            }
        }
    }

    /** Only launch-relevant metadata: heartbeats and fluctuating free RAM must not restart a load. */
    private fun modelPolicy(): ModelPolicy {
        val c = store.current
        val view = cluster.view.value
        val worker = Role.INFERENCE_WORKER in _roles.value
        val enabled = started && c.onboarded && c.inference != "external"
        val mode = if (c.system.computeMode == "auto") c.system.computeAuto else c.system.computeMode
        val combined = enabled && worker && mode == "combined" && view.paired && view.connected && rpc.available()
        val peers = if (combined && view.isCoordinator) view.members
            .filter { it.deviceId != c.deviceId && it.online && !it.status.draining &&
                Role.INFERENCE_WORKER in it.roles && it.status.rpcPort > 0 && it.status.addresses.isNotEmpty() }
            .map { Worker(it.deviceId, it.status.addresses.distinct().sorted(), it.status.rpcPort) }
            .sortedBy { it.id }
        else emptyList()
        val wanted = ModelCatalog.byId(c.system.llmModelId)?.takeIf { spec ->
            spec.kind == ModelKind.LLM && (!spec.custom || c.system.customModels.any {
                it.id == spec.id && it.url == spec.url && it.sizeBytes == spec.sizeBytes && it.sha256 == spec.sha256
            })
        }
        return ModelPolicy(c.systemId, enabled, wanted, c.system.computeMode, mode,
            KvCacheProfile.effective(c.kvCacheProfile, c.system.computeMode), worker, combined, combined && !view.isCoordinator, if (combined) view.term else 0L, peers)
    }

    private fun modelPlan(policy: ModelPolicy, onDemand: Boolean): ModelPlan? {
        val wanted = policy.wanted ?: return null
        // A connected combined follower lends its RAM to the coordinator. Do not start a
        // standalone model on top of that lease; a portable/disconnected phone is not a follower.
        if (!policy.enabled || policy.follower || !ModelCatalog.isInstalled(context, wanted)) return null
        if (!policy.worker && !onDemand) return null
        val split = policy.peers.isNotEmpty()
        val spec = if (split) wanted else fittingModel(wanted) ?: return null
        return ModelPlan(policy, spec, split)
    }

    private fun reconcileModel() {
        synchronized(modelStartup) {
            val policy = modelPolicy()
            if (onDemandPolicy != policy) onDemandPolicy = null
            val demand = onDemandPolicy == policy
            val plan = modelPlan(policy, demand)
            val keep = plan != null && (policy.worker ||
                demand && (now() < onDemandUntil || modelStartup.pending(plan)))
            if (keep) {
                draining = false
                modelStartup.request(plan)
            } else {
                val drain = !policy.worker && policy.enabled && llama.state.value.ready && !draining
                if (drain) draining = true
                modelStartup.request(null) { if (drain) delay(1500) }
                if (policy.enabled && policy.worker && !policy.follower) {
                    policy.wanted?.let { if (!ModelCatalog.isInstalled(context, it)) downloader.ensure(it) }
                }
            }
        }
        reconcileRpcWorker()
    }

    @Synchronized
    private fun reconcileRpcWorker() {
        if (!started) return
        val policy = modelPolicy()
        val me = store.current.deviceId
        val leased = llama.state.value.rpc.isNotEmpty() ||
            cluster.view.value.members.any { it.deviceId != me && it.online && it.status.rpcPeers.isNotEmpty() }
        val wasRunning = rpc.running
        if (policy.follower && policy.wanted != null) rpc.ensureRunning()
        else if (wasRunning && !leased) rpc.stop()
        if (wasRunning != rpc.running) cluster.nudge()
    }

    private suspend fun startModel(plan: ModelPlan, publish: (() -> Unit) -> Boolean): Boolean {
        var attemptSplit = false
        if (!publish {
            splitRecovery.select(plan)
            attemptSplit = splitRecovery.shouldAttemptSplit(plan)
        }) return false
        suspend fun startLocal(spec: ModelSpec): Boolean {
            val file = ModelCatalog.localPath(context, spec)
            val requested = plan.policy.kvCacheProfile
            var ok = llama.start(spec.id, file, cacheProfile = requested,
                disableReasoning = spec.disableReasoning, publish = publish)
            if (!ok && requested != KvCacheProfile.DEFAULT && publish {}) {
                TLog.w("Compute", "KV profile ${requested.id} unavailable; retrying with default")
                ok = llama.start(spec.id, file, disableReasoning = spec.disableReasoning, publish = publish)
            }
            if (ok) publish {
                if (onDemandPolicy == plan.policy) onDemandUntil = now() + 120_000L
                splitRecovery.localReady(plan)
            }
            return ok
        }
        if (!plan.split) {
            if (startLocal(plan.spec)) return true
            if (!plan.spec.experimental || !publish {}) return false
            val alternate = fittingModel(plan.spec, skipWanted = true) ?: return false
            TLog.w("Compute", "experimental model unavailable; trying installed ${alternate.id}")
            return startLocal(alternate)
        }
        // A dead previously-ready split must not spend another split health timeout before local
        // recovery. The same plan is quarantined briefly; never run its oversized model alone.
        if (!attemptSplit) {
            TLog.w("Compute", "combined plan in backoff; recovering locally before retry")
            return fittingModel(plan.spec)?.let { startLocal(it) } ?: false
        }
        val members = cluster.view.value.members.associateBy { it.deviceId }
        // Probe only when starting a new process. Probing a serving one-client worker can get a
        // false negative; its advertised identity/eligibility remains part of the current plan.
        val found = plan.policy.peers.mapNotNull { peer ->
            val host = peer.addresses.firstOrNull {
                currentCoroutineContext().ensureActive()
                RpcWorker.reachable(it, peer.port)
            } ?: return@mapNotNull null
            "$host:${peer.port}" to (members[peer.id]?.status?.ramFreeMb ?: 0L)
        }.sortedBy { it.first }
        val workers = found.map { it.first }
        if (workers.isNotEmpty()) {
            val file = ModelCatalog.localPath(context, plan.spec)
            val layers = GgufInfo.blockCount(file)
            val localFree = DeviceProbe.memInfoMb(context).second.coerceAtLeast(1)
            val remoteFree = found.sumOf { it.second }.coerceAtLeast(1)
            val remote = if (layers <= 1) 0
                else Math.round(layers * remoteFree.toDouble() / (remoteFree + localFree)).toInt().coerceIn(1, layers - 1)
            TLog.i("Compute", "combined compute: $remote of $layers layers on ${workers.joinToString()} (free ${remoteFree} MB), rest here (free $localFree MB)")
            if (llama.start(plan.spec.id, file, rpc = workers, remoteLayers = remote,
                    disableReasoning = plan.spec.disableReasoning, publish = publish)
            ) return publish { splitRecovery.servingSplit(plan) }
        }
        // Publish failure/fallback only for this still-current plan, not for cancelled/stale RPC work.
        if (!publish { splitRecovery.splitFailed(plan, workers.isNotEmpty()) }) return false
        TLog.w("Compute", "combined start unavailable; falling back to this phone alone")
        return fittingModel(plan.spec)?.let { startLocal(it) } ?: false
    }

    /** Joins the current automatic startup, or leases a standalone load when portable. */
    suspend fun ensureLocalModel(): Boolean {
        val (plan, result) = synchronized(modelStartup) {
            val policy = modelPolicy()
            val plan = modelPlan(policy, onDemand = true) ?: return false
            if (!policy.worker) {
                onDemandPolicy = policy
                onDemandUntil = now() + 120_000L
            }
            draining = false
            plan to modelStartup.request(plan)
        }
        if (!result.await()) return false
        return synchronized(modelStartup) {
            modelStartup.isCurrent(result) && modelPolicy() == plan.policy && llama.state.value.ready && llama.running
        }
    }

    /**
     * The model this phone can run alone: [wanted] when it fits in 60 % of its RAM, else the biggest
     * installed LLM that does (0.3.25: starting the 3B alone on a 3.6 GB phone got Trinity killed by
     * lmkd within seconds). Null when nothing fits.
     */
    private fun fittingModel(wanted: ModelSpec, skipWanted: Boolean = false): ModelSpec? {
        val (ramTotal, _) = DeviceProbe.memInfoMb(context)
        fun estimate(s: ModelSpec) = ModelCatalog.estimatedRamMb(context, s)
        fun fits(s: ModelSpec) = estimate(s)?.let { it > 0 && it <= ramTotal * 0.6 } == true
        if (!skipWanted && fits(wanted) && ModelCatalog.isInstalled(context, wanted)) return wanted
        val alt = ModelCatalog.all
            .filter { it.kind == wanted.kind && it.id != wanted.id && !it.experimental && fits(it) && ModelCatalog.isInstalled(context, it) }
            .maxByOrNull { estimate(it) ?: 0L }
        if (skipWanted) return alt
        if (lastFitWarn != wanted.id) TLog.w("Compute", "${wanted.id} estimated RAM ${estimate(wanted) ?: "unknown"} MB, not safe for this phone alone ($ramTotal MB): " +
            (alt?.let { "using ${it.id}" } ?: "no smaller model installed"))
        lastFitWarn = wanted.id
        return alt
    }
    @Volatile private var lastFitWarn = ""

    @Synchronized
    fun stop() {
        started = false
        supervisor?.cancel()
        supervisor = null
        synchronized(modelStartup) {
            onDemandPolicy = null
            onDemandUntil = 0
            draining = false
            modelStartup.request(null)
        }
        voice.stop()
        cluster.stop()
        power.stop()
        stt.stop()
        rpc.stop()
    }
}
