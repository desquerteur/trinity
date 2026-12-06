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
import dev.trinity.intelligence.LlamaRuntime
import dev.trinity.memory.ConversationStore
import dev.trinity.models.Downloader
import dev.trinity.models.ModelCatalog
import dev.trinity.update.UpdateManager
import dev.trinity.voice.PiperTts
import dev.trinity.voice.VoicePipeline
import dev.trinity.voice.WhisperStt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    val rpc = dev.trinity.intelligence.RpcWorker(context, scope)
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
        active = { cluster.view.value.isCoordinator },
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
    @Volatile private var onDemandUntil = 0L
    private var started = false
    private val modelMutex = Mutex()
    private var supervisor: Job? = null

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
                llmModel = ls.modelId, llmReady = ls.ready && Role.INFERENCE_WORKER in _roles.value && !draining,
                sttReady = sttReadyNow(), ttsReady = tts.ready,
                tokensPerSecond = brain.lastTokensPerSecond, activeRequests = brain.active.get(), draining = draining,
                addresses = DeviceProbe.ipv4Addresses(),
                rpcPort = if (rpc.running) dev.trinity.intelligence.RpcWorker.PORT else 0,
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
        supervisor = scope.launch { superviseLoop() }
        scope.launch { power.state.collect { recomputeRoles() } }
        scope.launch { store.config.collect { recomputeRoles() } }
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
    private suspend fun superviseLoop() {
        while (scope.isActive) {
            runCatching { reconcile() }.onFailure { TLog.w("Runtime", "reconcile", it) }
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
        // inference: start the model when this device is an inference worker, drain and stop it when not
        val llmSpec = ModelCatalog.byId(sys.llmModelId)
        val view = cluster.view.value
        val mode = if (sys.computeMode == "auto") sys.computeAuto else sys.computeMode
        val combined = mode == "combined" && view.paired && view.connected &&
            Role.INFERENCE_WORKER in roles && c.inference != "external" && rpc.available()
        // Stop the worker only once no llama-server uses it any more (ours or the coordinator's):
        // pulling it away from a running split model makes that llama-server abort.
        val workerInUse = llama.state.value.rpc.isNotEmpty() ||
            view.members.any { it.deviceId != c.deviceId && it.online && it.status.rpcPeers.isNotEmpty() }
        if (!combined && rpc.running && !workerInUse) rpc.stop()
        if (combined && llmSpec != null) {
            // combined compute: every other docked phone lends its RAM/CPU through an RPC worker; only
            // the coordinator runs llama-server. It keeps its own share of the layers on its CPU, read
            // from the memory-mapped model file (no local RPC worker: that copied the share into
            // anonymous memory and got Trinity killed by lmkd on 3.6 GB phones, 0.3.25).
            draining = false
            val otherUsesMyWorker = view.members.any { it.deviceId != c.deviceId && it.online && it.status.rpcPeers.isNotEmpty() }
            if (!view.isCoordinator) rpc.ensureRunning()
            else if (rpc.running && !otherUsesMyWorker) rpc.stop()
            if (view.isCoordinator) {
                if (!ModelCatalog.isInstalled(context, llmSpec)) { downloader.ensure(llmSpec); return }
                val found = rpcWorkers()
                val workers = found.map { it.first }
                val ls = llama.state.value
                if (!ls.loading && (!ls.ready || ls.modelId != llmSpec.id || ls.rpc != workers)) {
                    val file = ModelCatalog.localPath(context, llmSpec)
                    val layers = dev.trinity.intelligence.GgufInfo.blockCount(file)
                    val localFree = DeviceProbe.memInfoMb(context).second.coerceAtLeast(1)
                    val remoteFree = found.sumOf { it.second }.coerceAtLeast(1)
                    // split by free memory, but always keep at least one layer on each side
                    val remote = if (layers <= 1 || workers.isEmpty()) 0
                        else Math.round(layers * remoteFree.toDouble() / (remoteFree + localFree)).toInt().coerceIn(1, layers - 1)
                    TLog.i("Compute", "combined compute: $remote of $layers layers on ${workers.joinToString()} (free ${remoteFree} MB), rest here (free $localFree MB)")
                    val ok = llama.start(llmSpec.id, file, rpc = workers, remoteLayers = remote)
                    if (!ok) {
                        if (workers.isNotEmpty()) combinedFailed = true
                        TLog.w("Compute", "combined start failed; falling back to this phone alone")
                        val alone = fittingModel(llmSpec)
                        if (alone != null) llama.start(alone.id, ModelCatalog.localPath(context, alone))
                    }
                    cluster.nudge()
                }
            } else if (llama.state.value.ready || llama.state.value.loading) {
                // free this phone's RAM for its share of the layers; answers come from the coordinator
                llama.stop(); TLog.i("Compute", "own model unloaded: computing as part of the combined model"); cluster.nudge()
            }
        } else if (Role.INFERENCE_WORKER in roles && c.inference != "external" && llmSpec != null) {
            draining = false
            if (ModelCatalog.isInstalled(context, llmSpec)) {
                // a model too big for this phone alone (e.g. the 3B on 3.6 GB while the other phone is
                // away) runs as the biggest installed model that fits; the system choice stays as it is
                val alone = fittingModel(llmSpec)
                val ls = llama.state.value
                if (alone != null && (!ls.ready || ls.modelId != alone.id || ls.rpc.isNotEmpty())) {
                    if (!ls.loading) { llama.start(alone.id, ModelCatalog.localPath(context, alone)); cluster.nudge() }
                }
            } else downloader.ensure(llmSpec)
        } else if ((llama.state.value.ready || llama.state.value.loading) && System.currentTimeMillis() > onDemandUntil) {
            // portable mode: announce draining so the coordinator re-dispatches running requests, then stop
            if (!draining) { draining = true; cluster.nudge(); delay(1500) }
            llama.stop(); TLog.i("Portable", "local model unloaded to save battery")
            cluster.nudge()
        }
        if (sys.computeMode == "auto" && view.isCoordinator && llmSpec != null && Role.INFERENCE_WORKER in roles && c.inference != "external") autoCompute(llmSpec)
    }

    /**
     * Compute mode "auto", run by the coordinator: measure this phone alone, then all docked phones
     * together, store both speeds in the shared config and keep the faster. A model too big for one
     * phone goes straight to combined. A new phone set or model gets measured again.
     */
    @Volatile private var autoCombinedSince = 0L
    @Volatile private var combinedFailed = false

    private suspend fun autoCompute(spec: dev.trinity.models.ModelSpec) {
        val sys = store.current.system
        val ls = llama.state.value
        if (!ls.ready || ls.loading || ls.modelId != spec.id || brain.active.get() > 0) return
        val me = store.current.deviceId
        val phones = 1 + cluster.view.value.members.count {
            it.deviceId != me && it.online && !it.status.draining && Role.INFERENCE_WORKER in it.roles
        }
        val singleKey = "${spec.id}|single"
        val combinedKey = "${spec.id}|combined$phones"
        val (ramTotal, _) = DeviceProbe.memInfoMb(context)
        val tooBig = spec.ramMb > 0 && spec.ramMb > ramTotal * 0.6
        if (sys.computeAuto == "combined") { if (autoCombinedSince == 0L) autoCombinedSince = System.currentTimeMillis() }
        else { autoCombinedSince = 0L; combinedFailed = false }
        suspend fun choose(next: String, why: String) {
            if (sys.computeAuto == next) return
            TLog.i("Compute", "auto: $next ($why)")
            cluster.updateSystemConfig { it.copy(computeAuto = next) }
        }
        suspend fun record(key: String, tps: Float) {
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

    /**
     * RPC workers for the combined model: this phone's own worker plus every online docked member
     * whose worker answers, sorted so the list (and with it the running model) stays stable.
     */
    private fun rpcWorkers(): List<Pair<String, Long>> {
        val me = store.current.deviceId
        // A worker serves one client at a time: while our llama-server is connected it refuses new
        // connections, so workers already in use count as present without probing them again.
        val inUse = llama.state.value.rpc.toSet()
        fun alive(host: String, port: Int) = "$host:$port" in inUse || dev.trinity.intelligence.RpcWorker.reachable(host, port)
        val others = cluster.view.value.members
            .filter { it.deviceId != me && it.online && it.status.rpcPort > 0 && !it.status.draining && Role.INFERENCE_WORKER in it.roles }
            .mapNotNull { m -> m.status.addresses.firstOrNull { alive(it, m.status.rpcPort) }?.let { "$it:${m.status.rpcPort}" to m.status.ramFreeMb.toLong() } }
            .sortedBy { it.first }
        // this phone computes its own share on its CPU; the others lend theirs through their workers
        return others
    }

    /** Loads the local model on demand (standalone fallback, e.g. carried out of the house). */
    suspend fun ensureLocalModel(): Boolean = modelMutex.withLock {
        if (llama.state.value.ready) { onDemandUntil = System.currentTimeMillis() + 120_000; return true }
        val wanted = ModelCatalog.byId(store.current.system.llmModelId) ?: return false
        if (!ModelCatalog.isInstalled(context, wanted)) return false
        val spec = fittingModel(wanted) ?: return false
        draining = false
        onDemandUntil = System.currentTimeMillis() + 120_000
        return llama.start(spec.id, ModelCatalog.localPath(context, spec))
    }

    /**
     * The model this phone can run alone: [wanted] when it fits in 60 % of its RAM, else the biggest
     * installed LLM that does (0.3.25: starting the 3B alone on a 3.6 GB phone got Trinity killed by
     * lmkd within seconds). Null when nothing fits.
     */
    private fun fittingModel(wanted: dev.trinity.models.ModelSpec): dev.trinity.models.ModelSpec? {
        val (ramTotal, _) = DeviceProbe.memInfoMb(context)
        fun fits(s: dev.trinity.models.ModelSpec) = s.ramMb <= 0 || s.ramMb <= ramTotal * 0.6
        if (fits(wanted)) return wanted
        val alt = ModelCatalog.all
            .filter { it.kind == wanted.kind && it.id != wanted.id && fits(it) && ModelCatalog.isInstalled(context, it) }
            .maxByOrNull { it.ramMb }
        if (lastFitWarn != wanted.id) TLog.w("Compute", "${wanted.id} needs ${wanted.ramMb} MB, too big for this phone alone ($ramTotal MB): " +
            (alt?.let { "using ${it.id}" } ?: "no smaller model installed"))
        lastFitWarn = wanted.id
        return alt
    }
    @Volatile private var lastFitWarn = ""

    fun stop() {
        voice.stop()
        cluster.stop()
        power.stop()
        stt.stop()
        scope.launch { llama.stop() }
        rpc.stop()
        started = false
    }
}
