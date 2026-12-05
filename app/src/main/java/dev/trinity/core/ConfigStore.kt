package dev.trinity.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.dataStore by preferencesDataStore(name = "trinity")
private val KEY = stringPreferencesKey("device_config")

val TrinityJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "t"
}

/** Persists [DeviceConfig] (JSON in DataStore) and exposes it as a hot [StateFlow]. */
class ConfigStore(private val context: Context, private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private val _config: MutableStateFlow<DeviceConfig>
    val config: StateFlow<DeviceConfig>

    init {
        val loaded = runBlocking {
            val raw = context.dataStore.data.first()[KEY]
            TLog.i("Config", "loaded ${raw?.length ?: 0} chars from DataStore")
            raw?.let { r ->
                runCatching { TrinityJson.decodeFromString(DeviceConfig.serializer(), r) }
                    .onFailure { TLog.e("Config", "stored config unreadable", it) }.getOrNull()
            }
        }
        val initial = (loaded ?: DeviceConfig()).let {
            if (it.deviceId.isBlank()) it.copy(deviceId = UUID.randomUUID().toString().replace("-", "").take(16)) else it
        }
        _config = MutableStateFlow(initial)
        config = _config.asStateFlow()
        if (loaded == null || loaded.deviceId != initial.deviceId) scope.launch { persist(initial) }
    }

    val current: DeviceConfig get() = _config.value

    suspend fun update(transform: (DeviceConfig) -> DeviceConfig): DeviceConfig = mutex.withLock {
        val next = transform(_config.value)
        if (next != _config.value) {
            _config.value = next
            // Must not be cancelled: the new value can close the very screen whose coroutine scope
            // called us (e.g. onboarded = true ends onboarding), which used to drop the write.
            withContext(NonCancellable) { persist(next) }
        }
        next
    }

    fun updateAsync(transform: (DeviceConfig) -> DeviceConfig) {
        scope.launch { update(transform) }
    }

    private suspend fun persist(c: DeviceConfig) {
        runCatching { context.dataStore.edit { it[KEY] = TrinityJson.encodeToString(DeviceConfig.serializer(), c) } }
            .onFailure { TLog.e("Config", "persist failed", it) }
    }
}
