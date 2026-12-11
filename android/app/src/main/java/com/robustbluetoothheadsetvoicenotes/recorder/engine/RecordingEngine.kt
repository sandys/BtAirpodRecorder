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

    /**
     * Finalizes the output file. Throws when the output could not be finalized
     * (for example a recording too short to contain any frame); the caller must
     * then treat the file as invalid and delete it. A normal return means the
     * file is valid.
     */
    fun stop()

    /** Frees every native resource; never throws; safe after a failed [prepare]. */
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

    /**
     * Observe asynchronous engine failures (encoder/muxer/recorder died while
     * recording). Invoked at most once per failure on an arbitrary thread; the
     * engine has already stopped producing audio. The coordinator reacts by
     * finalizing (or discarding) the file and entering ERROR / ENGINE_FAILED.
     * Default: engines that cannot fail asynchronously ignore it.
     */
    fun setFailureListener(listener: ((Throwable) -> Unit)?) {}
}
