package com.robustbluetoothheadsetvoicenotes.recorder.state

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceKind
import com.robustbluetoothheadsetvoicenotes.router.BluetoothAudioRouter
import com.robustbluetoothheadsetvoicenotes.router.RouteLossDecision
import com.robustbluetoothheadsetvoicenotes.router.RouteLossDetector
import com.robustbluetoothheadsetvoicenotes.router.RouterPermissions
import com.robustbluetoothheadsetvoicenotes.recorder.engine.AudioRecordEngine
import com.robustbluetoothheadsetvoicenotes.recorder.engine.MediaRecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.engine.RecordingEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioMode
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderConfig
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.model.RouteStatus
import com.robustbluetoothheadsetvoicenotes.recorder.permission.ScopedPermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** App recorder state machine backed by the publishable Bluetooth router. */
class RecorderCoordinator(
    private val context: Context,
    private val router: BluetoothAudioRouter,
    private val routeLossDetector: RouteLossDetector = RouteLossDetector(),
    private val outputDir: File = context.getExternalFilesDir(null) ?: context.filesDir,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    fun interface StateListener { fun onStateChanged(state: RecorderState) }

    private val listeners = CopyOnWriteArrayList<StateListener>()
    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile var state: RecorderState = RecorderStateMachine.idle()
        private set

    @Volatile private var engine: RecordingEngine? = null
    @Volatile private var activeConfig: RecorderConfig? = null
    private var routeLossJob: Job? = null

    /** Session device was listed at the previous route signal (edge detector for D1b). */
    @Volatile private var sessionDeviceAvailable: Boolean = true
    private val routerListener = BluetoothAudioRouter.Listener { onRouteSignal() }

    fun addListener(listener: StateListener) {
        listeners.addIfAbsent(listener)
        listener.onStateChanged(state)
    }

    fun removeListener(listener: StateListener) = listeners.remove(listener)
    fun startRegistry() = router.start(routerListener)
    fun stopRegistry() = router.removeListener(routerListener)

    private fun publish(next: RecorderState) {
        state = next
        listeners.forEach { listener -> mainHandler.post { listener.onStateChanged(next) } }
    }

    suspend fun start(config: RecorderConfig): RecorderState = mutex.withLock {
        if (state.phase != RecorderStatePhase.IDLE && state.phase != RecorderStatePhase.ERROR) {
            return@withLock state
        }
        if (!ScopedPermissions.hasRecordAudio(context)) {
            return@withLock fail("PERMISSION_DENIED", "RECORD_AUDIO permission is required.")
        }
        if (RouterPermissions.requiresBluetoothPermission(config.selectedStableId) &&
            !RouterPermissions.hasBluetoothConnect(context)
        ) {
            return@withLock fail(
                "BLUETOOTH_PERMISSION_DENIED",
                "BLUETOOTH_CONNECT is required only for Bluetooth routing.",
            )
        }
        validate(config)?.let { return@withLock fail("INVALID_CONFIG", it) }

        cleanupEngine()
        router.clear()
        activeConfig = config
        routeLossDetector.reset()
        routeLossJob?.cancel()
        sessionDeviceAvailable = true
        publish(RecorderStateMachine.preparing(config.engine, config.selectedStableId))

        val targetIdentity = config.selectedStableId?.let { selectedId ->
            router.snapshot().devices.communication.firstOrNull { it.stableId == selectedId }
        }
        if (config.selectedStableId != null && targetIdentity == null) {
            return@withLock fail("DEVICE_UNAVAILABLE", "Requested device is unavailable.")
        }
        if (targetIdentity?.kind == AudioDeviceKind.BLUETOOTH_SCO && config.channelCount != 1) {
            return@withLock fail("INVALID_CONFIG", "Classic Bluetooth SCO capture is mono.")
        }

        publish(RecorderStateMachine.awaitingRoute(state))
        val routeResult = router.select(config.selectedStableId, config.audioMode)
        if (routeResult !is BluetoothAudioRouter.SelectionResult.Confirmed &&
            routeResult !is BluetoothAudioRouter.SelectionResult.BuiltInMic
        ) {
            router.clear()
            return@withLock fail(
                "ROUTE_REQUEST_FAILED",
                "Communication route not confirmed: ${routeResult::class.simpleName}",
            )
        }

        val preferredInput = router.resolvePreferredInput(config.selectedStableId)
        if (config.selectedStableId != null && preferredInput == null) {
            router.clear()
            return@withLock fail("DEVICE_UNAVAILABLE", "Requested device is not a capture input.")
        }

        val output = File(outputDir, "rec_${System.currentTimeMillis()}.m4a")
        val recordingEngine = buildEngine(config)
        engine = recordingEngine
        val startFailure = runCatching {
            withContext(Dispatchers.IO) {
                recordingEngine.prepare(
                    output.absolutePath,
                    config.sampleRate,
                    config.channelCount,
                    config.bitRate,
                    config.audioSource.androidValue,
                    preferredInput,
                )
                recordingEngine.setRouteChangeListener { onRouteSignal() }
                recordingEngine.start()
            }
        }.exceptionOrNull()
        if (startFailure != null) {
            cleanupEngine()
            router.clear()
            output.delete()
            return@withLock fail(
                "RECORDER_START_FAILED",
                startFailure.message ?: "Recorder failed to start.",
            )
        }

        val recorderRoutedId = awaitExpectedRecorderRoute(recordingEngine, config.selectedStableId)
        val routeStatus = router.routeStatus(config.selectedStableId, recorderRoutedId)
        val verified = RecorderStateMachine.afterRouteVerification(
            state,
            routeStatus.communicationStableId,
            routeStatus.recorderRoutedStableId,
            output.absolutePath,
        )
        if (verified.phase != RecorderStatePhase.RECORDING) {
            runCatching { withContext(Dispatchers.IO) { recordingEngine.stop() } }
            cleanupEngine()
            router.clear()
            output.delete()
            return@withLock publishAndReturn(verified)
        }
        publish(verified)
        // Callbacks fired while AWAITING_ROUTE were ignored; re-check now that
        // the session is RECORDING (also releases the engine's route gate).
        onRouteSignal()
        verified
    }

    suspend fun pause(): RecorderState = mutex.withLock {
        val recordingEngine = engine ?: return@withLock state
        if (state.phase != RecorderStatePhase.RECORDING) return@withLock state
        runCatching { recordingEngine.pause() }.onFailure {
            return@withLock fail("PAUSE_FAILED", it.message ?: "Pause failed")
        }
        publishAndReturn(RecorderStateMachine.pausedByUser(state))
    }

    suspend fun resume(): RecorderState = mutex.withLock {
        if (state.phase != RecorderStatePhase.PAUSED &&
            state.phase != RecorderStatePhase.PAUSED_ROUTE_LOST
        ) return@withLock state
        attemptVerifiedResume(engine ?: return@withLock state)
    }

    /** Result of resuming a paused engine; [route] is null when the engine refused to resume. */
    private class ResumeAttempt(val route: RouteStatus?, val failure: String?)

    private fun isDeviceAvailable(stableId: String?): Boolean =
        stableId == null ||
            router.snapshot().devices.communication.any { it.stableId == stableId }

    /**
     * Re-requests [target]'s route and points the paused engine at it. True when
     * the engine may be resumed. The recorder-routed device is NOT required here:
     * a paused AudioRecord is stopped and reports no routed device; recorder-level
     * proof is taken after resume ([resumeAndVerify]).
     */
    private suspend fun rerouteForResume(
        recordingEngine: RecordingEngine,
        target: String?,
        audioMode: CaptureAudioMode,
    ): Boolean {
        val available = isDeviceAvailable(target)
        if (!available) return false
        val result = router.select(target, audioMode)
        if (result !is BluetoothAudioRouter.SelectionResult.Confirmed &&
            result !is BluetoothAudioRouter.SelectionResult.BuiltInMic
        ) return false
        val preferred = router.resolvePreferredInput(target)
        if (target != null && preferred == null) return false
        recordingEngine.setPreferredInput(preferred)
        return RecorderRoutePolicy.canResumePausedEngine(
            target,
            available,
            router.isCommunicationConfirmedOn(target),
        )
    }

    private suspend fun resumeAndVerify(
        recordingEngine: RecordingEngine,
        target: String?,
    ): ResumeAttempt {
        val failure = runCatching { recordingEngine.resume() }.exceptionOrNull()
        if (failure != null) return ResumeAttempt(null, failure.message ?: "Resume failed")
        val routedId = awaitExpectedRecorderRoute(recordingEngine, target)
        return ResumeAttempt(router.routeStatus(target, routedId), null)
    }

    private suspend fun attemptVerifiedResume(recordingEngine: RecordingEngine): RecorderState {
        val config = activeConfig ?: return state
        if (state.phase == RecorderStatePhase.PAUSED_ROUTE_LOST && !config.allowSameDeviceResume) {
            return state
        }
        val target = config.selectedStableId
        if (!rerouteForResume(recordingEngine, target, config.audioMode)) {
            return publishAndReturn(
                RecorderStateMachine.rejected(
                    state,
                    "RESUME_ROUTE_UNAVAILABLE",
                    "Could not re-establish the requested input; staying paused.",
                ),
            )
        }
        val attempt = resumeAndVerify(recordingEngine, target)
        val route = attempt.route
            ?: return fail("RESUME_FAILED", attempt.failure ?: "Resume failed")
        val resumed = RecorderStateMachine.resumed(
            state,
            route.communicationStableId,
            route.recorderRoutedStableId,
        )
        return if (resumed.route.verifiedOnRequestedDevice) {
            routeLossDetector.reset()
            val published = publishAndReturn(resumed)
            onRouteSignal()
            published
        } else {
            runCatching { recordingEngine.pause() }
            publishAndReturn(
                RecorderStateMachine.switchFailed(
                    state,
                    state.phase,
                    route.communicationStableId,
                    route.recorderRoutedStableId,
                    "RESUME_ROUTE_NOT_VERIFIED",
                    RecorderRoutePolicy.switchFailureMessage(
                        target,
                        route.communicationStableId,
                        route.recorderRoutedStableId,
                    ),
                ),
            )
        }
    }

    /**
     * D1: change the session's input device while RECORDING / PAUSED /
     * PAUSED_ROUTE_LOST. The rules live in [RecorderRoutePolicy.planSwitch].
     * The session's requested device changes only after verification; on any
     * failure the session stays paused with an error code and truthful route.
     */
    suspend fun switchInput(stableId: String?): RecorderState = mutex.withLock {
        val recordingEngine = engine
        val config = activeConfig
        if (recordingEngine == null || config == null) {
            return@withLock publishAndReturn(
                RecorderStateMachine.rejected(
                    state,
                    RecorderRoutePolicy.CODE_SWITCH_NOT_ALLOWED,
                    "No active recording session.",
                ),
            )
        }
        val targetIdentity = stableId?.let { id ->
            router.snapshot().devices.communication.firstOrNull { it.stableId == id }
        }
        val plan = RecorderRoutePolicy.planSwitch(
            phase = state.phase,
            sessionStableId = config.selectedStableId,
            targetStableId = stableId,
            targetAvailable = stableId == null || targetIdentity != null,
            bluetoothPermissionMissing = RouterPermissions.requiresBluetoothPermission(stableId) &&
                !RouterPermissions.hasBluetoothConnect(context),
            monoRequiredButConfiguredStereo =
                targetIdentity?.kind == AudioDeviceKind.BLUETOOTH_SCO && config.channelCount != 1,
        )
        when (plan) {
            RecorderRoutePolicy.SwitchPlan.Noop -> state
            is RecorderRoutePolicy.SwitchPlan.Reject -> publishAndReturn(
                RecorderStateMachine.rejected(state, plan.code, plan.message),
            )
            is RecorderRoutePolicy.SwitchPlan.Proceed ->
                performSwitch(recordingEngine, config, stableId, plan)
        }
    }

    private suspend fun performSwitch(
        recordingEngine: RecordingEngine,
        config: RecorderConfig,
        target: String?,
        plan: RecorderRoutePolicy.SwitchPlan.Proceed,
    ): RecorderState {
        val startPhase = state.phase
        routeLossJob?.cancel()
        routeLossJob = null
        if (plan.pauseFirst) {
            runCatching { recordingEngine.pause() }.onFailure {
                return fail("PAUSE_FAILED", it.message ?: "Pause failed")
            }
            publish(RecorderStateMachine.pausedForSwitch(state))
        }
        val targetConfig = config.copy(selectedStableId = target)
        if (!rerouteForResume(recordingEngine, target, config.audioMode)) {
            return failSwitch(
                startPhase,
                target,
                router.routeStatus(config.selectedStableId, recordingEngine.routedDevice?.stableId),
            )
        }
        if (!plan.resumeAfter) {
            // Re-route only: the session stays paused. The recorder layer cannot be
            // observed while paused; resume() proves it and pauses again if it fails.
            val rerouted = router.routeStatus(target, recordingEngine.routedDevice?.stableId)
            activeConfig = targetConfig
            sessionDeviceAvailable = true
            return publishAndReturn(
                RecorderStateMachine.switchCommitted(
                    state,
                    state.phase,
                    target,
                    rerouted.communicationStableId,
                    rerouted.recorderRoutedStableId,
                ),
            )
        }
        val attempt = resumeAndVerify(recordingEngine, target)
        val route = attempt.route
            ?: return fail("RESUME_FAILED", attempt.failure ?: "Resume failed")
        val resumed = RecorderStateMachine.switchCommitted(
            state,
            RecorderStatePhase.RECORDING,
            target,
            route.communicationStableId,
            route.recorderRoutedStableId,
        )
        if (!resumed.route.verifiedOnRequestedDevice) {
            runCatching { recordingEngine.pause() }
            return failSwitch(startPhase, target, route)
        }
        activeConfig = targetConfig
        sessionDeviceAvailable = true
        routeLossDetector.reset()
        val published = publishAndReturn(resumed)
        // Release the engine's route gate / start watching the new device.
        onRouteSignal()
        return published
    }

    /** Stay paused; keep the old requested device; report the layers as they really are. */
    private fun failSwitch(
        startPhase: RecorderStatePhase,
        target: String?,
        actual: RouteStatus,
    ): RecorderState = publishAndReturn(
        RecorderStateMachine.switchFailed(
            state,
            RecorderRoutePolicy.phaseAfterFailedSwitch(startPhase),
            actual.communicationStableId,
            actual.recorderRoutedStableId,
            RecorderRoutePolicy.CODE_SWITCH_ROUTE_FAILED,
            RecorderRoutePolicy.switchFailureMessage(
                target,
                actual.communicationStableId,
                actual.recorderRoutedStableId,
            ),
        ),
    )

    /**
     * D1b: the same requested device came back while PAUSED_ROUTE_LOST. Re-checks
     * under the mutex that nothing changed, then resumes only after both layers
     * reconfirm. Never resumes onto another device.
     */
    private fun scheduleAutoResume(expectedStableId: String?) {
        scope.launch { mutex.withLock { autoResumeLocked(expectedStableId) } }
    }

    private suspend fun autoResumeLocked(expectedStableId: String?) {
        val config = activeConfig ?: return
        val recordingEngine = engine ?: return
        if (state.phase != RecorderStatePhase.PAUSED_ROUTE_LOST) return
        if (config.selectedStableId != expectedStableId) return
        attemptVerifiedResume(recordingEngine)
    }

    suspend fun stop(): RecorderState = mutex.withLock {
        if (state.phase == RecorderStatePhase.IDLE) return@withLock state
        routeLossJob?.cancel()
        routeLossJob = null
        publish(RecorderStateMachine.stopping(state))
        runCatching { withContext(Dispatchers.IO) { engine?.stop() } }
        cleanupEngine()
        router.clear()
        routeLossDetector.reset()
        activeConfig = null
        publishAndReturn(RecorderStateMachine.idle())
    }

    private fun onRouteSignal() {
        val config = activeConfig ?: return
        val sessionId = config.selectedStableId
        val available = isDeviceAvailable(sessionId)
        val wasAvailable = sessionDeviceAvailable
        sessionDeviceAvailable = available
        when (state.phase) {
            RecorderStatePhase.RECORDING -> evaluateLiveRoute(config)
            RecorderStatePhase.PAUSED_ROUTE_LOST -> {
                if (RecorderRoutePolicy.shouldAutoResume(
                        state.phase,
                        config.allowSameDeviceResume,
                        sessionId,
                        wasAvailable,
                        available,
                    )
                ) {
                    scheduleAutoResume(sessionId)
                }
            }
            else -> Unit
        }
    }

    private fun evaluateLiveRoute(config: RecorderConfig) {
        // Built-in-mic sessions are watched too: a Bluetooth device connecting
        // mid-recording can move the input away from the phone mic.
        when (val decision = evaluateRoute(config)) {
            RouteLossDecision.KeepRecording -> {
                routeLossJob?.cancel()
                routeLossJob = null
                engine?.confirmRoute()
            }
            RouteLossDecision.PauseNow -> {
                // Wrong-device audio may already be written: no debounce.
                routeLossJob?.cancel()
                routeLossJob = scope.launch { pauseIfRouteStillLost() }
            }
            is RouteLossDecision.Pending -> {
                if (routeLossJob?.isActive != true) scheduleRouteRecheck(decision.untilMs)
            }
        }
    }

    private fun evaluateRoute(config: RecorderConfig): RouteLossDecision {
        val requested = config.selectedStableId
        return routeLossDetector.evaluate(
            SystemClock.elapsedRealtime(),
            requested,
            requested == null || router.isCommunicationConfirmedOn(requested),
            engine?.routedDevice?.stableId,
        )
    }

    private fun scheduleRouteRecheck(untilMs: Long) {
        routeLossJob = scope.launch {
            delay((untilMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            pauseIfRouteStillLost()
        }
    }

    /** Re-evaluates under the mutex; pauses only if the loss is still current. */
    private suspend fun pauseIfRouteStillLost() {
        mutex.withLock {
            val config = activeConfig ?: return@withLock
            if (state.phase != RecorderStatePhase.RECORDING) return@withLock
            when (val decision = evaluateRoute(config)) {
                RouteLossDecision.KeepRecording -> engine?.confirmRoute()
                RouteLossDecision.PauseNow -> {
                    runCatching { engine?.pause() }
                    publish(RecorderStateMachine.pausedByRouteLoss(state))
                }
                is RouteLossDecision.Pending -> scheduleRouteRecheck(decision.untilMs)
            }
        }
    }

    private suspend fun awaitExpectedRecorderRoute(
        recordingEngine: RecordingEngine,
        requestedStableId: String?,
    ): String? = withTimeoutOrNull(RECORDER_ROUTE_TIMEOUT_MS) {
        while (true) {
            val identity = recordingEngine.routedDevice
            val matches = if (requestedStableId == null) {
                identity?.kind == AudioDeviceKind.BUILTIN_MIC
            } else {
                identity?.stableId == requestedStableId
            }
            if (matches) return@withTimeoutOrNull identity?.stableId
            delay(25)
        }
        @Suppress("UNREACHABLE_CODE") null
    } ?: recordingEngine.routedDevice?.stableId

    private fun validate(config: RecorderConfig): String? = when {
        config.sampleRate <= 0 -> "Sample rate must be positive."
        config.bitRate <= 0 -> "AAC bitrate must be positive."
        config.channelCount !in 1..2 -> "Only mono or stereo is supported."
        else -> null
    }

    private fun buildEngine(config: RecorderConfig): RecordingEngine = when (config.engine) {
        RecorderEngine.MEDIA_RECORDER -> MediaRecorderEngine(context)
        RecorderEngine.AUDIO_RECORD -> AudioRecordEngine(
            config.enableNoiseSuppressor,
            config.enableAcousticEchoCanceler,
            config.enableAutomaticGainControl,
        )
    }

    fun activeEffectFlags(): Triple<Boolean, Boolean, Boolean> {
        val audioRecordEngine = engine as? AudioRecordEngine
            ?: return Triple(false, false, false)
        return Triple(
            audioRecordEngine.noiseSuppressorEnabled,
            audioRecordEngine.echoCancelerEnabled,
            audioRecordEngine.gainControlEnabled,
        )
    }

    private fun cleanupEngine() {
        engine?.let {
            runCatching { it.setRouteChangeListener(null) }
            runCatching { it.release() }
        }
        engine = null
    }

    private fun fail(code: String, message: String): RecorderState =
        publishAndReturn(RecorderStateMachine.error(state, code, message))

    private fun publishAndReturn(next: RecorderState): RecorderState {
        publish(next)
        return next
    }

    companion object {
        private const val RECORDER_ROUTE_TIMEOUT_MS = 3_000L

        fun create(context: Context): RecorderCoordinator {
            val app = context.applicationContext
            return RecorderCoordinator(app, BluetoothAudioRouter(app))
        }
    }
}
