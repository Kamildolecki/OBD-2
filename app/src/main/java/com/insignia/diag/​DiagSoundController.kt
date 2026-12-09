package com.insignia.diag

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class DiagSoundController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope
) {
    var soundsEnabled: Boolean = true
        private set
    var soundVolumePercent: Int = 85
        private set

    private val toneLock = Any()
    private var toneGenerator: ToneGenerator? = null

    fun loadSettings() {
        soundsEnabled = prefs.getBoolean("sounds_enabled", true)
        soundVolumePercent = prefs.getInt("sound_volume_percent", 85).coerceIn(0, 100)
    }

    fun saveSettings() {
        prefs.edit()
            .putBoolean("sounds_enabled", soundsEnabled)
            .putInt("sound_volume_percent", soundVolumePercent)
            .apply()
    }

    fun setVolumePercent(percent: Int, updateEnabledFromVolume: Boolean) {
        soundVolumePercent = percent.coerceIn(0, 100)
        if (updateEnabledFromVolume) {
            soundsEnabled = soundVolumePercent > 0
        }
        rebuildToneGenerator()
        saveSettings()
    }

    fun setEnabledState(enabled: Boolean, ensureVolumeIfEnabling: Boolean = true) {
        if (enabled && ensureVolumeIfEnabling && soundVolumePercent <= 0) {
            soundVolumePercent = 75
        }
        soundsEnabled = enabled
        rebuildToneGenerator()
        saveSettings()
    }

    fun adjustVolumeBy(stepPercent: Int, allowUnmute: Boolean) {
        val next = (soundVolumePercent + stepPercent).coerceIn(0, 100)
        soundVolumePercent = next
        if (next <= 0) {
            soundsEnabled = false
        } else if (allowUnmute && stepPercent > 0) {
            soundsEnabled = true
        }
        rebuildToneGenerator()
        saveSettings()
    }

    fun rebuildToneGenerator() {
        synchronized(toneLock) {
            toneGenerator?.release()
            toneGenerator = null
            if (!soundsEnabled || soundVolumePercent <= 0) return
            try {
                val vol = soundVolumePercent.coerceIn(1, 100)
                toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
            } catch (_: Exception) {
                toneGenerator = null
            }
        }
    }

    fun play(event: SoundEvent) {
        if (!soundsEnabled || soundVolumePercent <= 0) return
        val tg = synchronized(toneLock) {
            if (toneGenerator == null) {
                rebuildToneGenerator()
            }
            toneGenerator
        } ?: return

        scope.launch {
            try {
                when (event) {
                    SoundEvent.BT_CONNECTED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
                    }
                    SoundEvent.BT_DISCONNECTED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_NACK, 140)
                    }
                    SoundEvent.TRIP_SAVED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                    }
                    SoundEvent.DPF_REGEN_START -> {
                        tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
                        delay(280L)
                        tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
                    }
                    SoundEvent.HIGH_THRESHOLD -> {
                        tg.startTone(ToneGenerator.TONE_SUP_ERROR, 260)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun release() {
        synchronized(toneLock) {
            toneGenerator?.release()
            toneGenerator = null
        }
    }
}
