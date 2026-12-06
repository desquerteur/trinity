package dev.trinity.cluster

import dev.trinity.core.DeviceStatus
import dev.trinity.core.Role
import dev.trinity.core.SystemConfig
import dev.trinity.intelligence.ChatMessage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val CLUSTER_PORT = 47800
const val NSD_TYPE = "_trinity._tcp."
const val PROTOCOL_VERSION = 1

/** Everything a member knows about another member. */
@Serializable
data class MemberInfo(
    val deviceId: String,
    val name: String,
    val room: String,
    val roles: Set<Role>,
    val status: DeviceStatus,
    val port: Int = CLUSTER_PORT,
    val online: Boolean = true,
    val lastSeen: Long = 0,
    val priority: Int = 0,
)

@Serializable
data class Turn(
    val id: String,
    val role: String, // user | assistant
    val text: String,
    val deviceId: String,
    val deviceName: String,
    val at: Long,
)

/** Messages on the encrypted cluster link (one JSON object per WebSocket frame). */
@Serializable
sealed class Msg {
    /** First frame from a connecting member. Decrypting it proves possession of the system key. */
    @Serializable @SerialName("hello")
    data class Hello(val v: Int, val member: MemberInfo, val term: Long, val ts: Long) : Msg()

    /** Answer to [Hello]. If the server is not the coordinator, [coordinatorAddresses] says where to go. */
    @Serializable @SerialName("welcome")
    data class Welcome(
        val v: Int, val member: MemberInfo, val isCoordinator: Boolean, val term: Long,
        val coordinatorId: String?, val coordinatorAddresses: List<String> = emptyList(), val ts: Long,
    ) : Msg()

    @Serializable @SerialName("hb")
    data class Heartbeat(val member: MemberInfo, val ts: Long) : Msg()

    /** Coordinator -> members: membership, term and shared settings. */
    @Serializable @SerialName("state")
    data class ClusterState(val coordinatorId: String, val term: Long, val members: List<MemberInfo>, val system: SystemConfig, val ts: Long) : Msg()

    /** Member -> coordinator: update the shared settings (coordinator bumps the version). */
    @Serializable @SerialName("cfg")
    data class SetSystemConfig(val system: SystemConfig) : Msg()

    // ---- device arbitration (spec §10) ----
    @Serializable @SerialName("wake")
    data class WakeEvent(
        val eventId: String, val deviceId: String, val confidence: Float, val levelDb: Float, val snrDb: Float,
        val detectedAt: Long, val inSession: Boolean, val priority: Int,
    ) : Msg()

    @Serializable @SerialName("wake_result")
    data class WakeResult(val eventId: String, val winnerDeviceId: String, val sessionId: String) : Msg()

    /** Member -> coordinator: this device is in a conversation (true) or done (false). 0.3.30. */
    @Serializable @SerialName("voice_session")
    data class VoiceSession(val deviceId: String, val active: Boolean) : Msg()

    /** Member -> coordinator: its timers and tombstones, merged into the shared config. 0.3.30. */
    @Serializable @SerialName("timers_merge")
    data class TimersMerge(val timers: List<dev.trinity.core.SharedTimer>, val gone: Map<String, Long>) : Msg()

    // ---- distributed inference ----
    @Serializable @SerialName("chat")
    data class ChatRequest(val reqId: String, val fromDevice: String, val messages: List<ChatMessage>, val maxTokens: Int, val target: String? = null) : Msg()

    @Serializable @SerialName("delta")
    data class ChatDelta(val reqId: String, val text: String) : Msg()

    @Serializable @SerialName("done")
    data class ChatDone(val reqId: String, val servedBy: String, val tokensPerSecond: Float, val error: String? = null) : Msg()

    /** The request was moved to another node (e.g. a phone left its charger); the partial answer is void. */
    @Serializable @SerialName("reset")
    data class ChatReset(val reqId: String, val reason: String) : Msg()

    @Serializable @SerialName("cancel")
    data class ChatCancel(val reqId: String) : Msg()

    // ---- shared conversation context / memory ----
    @Serializable @SerialName("turns")
    data class TurnsAppend(val turns: List<Turn>) : Msg()

    @Serializable @SerialName("history")
    data class History(val turns: List<Turn>) : Msg()

    // ---- coordinator change ----
    /** The current coordinator hands its role to [to] (planned, e.g. portable mode); term is the new term. */
    @Serializable @SerialName("handover")
    data class Handover(val to: String, val term: Long, val addresses: List<String>) : Msg()

    /** Room-wide announcement spoken on every voice satellite. */
    @Serializable @SerialName("announce")
    data class Announce(val text: String, val fromDevice: String) : Msg()

    @Serializable @SerialName("bye")
    data class Bye(val deviceId: String, val reason: String) : Msg()
}
