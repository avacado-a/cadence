package com.cadence.music.service

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.cadence.music.data.prefs.SettingsRepository
import com.cadence.music.playback.PlaybackController

class BluetoothResumeMonitor(
    context: Context,
    private val settingsRepo: SettingsRepository,
    private val playbackController: PlaybackController,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val s = settingsRepo.settings.value
            if (!s.bluetoothAutoResume) return
            val bt = addedDevices?.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            } ?: return
            val name = bt.productName?.toString().orEmpty()
            if (s.trustedBluetoothDevices.isEmpty() || name in s.trustedBluetoothDevices) {
                if (!playbackController.isPlaying.value && playbackController.currentTrack.value != null) {
                    playbackController.togglePlayPause()
                }
            }
        }
    }

    init {
        runCatching { audioManager.registerAudioDeviceCallback(callback, null) }
    }
}
