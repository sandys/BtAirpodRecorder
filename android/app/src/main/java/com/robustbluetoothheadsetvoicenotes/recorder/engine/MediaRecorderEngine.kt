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
    private var recorder: MediaRecorder? = null
    private var preferred: AudioDeviceInfo? = null
    private var routeCallback: (() -> Unit)? = null
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null

    override fun prepare(
        outputPath: String,
        sampleRate: Int,
        channelCount: Int,
        bitRate: Int,
        audioSource: Int,
        preferredInput: AudioDeviceInfo?,
    ) {
        releaseRecorderOnly()
        val mr = MediaRecorder(context).apply {
            setAudioSource(audioSource)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(channelCount)
            setAudioSamplingRate(sampleRate)
            setAudioEncodingBitRate(bitRate)
            setOutputFile(outputPath)
            prepare()
        }
        preferredInput?.let { mr.setPreferredDevice(it) }
        preferred = preferredInput
        recorder = mr
        attachRoutingListener()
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
    }

    private fun releaseRecorderOnly() {
        recorder?.let { r ->
            routingListener?.let { listener ->
                runCatching { r.removeOnRoutingChangedListener(listener) }
            }
            runCatching { r.reset() }
            runCatching { r.release() }
        }
        recorder = null
        routingListener = null
    }

    override val routedDevice: AudioDeviceIdentity?
        get() = recorder?.routedDevice?.let { AudioDeviceIdentity.from(it) }

    override fun setPreferredInput(device: AudioDeviceInfo?): Boolean {
        preferred = device
        return recorder?.setPreferredDevice(device) ?: false
    }

    override fun setRouteChangeListener(listener: (() -> Unit)?) {
        routeCallback = listener
        attachRoutingListener()
    }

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
