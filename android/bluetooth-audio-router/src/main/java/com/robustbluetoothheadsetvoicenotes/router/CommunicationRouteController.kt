package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.cancellation.CancellationException

/**
 * Requests and confirms public Android communication routes on API 31+.
 *
 * Semantics:
 *  - [requestRoute] calls are serialized (one in flight at a time).
 *  - The previous audio mode is saved once per session (the first request after
 *    construction or after [clear]) and restored by [clear].
 *  - Any request that does not end in [Result.Confirmed] / [Result.BuiltInMic]
 *    ([Result.Timeout], [Result.RequestRejected], [Result.DeviceUnavailable]) or that is
 *    cancelled restores the audio mode, clears the pending communication device and
 *    removes its listener before returning, so a failed request never leaves the
 *    process in MODE_IN_COMMUNICATION. Calling [clear] afterwards is still safe.
 *  - Cancellation is propagated to the caller after that cleanup.
 */
public class CommunicationRouteController public constructor(
    private val audioManager: AudioManager,
    private val callbackExecutor: Executor,
) : AutoCloseable {
    /** Delivers platform callbacks through [handler] (main looper by default). */
    public constructor(
        audioManager: AudioManager,
        handler: Handler = Handler(Looper.getMainLooper()),
    ) : this(audioManager, Executor { command -> handler.post(command) })

    private val requestMutex = Mutex()
    private val modeLock = Any()
    @Volatile private var activeListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var previousMode: Int = AudioManager.MODE_NORMAL
    private var modeSaved: Boolean = false

    /** Receives every communication-device callback, including route loss. */
    @Volatile public var onRouteChanged: (() -> Unit)? = null

    public val confirmedCommunicationDevice: AudioDeviceIdentity?
        get() = runCatching { audioManager.communicationDevice?.let { AudioDeviceIdentity.from(it) } }
            .getOrNull()

    public sealed interface Result {
        public data class Confirmed(public val device: AudioDeviceIdentity) : Result
        public data object BuiltInMic : Result
        public data object RequestRejected : Result
        public data object Timeout : Result
        public data object DeviceUnavailable : Result
    }

    public suspend fun requestRoute(
        target: AudioDeviceInfo?,
        audioMode: CaptureAudioMode = CaptureAudioMode.IN_COMMUNICATION,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Result = requestMutex.withLock {
        val result = try {
            requestRouteLocked(target, audioMode, timeoutMs)
        } catch (e: CancellationException) {
            discardRequest()
            throw e
        }
        when (result) {
            is Result.Confirmed, Result.BuiltInMic -> Unit
            Result.RequestRejected, Result.Timeout, Result.DeviceUnavailable -> discardRequest()
        }
        result
    }

    private suspend fun requestRouteLocked(
        target: AudioDeviceInfo?,
        audioMode: CaptureAudioMode,
        timeoutMs: Long,
    ): Result {
        saveModeOnce()
        audioManager.mode = when (audioMode) {
            CaptureAudioMode.NORMAL -> AudioManager.MODE_NORMAL
            CaptureAudioMode.IN_COMMUNICATION -> AudioManager.MODE_IN_COMMUNICATION
        }

        if (target == null) {
            audioManager.clearCommunicationDevice()
            return Result.BuiltInMic
        }
        val targetIdentity = runCatching { AudioDeviceIdentity.from(target) }.getOrNull()
            ?: return Result.DeviceUnavailable
        if (currentStableId() == targetIdentity.stableId) return Result.Confirmed(targetIdentity)

        return awaitConfirmation(target, targetIdentity.stableId, timeoutMs)
    }

    public fun isConfirmedOn(stableId: String?): Boolean = currentStableId() == stableId

    /** Removes the listener, clears the communication device and restores the saved mode (once). */
    public fun clear(): Unit {
        removeActiveListener()
        runCatching { audioManager.clearCommunicationDevice() }
        restoreMode()
        onRouteChanged = null
    }

    override fun close() {
        clear()
    }

    /**
     * Waits for a matching communication-device callback. A single
     * [CompletableDeferred] is the atomic completion guard: whichever of the
     * listener, the rejection short-circuit or the already-confirmed re-check
     * completes first wins; later completions are no-ops.
     */
    private suspend fun awaitConfirmation(
        target: AudioDeviceInfo,
        desiredStableId: String,
        timeoutMs: Long,
    ): Result {
        val completion = CompletableDeferred<Result>()
        val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
            onRouteChanged?.invoke()
            val identity = device?.let { runCatching { AudioDeviceIdentity.from(it) }.getOrNull() }
            if (identity?.stableId == desiredStableId) {
                completion.complete(Result.Confirmed(identity))
            }
        }
        removeActiveListener()
        activeListener = listener
        try {
            audioManager.addOnCommunicationDeviceChangedListener(callbackExecutor, listener)
            val accepted = runCatching { audioManager.setCommunicationDevice(target) }
                .getOrDefault(false)
            if (!accepted) {
                completion.complete(Result.RequestRejected)
            } else {
                // The callback may have fired before the listener was observable.
                confirmedCommunicationDevice
                    ?.takeIf { it.stableId == desiredStableId }
                    ?.let { completion.complete(Result.Confirmed(it)) }
            }
            return withTimeoutOrNull(timeoutMs) { completion.await() } ?: Result.Timeout
        } finally {
            if (activeListener === listener) removeActiveListener()
        }
    }

    /** Failure/cancel cleanup: no pending request, no stuck communication mode. */
    private fun discardRequest() {
        removeActiveListener()
        runCatching { audioManager.clearCommunicationDevice() }
        restoreMode()
    }

    private fun saveModeOnce() {
        synchronized(modeLock) {
            if (!modeSaved) {
                previousMode = audioManager.mode
                modeSaved = true
            }
        }
    }

    private fun restoreMode() {
        synchronized(modeLock) {
            if (modeSaved) {
                modeSaved = false
                val mode = previousMode
                runCatching { audioManager.mode = mode }
            }
        }
    }

    private fun currentStableId(): String? = confirmedCommunicationDevice?.stableId

    private fun removeActiveListener() {
        val listener = activeListener ?: return
        activeListener = null
        runCatching { audioManager.removeOnCommunicationDeviceChangedListener(listener) }
    }

    public companion object {
        public const val DEFAULT_TIMEOUT_MS: Long = 8_000L
    }
}
