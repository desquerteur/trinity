package dev.trinity.core

import kotlinx.serialization.Serializable

/** Roles a device can take; one device may hold several at once (spec §3). */
@Serializable
enum class Role { VOICE_SATELLITE, INFERENCE_WORKER, COORDINATOR, API_HOST, STANDALONE }

/**
 * Settings shared by every device of one Trinity system (one identity). The coordinator owns
 * them and pushes them to all members; [version] increases with every change.
 */
@Serializable
data class SystemConfig(
    val version: Long = 0,
    val assistantName: String = "Trinity",
    val personality: String = DEFAULT_PERSONALITY,
    val language: String = "de",
    val voiceId: String = "de_DE-kerstin-low",
    val wakeWord: String = "hey_jarvis",
    val llmModelId: String = "qwen2.5-1.5b-instruct-q4_k_m",
    val sttModelId: String = "whisper-base-q5_1",
    /** "android" = system recognizer (Google, streamed partial words; default), "whisper" = local whisper.cpp. Whisper is always the fallback. */
    val sttEngine: String = "android",
    val memoryEnabled: Boolean = true,
    val arbitrationWindowMs: Int = 400,
    /** User-added models (own GGUF / whisper ggml), downloaded by every device from [CustomModel.url]. */
    val customModels: List<CustomModel> = emptyList(),
    /** MCP servers (Streamable HTTP) whose tools the assistant may call. */
    val mcpServers: List<McpServer> = emptyList(),
    /** sha256(salt + PIN) protecting the web UI; empty = no PIN. */
    val webPinHash: String = "",
    // --- shared by all devices since 0.3.4 (were per device before) ---
    val speechRate: Float = 1.0f,
    val followUpSeconds: Int = 6,
    val eyeColor: Long = 0xFF5EE7FF,
    val eyeShape: String = "soft", // soft | round | narrow
    val animationSpeed: Float = 1.0f,
    val standby: String = "eyes_dim", // eyes | eyes_dim | black | clock | clock_date
    val standbyAfterSeconds: Int = 90,
    val nightMode: Boolean = true,
    /** Update channel: "prerelease" (default while Trinity is 0.x) or "stable". */
    val updateChannel: String = "prerelease",
    /** True once the coordinator copied its old per-device values into the fields above. */
    val sharedSeeded: Boolean = false,
    /** Optional SearXNG instance for web research (JSON API); empty = DuckDuckGo, no key needed. */
    val searchUrl: String = "",
    /**
     * "auto" (default): the coordinator measures one phone against all phones together and uses the faster;
     * "single": each docked phone runs its own copy of the model; "combined": all phones compute one model together (llama.cpp RPC).
     */
    val computeMode: String = "auto",
    /** What "auto" currently uses: "single" or "combined" (set by the coordinator). */
    val computeAuto: String = "single",
    /** Measured generation speed in tokens/s: "<model>|single" and "<model>|combined<N phones>". */
    val computeBench: Map<String, Float> = emptyMap(),
    // --- name training (0.3.19): react to the assistant's name, trained with the user's voice ---
    val nameEnabled: Boolean = false,
    /** Base64 float32 unit embeddings (96 dims) from the user's takes; shared by all devices. */
    val nameTemplates: List<String> = emptyList(),
    /** Calibrated similarity threshold; [nameSensitivity] (-0.05..0.05, + = more sensitive) shifts it. */
    val nameThreshold: Float = 0f,
    val nameSensitivity: Float = 0f,
    /** The trained word (normally the assistant's name) and when it was trained. */
    val nameWord: String = "",
    val nameTrainedAt: Long = 0,
    /** Timers, alarms and reminders of the whole system (0.3.30); [timerGone]: id -> when it was deleted or stopped. */
    val timers: List<SharedTimer> = emptyList(),
    val timerGone: Map<String, Long> = emptyMap(),
) {
    companion object {
        const val DEFAULT_PERSONALITY =
            "You are {name}, a friendly, calm and concise voice assistant that lives on several phones " +
                "in one home. You are one single personality, even though you speak through different devices. " +
                "Answer in the language the user speaks. Keep spoken answers short (one to three sentences) " +
                "unless the user asks for detail. Never use markdown, lists or emojis - your answer is read aloud."
    }
}

/** A timer, alarm or reminder shared by all phones of a system. */
@Serializable
data class SharedTimer(
    val id: String, val kind: String, val label: String = "", val fireAt: Long,
    val durationMs: Long = 0, val createdAt: Long = 0,
)

