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
 *
 * Threading / lifecycle protocol (hardening A3/A15):
 *  - Native handles are `@Volatile`; they are created in [prepare] and torn down
 *    only by [stop]/[release].
 *  - The pump thread never lets an exception escape: a failure is stored in
 *    [pumpError], `running` is cleared and the [setFailureListener] callback fires
 *    once (only for failures that were not caused by a requested stop).
 *  - [stop] clears `running`, stops the AudioRecord (unblocking `read`), then
 *    joins the worker for at most [WORKER_JOIN_MS]. The codec and muxer are only
 *    touched by the caller after the worker is verifiably dead.
 *  - If the worker is still alive after the bounded join (wedged in a native
 *    call), the codec/muxer release is deferred to the worker's own `finally`
 *    block ([deferredCodecRelease]); the caller never frees a codec the worker
 *    may still use. An engine instance must not be reused after that.
 */
class AudioRecordEngine(
    private val enableNoiseSuppressor: Boolean,
    private val enableAcousticEchoCanceler: Boolean,
    private val enableAutomaticGainControl: Boolean,
) : RecordingEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var codec: MediaCodec? = null
    @Volatile private var muxer: MediaMuxer? = null
    @Volatile private var trackIndex = -1
    @Volatile private var muxerStarted = false

    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var gainControl: AutomaticGainControl? = null
    @Volatile private var routeCallback: (() -> Unit)? = null
    @Volatile private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    @Volatile private var failureListener: ((Throwable) -> Unit)? = null

    /** Between a successful [start] and [stop]/[release]. */
    private val started = AtomicBoolean(false)

    /** The pump loop should keep running; cleared by [stop] and by a pump failure. */
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val routeSuspect = AtomicBoolean(false)
    private val deferredCodecRelease = AtomicBoolean(false)
    private val teardownLock = Any()

    /** Guarded by [teardownLock]: the pump thread has left [runPump]. */
    private var workerDone = false
    @Volatile private var worker: Thread? = null
    @Volatile private var pumpError: Throwable? = null
    @Volatile private var channels = 1
    @Volatile private var sampleRateHz = 48_000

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
        pumpError = null
        deferredCodecRelease.set(false)
        try {
            prepareResources(outputPath, sampleRate, channelCount, bitRate, audioSource, preferredInput)
        } catch (t: Throwable) {
            // Every resource is assigned to its field as soon as it exists, so a
            // partial failure (AudioRecord not initialized, codec configure
            // failure, muxer open failure) is fully released here.
            release()
            throw t
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun prepareResources(
        outputPath: String,
        sampleRate: Int,
        channelCount: Int,
        bitRate: Int,
        audioSource: Int,
        preferredInput: AudioDeviceInfo?,
    ) {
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
        audioRecord = record
        check(record.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord failed to initialize"
        }
        preferredInput?.let { record.setPreferredDevice(it) }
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
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec = encoder
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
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
        try {
            encoder.start()
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord did not enter recording state"
            }
        } catch (t: Throwable) {
            runCatching { record.stop() }
            throw t // the coordinator releases the engine
        }
        pumpError = null
        synchronized(teardownLock) { workerDone = false }
        running.set(true)
        started.set(true)
        paused.set(false)
        routeSuspect.set(false)
        worker = thread(name = "RobustBluetoothHeadsetVoiceNotes-AAC-pump", start = true) {
            runPump()
        }
    }

    /** Pump thread entry: never lets an exception escape (it would kill the process). */
    private fun runPump() {
        try {
            pump()
        } catch (t: Throwable) {
            pumpError = t
            // Only an unrequested failure is reported; during a requested stop the
            // error surfaces through stop() instead.
            if (running.getAndSet(false)) {
                runCatching { failureListener?.invoke(t) }
            }
        } finally {
            synchronized(teardownLock) {
                workerDone = true
                if (deferredCodecRelease.get()) releaseCodecAndMuxer()
            }
        }
    }

    private fun pump() {
        val record = audioRecord ?: return
        val encoder = codec ?: return
        val pcm = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        var presentationUs = 0L
        var failedReads = 0
        val bytesPerSecond = sampleRateHz * channels * 2L

        while (running.get()) {
            if (paused.get()) {
                Thread.sleep(10)
                continue
            }
            val read = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
            if (read < 0) {
                // A read racing with pause()/stop() may fail briefly; a persistent
                // failure (dead object, invalid operation while not paused) is fatal.
                if (!running.get()) break // stop requested: go flush the encoder
                if (read == AudioRecord.ERROR_DEAD_OBJECT) {
                    throw IllegalStateException("AudioRecord died (ERROR_DEAD_OBJECT)")
                }
                if (!paused.get() && ++failedReads > MAX_FAILED_READS) {
                    throw IllegalStateException("AudioRecord.read failed repeatedly ($read)")
                }
                Thread.sleep(5)
                continue
            }
            failedReads = 0
            if (read == 0) continue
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
        val record = audioRecord ?: error("AudioRecord not prepared")
        record.startRecording()
        // The coordinator verifies the route before and after resume; start clean.
        routeSuspect.set(false)
        paused.set(false)
    }

    override fun setFailureListener(listener: ((Throwable) -> Unit)?) {
        failureListener = listener
    }

    /**
     * Finalizes the M4A. Throws if the worker could not be stopped in time, if no
     * frame was ever encoded (muxer never started: too-short recording) or if the
     * muxer failed to finalize; the coordinator then deletes the file. A pump
     * failure that left a finalizable muxer is not an error here: everything
     * written before the failure is kept.
     */
    override fun stop() {
        if (!started.getAndSet(false)) return
        running.set(false)
        runCatching { audioRecord?.stop() }
        if (!joinWorker()) {
            // Never free a codec the worker may still be using: it releases the
            // codec/muxer itself when it finally exits.
            releaseCodecAndMuxerWhenWorkerDone()
            throw IllegalStateException("Encoder worker did not stop in time; output not finalized")
        }
        worker = null
        runCatching { codec?.stop() }
        if (!muxerStarted) {
            throw IllegalStateException("No audio was encoded (recording too short)", pumpError)
        }
        try {
            muxer?.stop()
        } catch (t: Throwable) {
            throw IllegalStateException("Failed to finalize M4A", t)
        }
    }

    /** Bounded join; true when the worker is absent or has exited. */
    private fun joinWorker(): Boolean {
        val w = worker ?: return true
        if (w === Thread.currentThread()) return false
        try {
            w.join(WORKER_JOIN_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return !w.isAlive
    }

    override fun release() {
        started.set(false)
        running.set(false)
        runCatching { audioRecord?.stop() }
        val workerExited = joinWorker()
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
        audioRecord = null
        if (workerExited) {
            worker = null
            releaseCodecAndMuxer()
        } else {
            // Wedged worker: it frees the codec/muxer itself when it exits.
            releaseCodecAndMuxerWhenWorkerDone()
        }
        routeCallback = null
        routeSuspect.set(false)
    }

    /** Defers the release to the worker's `finally` unless it has already finished. */
    private fun releaseCodecAndMuxerWhenWorkerDone() {
        synchronized(teardownLock) {
            deferredCodecRelease.set(true)
            if (workerDone) releaseCodecAndMuxer()
        }
    }

    /** Idempotent; callable from the caller (worker dead) or from the worker's `finally`. */
    private fun releaseCodecAndMuxer() {
        synchronized(teardownLock) {
            val c = codec
            val m = muxer
            codec = null
            muxer = null
            muxerStarted = false
            trackIndex = -1
            c?.let { runCatching { it.release() } }
            m?.let { runCatching { it.release() } }
        }
    }

    override val routedDevice: AudioDeviceIdentity?
        get() = audioRecord?.let { record ->
            runCatching { record.routedDevice?.let { AudioDeviceIdentity.from(it) } }.getOrNull()
        }

    override fun setPreferredInput(device: AudioDeviceInfo?): Boolean =
        audioRecord?.setPreferredDevice(device) ?: false

    override fun confirmRoute() {
        routeSuspect.set(false)
    }

    override fun setRouteChangeListener(listener: (() -> Unit)?) {
        routeCallback = listener
        attachRoutingListener()
    }

    @Synchronized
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

    private companion object {
        /** Upper bound for the worker to flush the encoder and exit (EOS 2 s + drain 2 s + slack). */
        const val WORKER_JOIN_MS = 6_000L
        const val MAX_FAILED_READS = 200
    }
}
