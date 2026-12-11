package com.robustbluetoothheadsetvoicenotes.recorder.engine

import android.Manifest
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresPermission
import com.robustbluetoothheadsetvoicenotes.recorder.model.AudioDeviceIdentity
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * PCM -> AAC -> M4A engine with public AudioEffects and actual-route evidence.
 *
 * Route gate (decision 26): when the platform routing callback fires, the
 * engine marks the route suspect and the pump keeps reading from AudioRecord
 * but discards the PCM (not encoded, presentation time not advanced, so the
 * file simply contains no audio for that span) until the coordinator calls
 * [confirmRoute] after re-checking the route, or pauses the engine. The gate
 * is armed only from the callback, so PCM read between the actual re-patch and
 * callback delivery can still reach the encoder; that residual is callback
 * latency and cannot be closed with public APIs.
 */
class AudioRecordEngine(
    private val enableNoiseSuppressor: Boolean,
    private val enableAcousticEchoCanceler: Boolean,
    private val enableAutomaticGainControl: Boolean,
) : RecordingEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioRecord: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false

    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var gainControl: AutomaticGainControl? = null
    private var routeCallback: (() -> Unit)? = null
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val routeSuspect = AtomicBoolean(false)
    private var worker: Thread? = null
    private var channels = 1
    private var sampleRateHz = 48_000

    val noiseSuppressorEnabled: Boolean get() = noiseSuppressor?.enabled == true
    val echoCancelerEnabled: Boolean get() = echoCanceler?.enabled == true
    val gainControlEnabled: Boolean get() = gainControl?.enabled == true

    /** RecorderCoordinator.start() checks RECORD_AUDIO before preparing any engine. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun prepare(
        outputPath: String,
        sampleRate: Int,
        channelCount: Int,
        bitRate: Int,
        audioSource: Int,
        preferredInput: AudioDeviceInfo?,
    ) {
        release()
        sampleRateHz = sampleRate
        channels = channelCount
        val channelMask = if (channelCount == 2) {
            AudioFormat.CHANNEL_IN_STEREO
        } else {
            AudioFormat.CHANNEL_IN_MONO
        }
        val reportedMin = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        require(reportedMin > 0) { "Unsupported AudioRecord format" }
        val bufferBytes = maxOf(reportedMin * 2, 4096)

        val record = AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setBufferSizeInBytes(bufferBytes)
            .build()
        check(record.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord failed to initialize"
        }
        preferredInput?.let { record.setPreferredDevice(it) }
        audioRecord = record
        attachEffects(record.audioSessionId)
        attachRoutingListener()

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
            channelCount,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferBytes)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun attachEffects(sessionId: Int) {
        if (enableNoiseSuppressor && NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }
        if (enableAcousticEchoCanceler && AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (enableAutomaticGainControl && AutomaticGainControl.isAvailable()) {
            gainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
        }
    }

    override fun start() {
        val record = audioRecord ?: error("AudioRecord not prepared")
        val encoder = codec ?: error("MediaCodec not prepared")
        encoder.start()
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            "AudioRecord did not enter recording state"
        }
        running.set(true)
        paused.set(false)
        routeSuspect.set(false)
        worker = thread(name = "RobustBluetoothHeadsetVoiceNotes-AAC-pump", start = true) { pump() }
    }

    private fun pump() {
        val record = audioRecord ?: return
        val encoder = codec ?: return
        val pcm = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        var presentationUs = 0L
        val bytesPerSecond = sampleRateHz * channels * 2L

        while (running.get()) {
            if (paused.get()) {
                Thread.sleep(10)
                continue
            }
            val read = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) continue
            // Route changed and not yet re-verified: drain AudioRecord but do not
            // encode, and do not advance presentationUs (the span is simply absent).
            if (routeSuspect.get()) continue
            val inIndex = encoder.dequeueInputBuffer(10_000)
            if (inIndex >= 0) {
                val input: ByteBuffer = encoder.getInputBuffer(inIndex) ?: continue
                input.clear()
                input.put(pcm, 0, read)
                encoder.queueInputBuffer(inIndex, 0, read, presentationUs, 0)
                presentationUs += read * 1_000_000L / bytesPerSecond
            }
            drainEncoder(encoder, info, waitForEnd = false)
        }

        var queuedEos = false
        val eosDeadline = System.nanoTime() + 2_000_000_000L
        while (!queuedEos && System.nanoTime() < eosDeadline) {
            val inIndex = encoder.dequeueInputBuffer(10_000)
            if (inIndex >= 0) {
                encoder.queueInputBuffer(
                    inIndex,
                    0,
                    0,
                    presentationUs,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
                queuedEos = true
            }
        }
        if (queuedEos) drainEncoder(encoder, info, waitForEnd = true)
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        waitForEnd: Boolean,
    ) {
        val deadline = System.nanoTime() + if (waitForEnd) 2_000_000_000L else 0L
        while (true) {
            val outIndex = encoder.dequeueOutputBuffer(info, 10_000)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForEnd || System.nanoTime() >= deadline) return
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!muxerStarted) { "AAC output format changed twice" }
                    val m = muxer ?: return
                    trackIndex = m.addTrack(encoder.outputFormat)
                    m.start()
                    muxerStarted = true
                }
                outIndex >= 0 -> {
                    val output = encoder.getOutputBuffer(outIndex)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (output != null && info.size > 0 && muxerStarted) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        muxer?.writeSampleData(trackIndex, output, info)
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (eos) return
                }
            }
        }
    }

    override fun pause() {
        check(running.get()) { "AudioRecord is not recording" }
        paused.set(true)
        runCatching { audioRecord?.stop() }
    }

    override fun resume() {
        check(running.get()) { "AudioRecord is not recording" }
        audioRecord?.startRecording() ?: error("AudioRecord not prepared")
        // The coordinator verifies the route before and after resume; start clean.
        routeSuspect.set(false)
        paused.set(false)
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        paused.set(false)
        runCatching { audioRecord?.stop() }
        runCatching { worker?.join(2_500) }
        worker = null
        runCatching { codec?.stop() }
        if (muxerStarted) runCatching { muxer?.stop() }
    }

    override fun release() {
        if (running.get()) stop()
        running.set(false)
        runCatching { worker?.join(500) }
        worker = null
        audioRecord?.let { record ->
            routingListener?.let { listener ->
                runCatching { record.removeOnRoutingChangedListener(listener) }
            }
        }
        routingListener = null
        noiseSuppressor?.let { runCatching { it.release() } }
        echoCanceler?.let { runCatching { it.release() } }
        gainControl?.let { runCatching { it.release() } }
        noiseSuppressor = null
        echoCanceler = null
        gainControl = null
        runCatching { audioRecord?.release() }
        runCatching { codec?.release() }
        runCatching { muxer?.release() }
        audioRecord = null
        codec = null
        muxer = null
        muxerStarted = false
        trackIndex = -1
        routeCallback = null
        routeSuspect.set(false)
    }

    override val routedDevice: AudioDeviceIdentity?
        get() = audioRecord?.routedDevice?.let { AudioDeviceIdentity.from(it) }

    override fun setPreferredInput(device: AudioDeviceInfo?): Boolean =
        audioRecord?.setPreferredDevice(device) ?: false

    override fun confirmRoute() {
        routeSuspect.set(false)
    }

    override fun setRouteChangeListener(listener: (() -> Unit)?) {
        routeCallback = listener
        attachRoutingListener()
    }

    private fun attachRoutingListener() {
        val record = audioRecord ?: return
        routingListener?.let { old ->
            runCatching { record.removeOnRoutingChangedListener(old) }
        }
        routingListener = null
        if (routeCallback == null) return
        val listener = AudioRouting.OnRoutingChangedListener {
            routeSuspect.set(true)
            routeCallback?.invoke()
        }
        record.addOnRoutingChangedListener(listener, mainHandler)
        routingListener = listener
    }
}
