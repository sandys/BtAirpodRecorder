package com.robustbluetoothheadsetvoicenotes.recorder.engine

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.robustbluetoothheadsetvoicenotes.recorder.model.AudioDeviceIdentity

/**
 * Direct public-API AAC/M4A path with recorder-level route evidence.
 *
 * Residual window (decision 26): MediaRecorder encodes inside the platform
 * and offers no hook to drop samples. If the input is re-patched (e.g. SCO
 * lost -> built-in mic within ~250 ms), audio from the wrong device is written
 * until the platform routing callback is delivered and the coordinator pauses
 * the recorder. That window is callback latency (typically tens to a few
 * hundred ms) and cannot be closed with public APIs on this engine; use
 * [AudioRecordEngine] when the window must be gated.
 */
class MediaRecorderEngine(
    private val context: Context,
) : RecordingEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    // Written from the coordinator/IO threads, read from the main looper (routing
    // callback) and Default threads (route evaluation): publish safely.
    @Volatile private var recorder: MediaRecorder? = null
    @Volatile private var preferred: AudioDeviceInfo? = null
    @Volatile private var routeCallback: (() -> Unit)? = null
    @Volatile private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    @Volatile private var failureListener: ((Throwable) -> Unit)? = null

    override fun prepare(
        outputPath: String,
        sampleRate: Int,
        channelCount: Int,
        bitRate: Int,
        audioSource: Int,
        preferredInput: AudioDeviceInfo?,
    ) {
        releaseRecorderOnly()
        val mr = MediaRecorder(context)
        // Track first: any failure below is cleaned up by releaseRecorderOnly().
        recorder = mr
        try {
            mr.setAudioSource(audioSource)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioChannels(channelCount)
            mr.setAudioSamplingRate(sampleRate)
            mr.setAudioEncodingBitRate(bitRate)
            mr.setOutputFile(outputPath)
            mr.setOnErrorListener { _, what, extra ->
                failureListener?.invoke(
                    IllegalStateException("MediaRecorder error what=$what extra=$extra"),
                )
            }
            mr.prepare()
            preferredInput?.let { mr.setPreferredDevice(it) }
            preferred = preferredInput
            attachRoutingListener()
        } catch (t: Throwable) {
            releaseRecorderOnly()
            throw t
        }
    }

    override fun setFailureListener(listener: ((Throwable) -> Unit)?) {
        failureListener = listener
    }

    override fun start() {
        recorder?.start() ?: error("MediaRecorder not prepared")
    }

    override fun pause() {
        recorder?.pause() ?: error("MediaRecorder not prepared")
    }

    override fun resume() {
        recorder?.resume() ?: error("MediaRecorder not prepared")
    }

    override fun stop() {
        recorder?.stop() ?: error("MediaRecorder not prepared")
    }

    override fun release() {
        releaseRecorderOnly()
        preferred = null
        routeCallback = null
        failureListener = null
    }

    @Synchronized
    private fun releaseRecorderOnly() {
        recorder?.let { r ->
            routingListener?.let { listener ->
                runCatching { r.removeOnRoutingChangedListener(listener) }
            }
            runCatching { r.setOnErrorListener(null) }
            runCatching { r.reset() }
            runCatching { r.release() }
        }
        recorder = null
        routingListener = null
    }

    override val routedDevice: AudioDeviceIdentity?
        get() = recorder?.let { r ->
            runCatching { r.routedDevice?.let { AudioDeviceIdentity.from(it) } }.getOrNull()
        }

    override fun setPreferredInput(device: AudioDeviceInfo?): Boolean {
        preferred = device
        return recorder?.setPreferredDevice(device) ?: false
    }

    override fun setRouteChangeListener(listener: (() -> Unit)?) {
        routeCallback = listener
        attachRoutingListener()
    }

    @Synchronized
    private fun attachRoutingListener() {
        val r = recorder ?: return
        routingListener?.let { old -> runCatching { r.removeOnRoutingChangedListener(old) } }
        routingListener = null
        if (routeCallback == null) return
        val listener = AudioRouting.OnRoutingChangedListener { routeCallback?.invoke() }
        r.addOnRoutingChangedListener(listener, mainHandler)
        routingListener = listener
    }
}
