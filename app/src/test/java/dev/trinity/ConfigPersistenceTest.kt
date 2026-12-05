package dev.trinity

import dev.trinity.core.DeviceConfig
import dev.trinity.core.KnownMember
import dev.trinity.core.Role
import dev.trinity.core.TrinityJson
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigPersistenceTest {
    @Test fun deviceConfigRoundTripsThroughJson() {
        val c = DeviceConfig(
            onboarded = true, deviceId = "abc", deviceName = "Phone", room = "Kitchen",
            wantedRoles = setOf(Role.VOICE_SATELLITE, Role.STANDALONE), systemId = "sys", systemName = "Home",
            systemKeyEnc = "enc", term = 3, knownMembers = listOf(KnownMember("x", "X", listOf("10.0.0.2"), 47800)),
        )
        val json = TrinityJson.encodeToString(DeviceConfig.serializer(), c)
        assertEquals(c, TrinityJson.decodeFromString(DeviceConfig.serializer(), json))
    }
}
