package com.robustbluetoothheadsetvoicenotes.recorder.engine

import android.media.AudioDeviceInfo
import com.robustbluetoothheadsetvoicenotes.recorder.model.AudioDeviceIdentity

/**
 * Common contract for both AAC/M4A recording engines.
 *
 * A preferred-device request is advisory. [routedDevice], sourced from the
 * platform AudioRouting API, is the only recorder-level route proof.
 */
interface RecordingEngine {
    fun prepare(
        outputPath: String,
        sampleRate: Int,
        channelCount: Int,
        bitRate: Int,
        audioSource: Int,
        preferredInput: AudioDeviceInfo?,
    )

    fun start()
    fun pause()
    fun resume()
    fun stop()
    fun release()

    val routedDevice: AudioDeviceIdentity?

    fun setPreferredInput(device: AudioDeviceInfo?): Boolean

    /** Observe actual recorder rerouting; null removes the callback. */
    fun setRouteChangeListener(listener: (() -> Unit)?)

    /**
     * Called by the coordinator when it has re-evaluated the route after a
     * routing callback and found it still correct. Engines that gate PCM while
     * a route change is unverified (see [AudioRecordEngine]) resume writing.
     * Engines that cannot gate (see [MediaRecorderEngine]) ignore it.
     */
    fun confirmRoute() {}
}
