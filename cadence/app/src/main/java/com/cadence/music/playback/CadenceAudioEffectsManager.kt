package com.cadence.music.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log
import com.cadence.music.data.db.DeviceEqDao
import com.cadence.music.data.db.DeviceEqProfileEntity
import com.cadence.music.data.model.CadenceSettings
import com.cadence.music.data.model.EqPreset
import com.cadence.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class CadenceAudioEffectsManager(
    context: Context,
    private val settingsRepo: SettingsRepository,
    private val deviceEqDao: DeviceEqDao,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private var currentSessionId: Int = 0
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var fallbackEq: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private var currentTrackLoudnessDb: Float? = null

    private val _activeDeviceKey = MutableStateFlow("speaker")
    val activeDeviceKey: StateFlow<String> = _activeDeviceKey.asStateFlow()

    private val _activeDeviceName = MutableStateFlow("Phone Speaker")
    val activeDeviceName: StateFlow<String> = _activeDeviceName.asStateFlow()

    private val bandFreqsHz = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshOutputDevice()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshOutputDevice()
    }

    init {
        runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, null) }
        refreshOutputDevice()
        scope.launch {
            settingsRepo.settings.collect { settings ->
                applySettings(settings)
            }
        }
    }

    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == currentSessionId) return
        currentSessionId = audioSessionId
        releaseEffects()
        initEffects(audioSessionId)
        applySettings(settingsRepo.settings.value)
    }

    fun setTrackLoudness(loudnessDb: Float?) {
        currentTrackLoudnessDb = loudnessDb
        applyLoudnessNormalization(settingsRepo.settings.value)
    }

    fun saveCurrentProfileForActiveDevice() {
        val key = _activeDeviceKey.value
        val name = _activeDeviceName.value
        val s = settingsRepo.settings.value
        scope.launch {
            deviceEqDao.upsert(
                DeviceEqProfileEntity(
                    deviceKey = key,
                    deviceName = name,
                    enabled = s.eqEnabled,
                    preset = s.eqPreset,
                    bandsJson = json.encodeToString(s.eqBandsDb),
                    bassBoost = s.bassBoostStrength,
                )
            )
        }
    }

    private fun refreshOutputDevice() {
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val bt = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
        val wired = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val chosen = bt ?: wired
        val newKey = when {
            bt != null -> "bt_${bt.productName}"
            wired != null -> "wired_${wired.productName}"
            else -> "speaker"
        }
        val newName = chosen?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Phone Speaker"
        if (newKey != _activeDeviceKey.value) {
            _activeDeviceKey.value = newKey
            _activeDeviceName.value = newName
            if (settingsRepo.settings.value.perDeviceEqEnabled) {
                scope.launch {
                    val saved = deviceEqDao.get(newKey)
                    if (saved != null) {
                        val bands = runCatching { json.decodeFromString<List<Float>>(saved.bandsJson) }
                            .getOrNull() ?: EqPreset.FLAT.bandsDb
                        settingsRepo.update {
                            it.copy(
                                eqEnabled = saved.enabled,
                                eqPreset = saved.preset,
                                eqBandsDb = bands,
                                bassBoostStrength = saved.bassBoost,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun initEffects(sessionId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dpResult = runCatching {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
                    false,
                    0,
                    false,
                    0,
                    true,
                    10,
                    true
                ).build()
                DynamicsProcessing(0, sessionId, cfg)
            }
            if (dpResult.isSuccess) {
                dynamicsProcessing = dpResult.getOrNull()
            } else {
                Log.w("CadenceDSP", "DynamicsProcessing unavailable, falling back: ${dpResult.exceptionOrNull()?.message}")
                fallbackEq = runCatching { Equalizer(0, sessionId) }.getOrNull()
                loudnessEnhancer = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
            }
        } else {
            fallbackEq = runCatching { Equalizer(0, sessionId) }.getOrNull()
            loudnessEnhancer = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        }
        bassBoost = runCatching { BassBoost(0, sessionId) }.getOrNull()
    }

    private fun applySettings(settings: CadenceSettings) {
        if (currentSessionId <= 0) return
        runCatching {
            dynamicsProcessing?.let { dp ->
                val postEq = DynamicsProcessing.Eq(true, settings.eqEnabled, 10)
                val bands = settings.eqBandsDb
                for (i in 0 until 10) {
                    val gain = if (settings.eqEnabled) bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f) else 0f
                    val band = postEq.getBand(i)
                    band.isEnabled = true
                    band.cutoffFrequency = bandFreqsHz[i]
                    band.gain = gain
                }
                dp.setPostEqAllChannelsTo(postEq)
                val limiter = DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f)
                dp.setLimiterAllChannelsTo(limiter)
                dp.enabled = settings.eqEnabled || settings.loudnessNormalization
            }
            Log.i("CadenceDSP", "Applied EQ enabled=${settings.eqEnabled}, session=$currentSessionId, usingDP=${dynamicsProcessing != null}")
            fallbackEq?.let { eq ->
                eq.enabled = settings.eqEnabled
                if (settings.eqEnabled) {
                    val numBands = eq.numberOfBands.toInt()
                    val range = eq.bandLevelRange
                    for (b in 0 until numBands) {
                        val db = settings.eqBandsDb.getOrElse(b.coerceAtMost(9)) { 0f }
                        val millibels = (db * 100f).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                        eq.setBandLevel(b.toShort(), millibels.toShort())
                    }
                }
            }
            bassBoost?.let { bb ->
                bb.enabled = settings.bassBoostStrength > 0
                if (settings.bassBoostStrength > 0 && bb.strengthSupported) {
                    bb.setStrength(settings.bassBoostStrength.coerceIn(0, 1000).toShort())
                }
            }
            applyLoudnessNormalization(settings)
        }.onFailure {
            Log.w("CadenceDSP", "Failed applying DSP settings: ${it.message}")
        }
    }

    private fun applyLoudnessNormalization(settings: CadenceSettings) {
        val gainDb = if (settings.loudnessNormalization) {
            val trackLoudness = currentTrackLoudnessDb ?: -14f
            (-14f - trackLoudness).coerceIn(-10f, 6f)
        } else {
            0f
        }
        runCatching {
            dynamicsProcessing?.setInputGainAllChannelsTo(gainDb)
            loudnessEnhancer?.let { le ->
                le.enabled = settings.loudnessNormalization && gainDb > 0f
                le.setTargetGain((gainDb * 100f).toInt())
            }
        }
    }

    fun release() {
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        releaseEffects()
    }

    private fun releaseEffects() {
        runCatching { dynamicsProcessing?.release() }
        runCatching { fallbackEq?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudnessEnhancer?.release() }
        dynamicsProcessing = null
        fallbackEq = null
        bassBoost = null
        loudnessEnhancer = null
    }
}
