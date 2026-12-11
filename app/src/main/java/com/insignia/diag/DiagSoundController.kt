package com.insignia.diag

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DiagSoundController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope
) {
    companion object {
        private const val KEY_SOUNDS_ENABLED = "sounds_enabled"
        private const val KEY_SOUND_VOLUME = "sound_volume_pct"
    }

    var soundsEnabled: Boolean = true
        private set
    var soundVolumePercent: Int = 85
        private set

    private val toneLock = Any()
    private var toneGenerator: ToneGenerator? = null
    @Volatile
    private var isReleased: Boolean = false

    fun loadSettings() {
        soundsEnabled = prefs.getBoolean(KEY_SOUNDS_ENABLED, true)
        val hasNewKey = prefs.contains(KEY_SOUND_VOLUME)
        val hasLegacyKey = prefs.contains("sound_volume_percent")
        val rawVol = when {
            hasNewKey -> prefs.getInt(KEY_SOUND_VOLUME, 85)
            hasLegacyKey -> prefs.getInt("sound_volume_percent", 85)
            else -> 85
        }
        soundVolumePercent = rawVol.coerceIn(0, 100)
        if (!hasNewKey && hasLegacyKey) {
            prefs.edit()
                .putInt(KEY_SOUND_VOLUME, soundVolumePercent)
                .remove("sound_volume_percent")
                .apply()
        } else if (hasNewKey && hasLegacyKey) {
            prefs.edit().remove("sound_volume_percent").apply()
        }
        isReleased = false
    }

    fun saveSettings() {
        prefs.edit()
            .putBoolean(KEY_SOUNDS_ENABLED, soundsEnabled)
            .putInt(KEY_SOUND_VOLUME, soundVolumePercent)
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
            if (isReleased || !soundsEnabled || soundVolumePercent <= 0) return
            try {
                val vol = soundVolumePercent.coerceIn(1, 100)
                toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
            } catch (_: Exception) {
                toneGenerator = null
            }
        }
    }

    fun play(event: SoundEvent) {
        if (isReleased || !soundsEnabled || soundVolumePercent <= 0) return
        val tg = synchronized(toneLock) {
            if (isReleased) return
            if (toneGenerator == null) {
                rebuildToneGenerator()
            }
            toneGenerator
        } ?: return

        scope.launch {
            if (isReleased) return@launch
            withContext(Dispatchers.Default) {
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
                            if (!isReleased) {
                                tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
                            }
                        }
                        SoundEvent.HIGH_THRESHOLD -> {
                            tg.startTone(ToneGenerator.TONE_SUP_ERROR, 260)
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun release() {
        synchronized(toneLock) {
            isReleased = true
            toneGenerator?.release()
            toneGenerator = null
        }
    }
}
