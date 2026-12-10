package com.cadence.music.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cadence.music.data.model.CadenceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "cadence_settings")

class SettingsRepository(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val key = stringPreferencesKey("settings_json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(CadenceSettings())
    val settings: StateFlow<CadenceSettings> = _settings.asStateFlow()

    suspend fun initialize() {
        val prefs = context.settingsDataStore.data.first()
        val raw = prefs[key]
        if (!raw.isNullOrBlank()) {
            val loaded = runCatching { json.decodeFromString<CadenceSettings>(raw) }.getOrNull()
            if (loaded != null) {
                var migrated = if (loaded.settingsVersion < 2) {
                    loaded.copy(
                        settingsVersion = 2,
                        wifiAudioQuality = com.cadence.music.data.model.AudioQualityTier.MEDIUM,
                        cellularAudioQuality = com.cadence.music.data.model.AudioQualityTier.LOW,
                        prefetchWifiOnly = false,
                        prefetchCount = 3,
                        wifiOnlyDownloads = false,
                        treatMeteredWifiAsCellular = false,
                    )
                } else {
                    loaded
                }
                if (migrated.settingsVersion < 3) {
                    migrated = migrated.copy(
                        settingsVersion = 3,
                        wifiVideoQuality = com.cadence.music.data.model.VideoQualityTier.P720,
                    )
                }
                if (migrated != loaded) {
                    context.settingsDataStore.edit { p -> p[key] = json.encodeToString(migrated) }
                }
                _settings.value = migrated
            }
        }
    }

    fun update(transform: (CadenceSettings) -> CadenceSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        scope.launch {
            context.settingsDataStore.edit { prefs ->
                prefs[key] = json.encodeToString(next)
            }
        }
    }

    suspend fun updateImmediate(transform: (CadenceSettings) -> CadenceSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        context.settingsDataStore.edit { prefs ->
            prefs[key] = json.encodeToString(next)
        }
    }
}
