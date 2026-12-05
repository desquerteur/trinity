package dev.trinity

import dev.trinity.cluster.MemberInfo
import dev.trinity.core.DeviceStatus
import dev.trinity.core.TrinityJson
import dev.trinity.update.GhAsset
import dev.trinity.update.GhRelease
import dev.trinity.update.UpdateOffer
import dev.trinity.update.UpdatePolicy
import dev.trinity.update.UpdateSource
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val manifest = GhAsset("update.json", "https://x/update.json")
    private fun rel(tag: String, pre: Boolean = true, draft: Boolean = false, withManifest: Boolean = true) =
        GhRelease(tag, prerelease = pre, draft = draft, assets = if (withManifest) listOf(manifest) else emptyList())

    @Test fun versionKeyOrdersSemverAndPrereleases() {
        assertTrue(UpdatePolicy.versionKey("v0.1.10") > UpdatePolicy.versionKey("v0.1.9"))
        assertTrue(UpdatePolicy.versionKey("v0.1.1") > UpdatePolicy.versionKey("v0.1.1-rc1"))
        assertTrue(UpdatePolicy.versionKey("v0.2.0") > UpdatePolicy.versionKey("v0.1.99"))
    }

    @Test fun pickReleaseRespectsChannelDraftsAndManifest() {
        val list = listOf(rel("v0.3.0", draft = true), rel("v0.2.0", pre = true), rel("v0.1.5", pre = false), rel("v0.4.0", withManifest = false))
        assertEquals("v0.2.0", UpdatePolicy.pickRelease(list, includePrerelease = true)?.tag)
        assertEquals("v0.1.5", UpdatePolicy.pickRelease(list, includePrerelease = false)?.tag)
        assertNull(UpdatePolicy.pickRelease(listOf(rel("v0.1.0", withManifest = false)), true))
    }

    @Test fun parsesGitHubReleasesJson() {
        val json = """[{"tag_name":"v0.1.1","name":"x","body":"notes","draft":false,"prerelease":true,"html_url":"https://g/r",
            "assets":[{"name":"update.json","browser_download_url":"https://g/u.json","size":200,"uploader":{}}],"author":{}}]"""
        val r = TrinityJson.decodeFromString(ListSerializer(GhRelease.serializer()), json)
        assertEquals("https://g/u.json", r[0].assets[0].url)
        assertEquals("v0.1.1", UpdatePolicy.pickRelease(r, true)?.tag)
    }

    private fun member(id: String, code: Int, online: Boolean = true, sha: String = "a".repeat(64)) = MemberInfo(
        deviceId = id, name = "Phone $id", room = "", roles = emptySet(), online = online,
        status = DeviceStatus(appVersionCode = code, appVersionName = "0.$code", apkSha256 = sha, apkSize = 10, addresses = listOf("192.168.1.$code")),
    )

    @Test fun bestPeerSkipsSelfOfflineAndPeersWithoutHash() {
        // self (9), offline (7) and no-hash (6) are ignored -> newest usable peer is b (5)
        val ms = listOf(member("me", 9), member("a", 3), member("b", 5), member("c", 7, online = false), member("d", 6, sha = ""))
        val o = UpdatePolicy.bestPeer(2, "me", ms, 47800)!!
        assertEquals(5, o.versionCode)
        assertEquals(listOf("http://192.168.1.5:47800/update/apk"), (o.source as UpdateSource.Peer).urls)
        assertNull(UpdatePolicy.bestPeer(5, "me", ms, 47800))
    }

    @Test fun choosePrefersPeerAtEqualVersionAndNewerOverall() {
        fun offer(code: Int, peer: Boolean) = UpdateOffer(code, "v$code", "s", 1, "", if (peer) UpdateSource.Peer("p", "P", listOf("u")) else UpdateSource.GitHub("g", "r"))
        assertTrue(UpdatePolicy.choose(2, offer(3, false), offer(3, true))!!.source is UpdateSource.Peer)
        assertTrue(UpdatePolicy.choose(2, offer(4, false), offer(3, true))!!.source is UpdateSource.GitHub)
        assertNull(UpdatePolicy.choose(4, offer(4, false), offer(3, true)))
    }
}