object TimerMerge {
    private const val KEEP_GONE_MS = 2 * 24 * 3_600_000L
    /** Past this, a fired item is dropped from the shared list (ring time plus a margin). */
    const val KEEP_FIRED_MS = 10 * 60_000L

    /**
     * Union of both sides' timers minus every tombstone; tombstones keep the newest time per id and
     * expire after two days. Order-independent and idempotent, so any phone's view can be merged in.
     */
    fun merge(base: SystemConfig, timers: List<SharedTimer>, gone: Map<String, Long>, now: Long): SystemConfig {
        val g = HashMap(base.timerGone)
        gone.forEach { (k, v) -> if (v > (g[k] ?: 0L)) g[k] = v }
        val keptGone = g.filterValues { now - it < KEEP_GONE_MS }
        val t = (base.timers + timers).distinctBy { it.id }
            .filter { it.id !in keptGone && now - it.fireAt < KEEP_FIRED_MS }
            .sortedBy { it.fireAt }
        return base.copy(timers = t, timerGone = keptGone)
    }
}

/** Per-device settings (never synced). */
@Serializable
data class DeviceConfig(
    val onboarded: Boolean = false,
    val deviceId: String = "",
    val deviceName: String = "",
    val room: String = "",
    /** Roles the user wants this device to have; the effective roles also depend on power state. */
    val wantedRoles: Set<Role> = setOf(Role.VOICE_SATELLITE, Role.INFERENCE_WORKER, Role.COORDINATOR, Role.STANDALONE),
    /** Portable mode (spec addendum): keep running off the charger and switch roles automatically. */
    val portableMode: Boolean = true,
    /** On battery, keep local inference only if no other inference node is online and battery is at least this. */
    val portableLocalInferenceMinBattery: Int = 40,
    val wakeSensitivity: Float = 0f,
    val priority: Int = 0,
    val followUpSeconds: Int = 6,
    val speechRate: Float = 1.0f,
    val muted: Boolean = false,
    val inference: String = "auto", // auto | local | cluster | external
    /** Local llama-server cache override; active only in explicit single compute mode. */
    val kvCacheProfile: String = "default",
    val externalBaseUrl: String = "",
    val externalModel: String = "",
    val externalApiKeyEnc: String = "",
    val eyeColor: Long = 0xFF5EE7FF,
    val eyeShape: String = "soft", // soft | round | narrow
    val animationSpeed: Float = 1.0f,
    val brightness: Float = 1.0f,
    val orientation: String = "auto", // auto | portrait | landscape
    val standby: String = "eyes_dim", // eyes | eyes_dim | black | clock | clock_date
    val standbyAfterSeconds: Int = 90,
    val nightMode: Boolean = true,
    val keepScreenOn: Boolean = true,
    /** Kiosk (lock task): Trinity stays pinned on screen. Needs device owner; per device. */
    val kiosk: Boolean = false,
    /** Extra coordinator addresses (host:port), e.g. Tailscale IPs, tried when mDNS finds nothing. */
    val remoteHosts: List<String> = emptyList(),
    /** Update channel: "prerelease" (default while Trinity is 0.x) or "stable". */
    val updateChannel: String = "prerelease",
    // --- membership (set by pairing) ---
    val systemId: String = "",
    val systemName: String = "",
    val systemKeyEnc: String = "",
    val term: Long = 0,
    val knownMembers: List<KnownMember> = emptyList(),
    val system: SystemConfig = SystemConfig(),
)

/**
 * A model the user added. [url] is https://… or `trinity-peer://<file>` for a file imported on one
 * phone, which the others then copy from that phone over the LAN. Empty [sha256] / 0 [sizeBytes]
 * means "unknown": the download then trusts the server's length and records the hash it computed.
 */
@Serializable
data class CustomModel(
    val id: String,
    val kind: String, // LLM | STT
    val title: String,
    val url: String,
    val sha256: String = "",
    val sizeBytes: Long = 0,
)

@Serializable
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    /** Bearer token, sealed with the system key so it can travel to all members. */
    val tokenEnc: String = "",
)

/** Last known reachability of another member, used to find the coordinator again after failures. */
@Serializable
data class KnownMember(
    val deviceId: String,
    val name: String,
    val addresses: List<String>,
    val port: Int,
)
