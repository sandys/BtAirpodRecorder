package com.robustbluetoothheadsetvoicenotes.recorder.model

import android.media.MediaRecorder

/** App-facing aliases ensure every route/device decision uses the library model. */
typealias AudioDeviceKind = com.robustbluetoothheadsetvoicenotes.router.AudioDeviceKind
typealias AudioDeviceIdentity = com.robustbluetoothheadsetvoicenotes.router.AudioDeviceIdentity
typealias CaptureAudioMode = com.robustbluetoothheadsetvoicenotes.router.CaptureAudioMode
typealias RouteStatus = com.robustbluetoothheadsetvoicenotes.router.RouteStatus

enum class CaptureAudioSource(val androidValue: Int) {
    MIC(MediaRecorder.AudioSource.MIC),
    VOICE_RECOGNITION(MediaRecorder.AudioSource.VOICE_RECOGNITION),
    VOICE_COMMUNICATION(MediaRecorder.AudioSource.VOICE_COMMUNICATION),
    UNPROCESSED(MediaRecorder.AudioSource.UNPROCESSED),
}

enum class RecorderEngine { MEDIA_RECORDER, AUDIO_RECORD }

enum class RecorderStatePhase {
    IDLE,
    PREPARING,
    AWAITING_ROUTE,
    RECORDING,
    PAUSED,
    PAUSED_ROUTE_LOST,
    STOPPING,
    ERROR,
}

data class RecorderConfig(
    val engine: RecorderEngine,
    val selectedStableId: String?,
    val bitRate: Int = 128_000,
    val sampleRate: Int = 48_000,
    val channelCount: Int = 1,
    val audioSource: CaptureAudioSource = CaptureAudioSource.MIC,
    val audioMode: CaptureAudioMode = CaptureAudioMode.IN_COMMUNICATION,
    val enableNoiseSuppressor: Boolean = false,
    val enableAcousticEchoCanceler: Boolean = false,
    val enableAutomaticGainControl: Boolean = false,
    val allowSameDeviceResume: Boolean = true,
)

data class RecorderState(
    val phase: RecorderStatePhase = RecorderStatePhase.IDLE,
    val engine: RecorderEngine? = null,
    val route: RouteStatus = RouteStatus(),
    val outputFilePath: String? = null,
    val elapsedMs: Long = 0L,
    val errorCode: String? = null,
    val errorMessage: String? = null,
)
