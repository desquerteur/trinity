package dev.trinity.update

import dev.trinity.cluster.MemberInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `update.json` asset published with every release (written by scripts/release.py). */
@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apk: String,
    val sha256: String,
    val size: Long,
    val minSdk: Int = 26,
)

@Serializable
data class GhAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long = 0,
)

@Serializable
data class GhRelease(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GhAsset> = emptyList(),
)

/** Where an update can be fetched from. */
sealed class UpdateSource {
    data class GitHub(val apkUrl: String, val releaseUrl: String) : UpdateSource()
    /** Another phone of the same Trinity system that already runs the newer build (LAN transfer). */
    data class Peer(val deviceId: String, val name: String, val urls: List<String>) : UpdateSource()
}

data class UpdateOffer(
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val size: Long,
    val notes: String,
    val source: UpdateSource,
)

/** Pure decision logic of the updater (unit-tested). */
object UpdatePolicy {
    const val MANIFEST_ASSET = "update.json"

    /** Newest usable release: not a draft, prerelease only on the prerelease channel, with an update manifest. */
    fun pickRelease(releases: List<GhRelease>, includePrerelease: Boolean): GhRelease? =
        releases.filter { !it.draft && (includePrerelease || !it.prerelease) && it.assets.any { a -> a.name == MANIFEST_ASSET } }
            .maxByOrNull { versionKey(it.tag) }

    /** Orders tags like v0.1.10 > v0.1.9 > v0.1.1-rc1. */
    fun versionKey(tag: String): Long {
        val core = tag.trimStart('v', 'V').substringBefore('-')
        val p = core.split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        val pre = if (tag.contains('-')) 0 else 1 // a final release sorts above its pre-releases
        return ((p[0].toLong() * 1000 + p[1]) * 1000 + p[2]) * 10 + pre
    }

    /** The member of the own system with the highest newer build that can serve its APK. */
    fun bestPeer(myVersionCode: Int, myDeviceId: String, members: List<MemberInfo>, port: Int): UpdateOffer? =
        members.filter {
            it.deviceId != myDeviceId && it.online && it.status.appVersionCode > myVersionCode &&
                it.status.apkSha256.length == 64 && it.status.addresses.isNotEmpty()
        }.maxByOrNull { it.status.appVersionCode }?.let { m ->
            UpdateOffer(
                versionCode = m.status.appVersionCode,
                versionName = m.status.appVersionName,
                sha256 = m.status.apkSha256,
                size = m.status.apkSize,
                notes = "Already running on ${m.name} – transferred over your home network.",
                source = UpdateSource.Peer(m.deviceId, m.name, m.status.addresses.map { a -> "http://$a:$port/update/apk" }),
            )
        }

    /** Prefers the LAN copy from a peer when it is at least as new as the GitHub release. */
    fun choose(myVersionCode: Int, github: UpdateOffer?, peer: UpdateOffer?): UpdateOffer? {
        val candidates = listOfNotNull(github, peer).filter { it.versionCode > myVersionCode }
        if (candidates.isEmpty()) return null
        val top = candidates.maxOf { it.versionCode }
        return candidates.filter { it.versionCode == top }.let { best -> best.firstOrNull { it.source is UpdateSource.Peer } ?: best.first() }
    }
}
