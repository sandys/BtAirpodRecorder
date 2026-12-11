package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/** Requests and confirms public Android communication routes on API 31+. */
public class CommunicationRouteController public constructor(
    private val audioManager: AudioManager,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    private val mainExecutor: Executor = Executor { command -> handler.post(command) }
    @Volatile private var activeListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    @Volatile private var previousMode: Int = AudioManager.MODE_NORMAL
    @Volatile private var modeSaved: Boolean = false

    /** Receives every communication-device callback, including route loss. */
    @Volatile public var onRouteChanged: (() -> Unit)? = null

    public val confirmedCommunicationDevice: AudioDeviceIdentity?
        get() = audioManager.communicationDevice?.let { AudioDeviceIdentity.from(it) }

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
    ): Result {
        if (!modeSaved) {
            previousMode = audioManager.mode
            modeSaved = true
        }
        audioManager.mode = when (audioMode) {
            CaptureAudioMode.NORMAL -> AudioManager.MODE_NORMAL
            CaptureAudioMode.IN_COMMUNICATION -> AudioManager.MODE_IN_COMMUNICATION
        }

        if (target == null) {
            audioManager.clearCommunicationDevice()
            return Result.BuiltInMic
        }
        val targetIdentity = AudioDeviceIdentity.from(target)
        if (currentStableId() == targetIdentity.stableId) return Result.Confirmed(targetIdentity)

        return suspendOnConfirmation(targetIdentity.stableId, timeoutMs) {
            if (audioManager.setCommunicationDevice(target)) null else Result.RequestRejected
        } ?: Result.Timeout
    }

    public fun isConfirmedOn(stableId: String?): Boolean = currentStableId() == stableId

    public fun clear(): Unit { removeActiveListener()
    runCatching { audioManager.clearCommunicationDevice() }
    if (modeSaved) runCatching { audioManager.mode = previousMode }
    modeSaved = false
    onRouteChanged = null }

    override fun close() {
        clear()
    }

    private suspend fun suspendOnConfirmation(
        desiredStableId: String,
        timeoutMs: Long,
        request: () -> Result?,
    ): Result? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            removeActiveListener()
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                onRouteChanged?.invoke()
                val identity = device?.let { AudioDeviceIdentity.from(it) }
                if (identity?.stableId == desiredStableId && continuation.isActive) {
                    continuation.resume(Result.Confirmed(identity))
                }
            }
            activeListener = listener
            audioManager.addOnCommunicationDeviceChangedListener(mainExecutor, listener)
            continuation.invokeOnCancellation {
                if (activeListener === listener) removeActiveListener()
            }
            val shortCircuit = runCatching(request).getOrElse { Result.RequestRejected }
            if (shortCircuit != null && continuation.isActive) {
                removeActiveListener()
                continuation.resume(shortCircuit)
            } else if (currentStableId() == desiredStableId && continuation.isActive) {
                confirmedCommunicationDevice?.let {
                    continuation.resume(Result.Confirmed(it))
                }
            }
        }
    }

    private fun currentStableId(): String? = confirmedCommunicationDevice?.stableId

    private fun removeActiveListener() {
        activeListener?.let {
            runCatching { audioManager.removeOnCommunicationDeviceChangedListener(it) }
        }
        activeListener = null
    }

    public companion object {
        public const val DEFAULT_TIMEOUT_MS: Long = 8_000L
    }
}
