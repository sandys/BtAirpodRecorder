package com.robustbluetoothheadsetvoicenotes.recorder.diagnostics

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceRegistry
import com.robustbluetoothheadsetvoicenotes.recorder.permission.ScopedPermissions

/**
 * Honest diagnostics (decision 11). Reports only what can be measured through
 * public APIs: audio mode, active recording configs, communication-device ids,
 * effect availability/enabled, and permission state. It never claims codec,
 * ANC, "AI", gain, or quality changes that cannot be verified.
 */
object DiagnosticsProvider {

    data class EffectDiagnostics(
        val noiseSuppressorAvailable: Boolean,
        val acousticEchoCancelerAvailable: Boolean,
        val automaticGainControlAvailable: Boolean,
        val noiseSuppressorEnabled: Boolean,
        val acousticEchoCancelerEnabled: Boolean,
        val automaticGainControlEnabled: Boolean,
    )

    data class Diagnostics(
        val audioMode: String,
        val activeRecordingConfigCount: Int,
        val availableCommunicationDeviceIds: List<String>,
        val effects: EffectDiagnostics,
        val bluetoothConnectPermissionGranted: Boolean,
        val recordAudioPermissionGranted: Boolean,
    )

    fun snapshot(
        context: Context,
        audioManager: AudioManager,
        registry: AudioDeviceRegistry,
        effectsEnabled: EffectDiagnostics? = null,
    ): Diagnostics {
        return Diagnostics(
            audioMode = audioModeName(audioManager.mode),
            activeRecordingConfigCount = audioManager.activeRecordingConfigurations.size,
            availableCommunicationDeviceIds = registry.communicationDevices().map { it.stableId },
            effects = EffectDiagnostics(
                noiseSuppressorAvailable = NoiseSuppressor.isAvailable(),
                acousticEchoCancelerAvailable = AcousticEchoCanceler.isAvailable(),
                automaticGainControlAvailable = AutomaticGainControl.isAvailable(),
                noiseSuppressorEnabled = effectsEnabled?.noiseSuppressorEnabled ?: false,
                acousticEchoCancelerEnabled = effectsEnabled?.acousticEchoCancelerEnabled ?: false,
                automaticGainControlEnabled = effectsEnabled?.automaticGainControlEnabled ?: false,
            ),
            bluetoothConnectPermissionGranted = ScopedPermissions.hasBluetoothConnect(context),
            recordAudioPermissionGranted = ScopedPermissions.hasRecordAudio(context),
        )
    }

    private fun audioModeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "MODE_NORMAL"
        AudioManager.MODE_RINGTONE -> "MODE_RINGTONE"
        AudioManager.MODE_IN_CALL -> "MODE_IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION"
        AudioManager.MODE_CALL_SCREENING -> "MODE_CALL_SCREENING"
        else -> "MODE_$mode"
    }
}
