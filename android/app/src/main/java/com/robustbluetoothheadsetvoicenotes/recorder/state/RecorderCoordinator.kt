package com.robustbluetoothheadsetvoicenotes.recorder.state

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.robustbluetoothheadsetvoicenotes.recorder.events.EventReason
import com.robustbluetoothheadsetvoicenotes.recorder.events.EventSeverity
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEventHub
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEventLog
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvents
import com.robustbluetoothheadsetvoicenotes.recorder.events.RouteLossReason
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceIdentity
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * App recorder state machine backed by the publishable Bluetooth router.
 *
 * Hardening semantics (decision 28):
 *
 * - **Caller cancellation never aborts an operation.** Every public suspend
 *   operation runs as an `async` in the coordinator-owned [scope] (a process-level
 *   scope: the coordinator is a singleton held by `RecorderSessionOwner`). When the
 *   caller is cancelled (for example the RN module scope in `invalidate()`), only
 *   the wait is cancelled; start/stop/switch/resume run to completion, so audio
 *   mode, communication route, engine, file and phase can never be left stuck.
 *   The cancellation is rethrown to that caller; nothing swallows it.
 * - **stop() cancels in-flight start/switch/resume.** [stop] cancels those
 *   operations (and any auto-resume) *before* queuing for the mutex, so it does not
 *   wait behind a slow route request. A cancelled start tears down whatever it had
 *   built (engine, route, partial file) under [NonCancellable]; its caller gets an
 *   ERROR state with code START_CANCELLED; cancelled switch/resume callers get the
 *   current state. Stop then finishes the cleanup under the mutex.
 * - **Any unexpected throwable** in an operation terminates the session safely
 *   ([terminateWithError]): engine finalized-or-discarded, route cleared, phase ERROR.
 * - **Engine failure** (encoder/muxer/recorder died): ERROR / ENGINE_FAILED, the
 *   output is kept only if the engine could still finalize it, otherwise deleted.
 * - **Failed pause** is unrecoverable (the engine may still be capturing): the
 *   engine is stopped and finalized (kept only if valid), phase ERROR / PAUSE_FAILED.
 * - **Failed stop finalization** (for example a recording too short for any frame):
 *   the corrupt file is deleted and the result is IDLE with errorCode STOP_FAILED.
 */
class RecorderCoordinator(
    private val context: Context,
    private val router: BluetoothAudioRouter,
    private val routeLossDetector: RouteLossDetector = RouteLossDetector(),
    private val outputDir: File = context.getExternalFilesDir(null) ?: context.filesDir,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, t -> Log.e("RecorderCoordinator", "Unhandled error", t) },
    ),
    /**
     * Observability only (decision 29): records why the recorder paused/resumed etc.
     * Nothing here changes behaviour; every call is guarded by [ev].
     */
    val events: RecorderEvents = RecorderEvents(
        RecorderEventLog(),
        wallClock = { System.currentTimeMillis() },
        uptimeClock = { SystemClock.elapsedRealtime() },
    ),
) {
    fun interface StateListener { fun onStateChanged(state: RecorderState) }

    private val listeners = CopyOnWriteArrayList<StateListener>()
    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Operations that [stop] may cancel (start / switch / resume / auto-resume). */
    private val inflight: MutableSet<Job> = ConcurrentHashMap.newKeySet<Job>()

    @Volatile var state: RecorderState = RecorderStateMachine.idle()
        private set

    @Volatile private var engine: RecordingEngine? = null
    @Volatile private var activeConfig: RecorderConfig? = null
    @Volatile private var activeOutput: File? = null

    /** Touched from the main looper and Default threads: always via the atomic ref. */
    private val routeLossJob = AtomicReference<Job?>(null)
    private val autoResumeJob = AtomicReference<Job?>(null)

    /** Session device was listed at the previous route signal (edge detector for D1b). */
    @Volatile private var sessionDeviceAvailable: Boolean = true
    private val routerListener = BluetoothAudioRouter.Listener { snapshot ->
        observeRouter(snapshot)
        onRouteSignal()
    }

    /** Never lets an event-log failure reach recorder logic. */
    private inline fun ev(block: RecorderEvents.() -> Unit) {
        try {
            events.block()
        } catch (e: Exception) {
            Log.w(TAG, "event log failed", e)
        }
    }

    private fun AudioDeviceIdentity.toEventDevice() =
        RecorderEvents.DeviceInfo(stableId, productName, kind.name)

    /** Device connect/disconnect and communication-device changes come from router snapshots. */
    private fun observeRouter(snapshot: BluetoothAudioRouter.Snapshot) {
        ev {
            onDevices(snapshot.devices.communication.map { it.toEventDevice() })
            onCommunicationDevice(snapshot.communicationDevice?.toEventDevice())
        }
    }

    /** Route/phase facts for an event; defaults read the live state. */
    private fun evCtx(
        before: RecorderStatePhase?,
        after: RecorderStatePhase? = state.phase,
        requested: String? = state.route.requestedStableId,
        communication: String? = state.route.communicationStableId,
        recorder: String? = state.route.recorderRoutedStableId,
    ) = RecorderEvents.EventContext(before?.name, after?.name, requested, communication, recorder)

    private fun configSummary(config: RecorderConfig): Map<String, String> = mapOf(
        "engine" to config.engine.name,
        "sampleRate" to config.sampleRate.toString(),
        "bitRate" to config.bitRate.toString(),
        "channels" to config.channelCount.toString(),
        "audioSource" to config.audioSource.name,
        "audioMode" to config.audioMode.name,
        "allowSameDeviceResume" to config.allowSameDeviceResume.toString(),
    )

    /** Which resume path is running (user / automatic attempt n of max). */
    private class ResumeOrigin(
        val kind: RecorderEvents.ResumeKind,
        val attempt: Int = 0,
        val max: Int = 0,
    ) {
        val label: String? get() = if (kind == RecorderEvents.ResumeKind.AUTO) "$attempt/$max" else null
    }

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

    // ---------------------------------------------------------------- operations

    /**
     * Runs [body] under the mutex in the coordinator scope so it completes even if
     * the caller is cancelled. When the operation itself was cancelled by [stop]
     * (and the caller is still active) [onCancelledByStop] supplies the result.
     */
    private suspend fun runOperation(
        cancellableByStop: Boolean,
        onCancelledByStop: () -> RecorderState = { state },
        body: suspend () -> RecorderState,
    ): RecorderState {
        val op: Deferred<RecorderState> = scope.async { mutex.withLock { body() } }
        if (cancellableByStop) trackCancellable(op)
        return try {
            op.await()
        } catch (e: CancellationException) {
            // Caller cancelled -> propagate (the operation keeps running).
            // Otherwise the operation was cancelled by stop().
            currentCoroutineContext().ensureActive()
            onCancelledByStop()
        }
    }

    private fun trackCancellable(job: Job) {
        inflight.add(job)
        job.invokeOnCompletion { inflight.remove(job) }
    }

    /** Fire-and-forget locked work in the coordinator scope (not tied to any caller). */
    private fun launchLocked(cancellableByStop: Boolean, body: suspend () -> Unit): Job {
        val job = scope.launch { mutex.withLock { body() } }
        if (cancellableByStop) trackCancellable(job)
        return job
    }

    /** Cancellation propagates; any other throwable terminates the session safely. */
    private suspend fun guarded(code: String, body: suspend () -> RecorderState): RecorderState =
        try {
            body()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "$code: unexpected failure", t)
            terminateWithError(code, t.message ?: t.javaClass.simpleName)
        }

    suspend fun start(config: RecorderConfig): RecorderState = runOperation(
        cancellableByStop = true,
        onCancelledByStop = {
            ev {
                error(
                    "START_CANCELLED",
                    "Start was cancelled by stop().",
                    evCtx(state.phase, RecorderStatePhase.ERROR),
                    endsSession = false,
                    severity = EventSeverity.WARNING,
                )
            }
            RecorderStateMachine.error(state, "START_CANCELLED", "Start was cancelled by stop().")
        },
    ) {
        try {
            startLocked(config)
        } catch (e: CancellationException) {
            abortSession(finalizeEngine = true)
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            abortSession(finalizeEngine = true)
            failStart("START_FAILED", t.message ?: t.javaClass.simpleName)
        }
    }

    private suspend fun startLocked(config: RecorderConfig): RecorderState {
        if (state.phase != RecorderStatePhase.IDLE && state.phase != RecorderStatePhase.ERROR) {
            return state
        }
        ev {
            startRequested(
                config.selectedStableId,
                configSummary(config),
                evCtx(
                    state.phase,
                    RecorderStatePhase.PREPARING,
                    requested = config.selectedStableId,
                    communication = null,
                    recorder = null,
                ),
            )
        }
        if (!ScopedPermissions.hasRecordAudio(context)) {
            return fail("PERMISSION_DENIED", "RECORD_AUDIO permission is required.")
        }
        if (RouterPermissions.requiresBluetoothPermission(config.selectedStableId) &&
            !RouterPermissions.hasBluetoothConnect(context)
        ) {
            return fail(
                "BLUETOOTH_PERMISSION_DENIED",
                "BLUETOOTH_CONNECT is required only for Bluetooth routing.",
            )
        }
        validate(config)?.let { return fail("INVALID_CONFIG", it) }

        cleanupEngine()
        router.clear()
        activeConfig = config
        activeOutput = null
        routeLossDetector.reset()
        cancelRouteLossJob()
        cancelAutoResume()
        sessionDeviceAvailable = true
        publish(RecorderStateMachine.preparing(config.engine, config.selectedStableId))

        val targetIdentity = config.selectedStableId?.let { selectedId ->
            router.snapshot().devices.communication.firstOrNull { it.stableId == selectedId }
        }
        if (config.selectedStableId != null && targetIdentity == null) {
            return failStart("DEVICE_UNAVAILABLE", "Requested device is unavailable.")
        }
        if (targetIdentity?.kind == AudioDeviceKind.BLUETOOTH_SCO && config.channelCount != 1) {
            return failStart("INVALID_CONFIG", "Classic Bluetooth SCO capture is mono.")
        }

        publish(RecorderStateMachine.awaitingRoute(state))
        ev {
            stateTransition(
                EventReason.STATE_AWAITING_ROUTE,
                "Requesting the communication route (up to 8 s)",
                evCtx(RecorderStatePhase.PREPARING),
            )
        }
        val routeResult = router.select(config.selectedStableId, config.audioMode)
        if (routeResult !is BluetoothAudioRouter.SelectionResult.Confirmed &&
            routeResult !is BluetoothAudioRouter.SelectionResult.BuiltInMic
        ) {
            router.clear()
            return failStart(
                "ROUTE_REQUEST_FAILED",
                "Communication route not confirmed: ${routeResult::class.simpleName}",
            )
        }

        val preferredInput = router.resolvePreferredInput(config.selectedStableId)
        if (config.selectedStableId != null && preferredInput == null) {
            router.clear()
            return failStart("DEVICE_UNAVAILABLE", "Requested device is not a capture input.")
        }

        val output = File(outputDir, "rec_${System.currentTimeMillis()}.m4a")
        activeOutput = output
        val recordingEngine = buildEngine(config)
        engine = recordingEngine
        recordingEngine.setFailureListener { cause -> onEngineFailure(recordingEngine, cause) }
        var startFailure: Throwable? = null
        try {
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
        } catch (e: CancellationException) {
            throw e // start() cleans up under NonCancellable
        } catch (t: Throwable) {
            startFailure = t
        }
        if (startFailure != null) {
            abortSession(finalizeEngine = false)
            return failStart(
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
            abortSession(finalizeEngine = true)
            ev {
                error(
                    verified.errorCode ?: "ROUTE_VERIFICATION_FAILED",
                    verified.errorMessage ?: "Route not verified.",
                    evCtx(
                        RecorderStatePhase.AWAITING_ROUTE,
                        RecorderStatePhase.ERROR,
                        requested = config.selectedStableId,
                        communication = verified.route.communicationStableId,
                        recorder = verified.route.recorderRoutedStableId,
                    ),
                    endsSession = true,
                )
            }
            return publishAndReturn(verified)
        }
        publish(verified)
        ev {
            startSucceeded(
                evCtx(RecorderStatePhase.AWAITING_ROUTE, RecorderStatePhase.RECORDING),
                output.name,
            )
        }
        // Callbacks fired while AWAITING_ROUTE were ignored; re-check now that
        // the session is RECORDING (also releases the engine's route gate).
        onRouteSignal()
        return verified
    }

    suspend fun pause(): RecorderState {
        cancelAutoResume() // a user action ends auto-resume retries
        return runOperation(cancellableByStop = false) { guarded("PAUSE_FAILED") { pauseLocked() } }
    }

    private suspend fun pauseLocked(): RecorderState {
        val recordingEngine = engine ?: return state
        if (state.phase != RecorderStatePhase.RECORDING) return state
        val failure = runCatching { recordingEngine.pause() }.exceptionOrNull()
        if (failure != null) {
            // The engine may still be capturing: do not report a half-paused session.
            return terminateWithError("PAUSE_FAILED", failure.message ?: "Pause failed")
        }
        ev { userPaused(evCtx(RecorderStatePhase.RECORDING, RecorderStatePhase.PAUSED)) }
        return publishAndReturn(RecorderStateMachine.pausedByUser(state))
    }

    suspend fun resume(): RecorderState {
        cancelAutoResume()
        return runOperation(cancellableByStop = true) {
            guarded("RESUME_FAILED") {
                if (state.phase != RecorderStatePhase.PAUSED &&
                    state.phase != RecorderStatePhase.PAUSED_ROUTE_LOST
                ) {
                    state
                } else {
                    val recordingEngine = engine
                    if (recordingEngine == null) {
                        state
                    } else {
                        attemptVerifiedResume(
                            recordingEngine,
                            ResumeOrigin(RecorderEvents.ResumeKind.USER),
                        )
                    }
                }
            }
        }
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
        val routedId = try {
            awaitExpectedRecorderRoute(recordingEngine, target)
        } catch (e: CancellationException) {
            // Cancelled (stop / user action) after the engine already resumed and before
            // the route was proven: do not leave it capturing while the state says paused.
            runCatching { recordingEngine.pause() }
            throw e
        }
        return ResumeAttempt(router.routeStatus(target, routedId), null)
    }

    private suspend fun attemptVerifiedResume(
        recordingEngine: RecordingEngine,
        origin: ResumeOrigin,
    ): RecorderState {
        val config = activeConfig ?: return state
        if (state.phase == RecorderStatePhase.PAUSED_ROUTE_LOST && !config.allowSameDeviceResume) {
            return state
        }
        val startPhase = state.phase
        val target = config.selectedStableId
        if (!rerouteForResume(recordingEngine, target, config.audioMode)) {
            ev {
                resumeFailed(
                    origin.kind,
                    "RESUME_ROUTE_UNAVAILABLE",
                    "could not re-establish the requested input",
                    evCtx(startPhase, startPhase),
                    origin.label,
                )
            }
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
            ?: return terminateWithError("RESUME_FAILED", attempt.failure ?: "Resume failed")
        val resumedState = RecorderStateMachine.resumed(
            state,
            route.communicationStableId,
            route.recorderRoutedStableId,
        )
        return if (resumedState.route.verifiedOnRequestedDevice) {
            routeLossDetector.reset()
            ev {
                resumed(
                    origin.kind,
                    evCtx(
                        startPhase,
                        RecorderStatePhase.RECORDING,
                        communication = route.communicationStableId,
                        recorder = route.recorderRoutedStableId,
                    ),
                    origin.label,
                )
            }
            val published = publishAndReturn(resumedState)
            onRouteSignal()
            published
        } else {
            runCatching { recordingEngine.pause() }
            ev {
                resumeFailed(
                    origin.kind,
                    "RESUME_ROUTE_NOT_VERIFIED",
                    "route not verified after resume " +
                        "(communication=${route.communicationStableId}, recorder=${route.recorderRoutedStableId})",
                    evCtx(
                        startPhase,
                        startPhase,
                        communication = route.communicationStableId,
                        recorder = route.recorderRoutedStableId,
                    ),
                    origin.label,
                )
            }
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
    suspend fun switchInput(stableId: String?, origin: String = ORIGIN_UNKNOWN): RecorderState {
        cancelAutoResume()
        return runOperation(cancellableByStop = true) {
            guarded("SWITCH_FAILED") { switchInputLocked(stableId, origin) }
        }
    }

    private suspend fun switchInputLocked(stableId: String?, origin: String): RecorderState {
        val recordingEngine = engine
        val config = activeConfig
        if (recordingEngine == null || config == null) {
            ev {
                error(
                    RecorderRoutePolicy.CODE_SWITCH_NOT_ALLOWED,
                    "No active recording session.",
                    evCtx(state.phase, state.phase),
                    endsSession = false,
                    severity = EventSeverity.WARNING,
                )
            }
            return publishAndReturn(
                RecorderStateMachine.rejected(
                    state,
                    RecorderRoutePolicy.CODE_SWITCH_NOT_ALLOWED,
                    "No active recording session.",
                ),
            )
        }
        ev {
            switchRequested(
                config.selectedStableId,
                stableId,
                origin,
                evCtx(state.phase, state.phase, requested = config.selectedStableId),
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
        return when (plan) {
            RecorderRoutePolicy.SwitchPlan.Noop -> {
                // Already on that device: a stale rejected-switch error no longer applies (G6).
                ev { switchNoop(stableId, evCtx(state.phase, state.phase)) }
                val cleared = RecorderStateMachine.errorCleared(state)
                if (cleared === state) state else publishAndReturn(cleared)
            }
            is RecorderRoutePolicy.SwitchPlan.Reject -> {
                ev {
                    error(
                        plan.code,
                        plan.message,
                        evCtx(state.phase, state.phase),
                        endsSession = false,
                        severity = EventSeverity.WARNING,
                    )
                }
                publishAndReturn(RecorderStateMachine.rejected(state, plan.code, plan.message))
            }
            is RecorderRoutePolicy.SwitchPlan.Proceed ->
                performSwitch(recordingEngine, config, stableId, plan, origin)
        }
    }

    private suspend fun performSwitch(
        recordingEngine: RecordingEngine,
        config: RecorderConfig,
        target: String?,
        plan: RecorderRoutePolicy.SwitchPlan.Proceed,
        origin: String,
    ): RecorderState {
        val startPhase = state.phase
        cancelRouteLossJob()
        if (plan.pauseFirst) {
            val failure = runCatching { recordingEngine.pause() }.exceptionOrNull()
            if (failure != null) {
                return terminateWithError("PAUSE_FAILED", failure.message ?: "Pause failed")
            }
            ev { switchPaused(evCtx(startPhase, RecorderStatePhase.PAUSED)) }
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
            ev {
                switchCommitted(
                    config.selectedStableId,
                    target,
                    origin,
                    evCtx(
                        startPhase,
                        state.phase,
                        requested = target,
                        communication = rerouted.communicationStableId,
                        recorder = rerouted.recorderRoutedStableId,
                    ),
                )
            }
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
            ?: return terminateWithError("RESUME_FAILED", attempt.failure ?: "Resume failed")
        val resumedState = RecorderStateMachine.switchCommitted(
            state,
            RecorderStatePhase.RECORDING,
            target,
            route.communicationStableId,
            route.recorderRoutedStableId,
        )
        if (!resumedState.route.verifiedOnRequestedDevice) {
            runCatching { recordingEngine.pause() }
            return failSwitch(startPhase, target, route)
        }
        activeConfig = targetConfig
        sessionDeviceAvailable = true
        routeLossDetector.reset()
        val switchCtx = evCtx(
            state.phase,
            RecorderStatePhase.RECORDING,
            requested = target,
            communication = route.communicationStableId,
            recorder = route.recorderRoutedStableId,
        )
        ev {
            resumed(RecorderEvents.ResumeKind.SWITCH, switchCtx, null)
            switchCommitted(config.selectedStableId, target, origin, switchCtx)
        }
        val published = publishAndReturn(resumedState)
        // Release the engine's route gate / start watching the new device.
        onRouteSignal()
        return published
    }

    /** Stay paused; keep the old requested device; report the layers as they really are. */
    private fun failSwitch(
        startPhase: RecorderStatePhase,
        target: String?,
        actual: RouteStatus,
    ): RecorderState {
        val message = RecorderRoutePolicy.switchFailureMessage(
            target,
            actual.communicationStableId,
            actual.recorderRoutedStableId,
        )
        val after = RecorderRoutePolicy.phaseAfterFailedSwitch(startPhase)
        ev {
            error(
                RecorderRoutePolicy.CODE_SWITCH_ROUTE_FAILED,
                message,
                evCtx(
                    startPhase,
                    after,
                    communication = actual.communicationStableId,
                    recorder = actual.recorderRoutedStableId,
                ),
                endsSession = false,
                severity = EventSeverity.WARNING,
            )
        }
        return publishAndReturn(
            RecorderStateMachine.switchFailed(
                state,
                after,
                actual.communicationStableId,
                actual.recorderRoutedStableId,
                RecorderRoutePolicy.CODE_SWITCH_ROUTE_FAILED,
                message,
            ),
        )
    }

    // ------------------------------------------------------------- auto-resume

    /**
     * D1b + G4: the same requested device came back while PAUSED_ROUTE_LOST.
     * Re-checks under the mutex that nothing changed, then resumes only after both
     * layers reconfirm; never onto another device. If confirmation fails, retries
     * per [RecorderRoutePolicy.autoResumeRetryDelayMs] (1 s, 2 s, 4 s). The retry
     * loop is cancelled by any user action, by stop(), and replaced by a newer edge.
     */
    private fun scheduleAutoResume(expectedStableId: String?) {
        val job = scope.launch(start = CoroutineStart.LAZY) { runAutoResume(expectedStableId) }
        autoResumeJob.getAndSet(job)?.cancel()
        job.start()
    }

    private fun cancelAutoResume() {
        autoResumeJob.getAndSet(null)?.cancel()
    }

    private suspend fun runAutoResume(expectedStableId: String?) {
        var retriesDone = 0
        while (true) {
            val attemptNo = retriesDone + 1
            mutex.withLock {
                guarded("RESUME_FAILED") { autoResumeLocked(expectedStableId, attemptNo) }
            }
            val config = activeConfig ?: return
            if (config.selectedStableId != expectedStableId) return
            val delayMs = RecorderRoutePolicy.autoResumeRetryDelayMs(
                retriesDone,
                state.phase,
                config.allowSameDeviceResume,
                expectedStableId,
                isDeviceAvailable(expectedStableId),
            )
            if (delayMs == null) {
                if (state.phase == RecorderStatePhase.PAUSED_ROUTE_LOST) {
                    val why = when {
                        !config.allowSameDeviceResume -> "DISABLED"
                        !isDeviceAvailable(expectedStableId) -> "DEVICE_UNAVAILABLE"
                        else -> "RETRIES_EXHAUSTED"
                    }
                    ev {
                        autoResumeGaveUp(
                            evCtx(RecorderStatePhase.PAUSED_ROUTE_LOST),
                            why,
                            attemptNo,
                        )
                    }
                }
                return
            }
            retriesDone++
            delay(delayMs)
        }
    }

    private suspend fun autoResumeLocked(expectedStableId: String?, attemptNo: Int): RecorderState {
        val config = activeConfig ?: return state
        val recordingEngine = engine ?: return state
        if (state.phase != RecorderStatePhase.PAUSED_ROUTE_LOST) return state
        if (config.selectedStableId != expectedStableId) return state
        return attemptVerifiedResume(
            recordingEngine,
            ResumeOrigin(
                RecorderEvents.ResumeKind.AUTO,
                attemptNo,
                1 + RecorderRoutePolicy.AUTO_RESUME_MAX_RETRIES,
            ),
        )
    }

    // -------------------------------------------------------------------- stop

    /**
     * Cancels any in-flight start/switch/resume (and auto-resume) first so stop
     * does not queue behind a slow route request, then finishes the cleanup under
     * the mutex. Never leaves audio mode, route, engine or file behind.
     */
    suspend fun stop(): RecorderState {
        cancelAutoResume()
        inflight.toList().forEach { it.cancel(CancellationException("Cancelled by stop()")) }
        return runOperation(cancellableByStop = false) { stopLocked() }
    }

    /** Non-blocking stop for lifecycle callbacks (service onDestroy); never touches the caller thread. */
    fun requestStop(): Job = scope.launch { stop() }

    /**
     * Abort the session from outside the coordinator (for example the foreground
     * service could not start): an active session is terminated safely, an idle one
     * just reports the error.
     */
    fun reportFailure(code: String, message: String): Job = launchLocked(cancellableByStop = false) {
        when (state.phase) {
            RecorderStatePhase.IDLE, RecorderStatePhase.ERROR -> {
                ev { error(code, message, evCtx(state.phase, RecorderStatePhase.ERROR), endsSession = true) }
                publish(RecorderStateMachine.error(state, code, message))
            }
            else -> terminateWithError(code, message)
        }
    }

    private suspend fun stopLocked(): RecorderState {
        if (state.phase == RecorderStatePhase.IDLE) return state
        val before = state.phase
        publish(RecorderStateMachine.stopping(state))
        val output = activeOutput
        val hadEngine = engine != null
        val finalized = teardownSession(finalizeEngine = true)
        activeOutput = null
        if (hadEngine && !finalized) {
            // engine.stop() failed (e.g. too short to contain a frame): the file is
            // not a valid recording. Delete it and say so.
            output?.delete()
            ev {
                error(
                    "STOP_FAILED",
                    "Recording could not be finalized and was discarded.",
                    evCtx(before, RecorderStatePhase.IDLE),
                    endsSession = true,
                )
            }
            return publishAndReturn(
                RecorderStateMachine.idle().copy(
                    errorCode = "STOP_FAILED",
                    errorMessage = "Recording could not be finalized and was discarded.",
                ),
            )
        }
        ev { stopped(evCtx(before, RecorderStatePhase.IDLE), output?.name) }
        return publishAndReturn(RecorderStateMachine.idle())
    }

    // ---------------------------------------------------------- failure handling

    /**
     * Ends the session after an unrecoverable failure: engine finalized (output kept
     * only if valid) and released, route cleared, phase ERROR with [code].
     */
    private suspend fun terminateWithError(code: String, message: String): RecorderState {
        val before = state.phase
        val output = activeOutput
        val hadEngine = engine != null
        val finalized = teardownSession(finalizeEngine = true)
        activeOutput = null
        val keepOutput = hadEngine && finalized
        if (!keepOutput) output?.delete()
        val base = state
        ev {
            error(
                code,
                message,
                evCtx(before, RecorderStatePhase.ERROR),
                endsSession = true,
            )
        }
        return publishAndReturn(
            RecorderStateMachine.error(
                base.copy(outputFilePath = if (keepOutput) base.outputFilePath else null),
                code,
                message,
            ),
        )
    }

    private fun onEngineFailure(failed: RecordingEngine, cause: Throwable) {
        Log.e(TAG, "Engine failure", cause)
        launchLocked(cancellableByStop = false) {
            if (engine !== failed) return@launchLocked
            when (state.phase) {
                RecorderStatePhase.RECORDING,
                RecorderStatePhase.PAUSED,
                RecorderStatePhase.PAUSED_ROUTE_LOST,
                -> terminateWithError(
                    "ENGINE_FAILED",
                    cause.message ?: "Recording engine failed.",
                )
                else -> Unit
            }
        }
    }

    /** Releases engine, route and partial output of a session that never reached/left RECORDING. */
    private suspend fun abortSession(finalizeEngine: Boolean) {
        teardownSession(finalizeEngine)
        activeOutput?.delete()
        activeOutput = null
    }

    /**
     * Stops (optionally) and releases the engine, clears the route. Not
     * cancellable: it must complete even when the surrounding operation was
     * cancelled. Returns true when the engine finalized its output successfully.
     */
    private suspend fun teardownSession(finalizeEngine: Boolean): Boolean =
        withContext(NonCancellable + Dispatchers.IO) {
            activeConfig = null // route signals during teardown are ignored
            cancelRouteLossJob()
            val current = engine
            current?.let {
                runCatching { it.setFailureListener(null) }
                runCatching { it.setRouteChangeListener(null) }
            }
            val finalized = finalizeEngine && current != null && runCatching { current.stop() }.isSuccess
            cleanupEngine()
            runCatching { router.clear() }
            routeLossDetector.reset()
            finalized
        }

    // ----------------------------------------------------------- route watching

    private fun onRouteSignal() {
        val config = activeConfig ?: return
        val sessionId = config.selectedStableId
        val available = isDeviceAvailable(sessionId)
        val wasAvailable = sessionDeviceAvailable
        sessionDeviceAvailable = available
        when (state.phase) {
            RecorderStatePhase.RECORDING -> {
                val routed = engine?.routedDevice
                ev { onRecorderRouted(routed?.stableId, routed?.productName) }
                evaluateLiveRoute(config)
            }
            RecorderStatePhase.PAUSED_ROUTE_LOST -> {
                if (RecorderRoutePolicy.shouldAutoResume(
                        state.phase,
                        config.allowSameDeviceResume,
                        sessionId,
                        wasAvailable,
                        available,
                    )
                ) {
                    ev { autoResumeEdge(evCtx(RecorderStatePhase.PAUSED_ROUTE_LOST)) }
                    scheduleAutoResume(sessionId)
                } else if (sessionId != null && !wasAvailable && available &&
                    !config.allowSameDeviceResume
                ) {
                    ev { autoResumeDisabled(evCtx(RecorderStatePhase.PAUSED_ROUTE_LOST)) }
                }
            }
            else -> Unit
        }
    }

    private fun evaluateLiveRoute(config: RecorderConfig) {
        // Built-in-mic sessions are watched too: a Bluetooth device connecting
        // mid-recording can move the input away from the phone mic.
        val evaluation = evaluateRoute(config)
        when (val decision = evaluation.decision) {
            RouteLossDecision.KeepRecording -> {
                cancelRouteLossJob()
                ev { routeLossCleared(evaluation.context(state.phase)) }
                engine?.confirmRoute()
            }
            RouteLossDecision.PauseNow -> {
                // Wrong-device audio may already be written: no debounce.
                val job = scope.launch(start = CoroutineStart.LAZY) { pauseIfRouteStillLost() }
                routeLossJob.getAndSet(job)?.cancel()
                job.start()
            }
            is RouteLossDecision.Pending -> {
                if (routeLossJob.get()?.isActive != true) {
                    ev {
                        routeLossPending(
                            evaluation.context(state.phase),
                            decision.untilMs - SystemClock.elapsedRealtime(),
                        )
                    }
                    scheduleRouteRecheck(decision.untilMs, cancelPrevious = true)
                }
            }
        }
    }

    private fun cancelRouteLossJob() {
        routeLossJob.getAndSet(null)?.cancel()
    }

    /** What the detector saw, so the event log can say which input triggered a pause. */
    private class RouteEvaluation(
        val decision: RouteLossDecision,
        val requested: String?,
        val communicationConfirmed: Boolean,
        val communicationStableId: String?,
        val recorderRouted: String?,
    ) {
        fun context(phase: RecorderStatePhase, after: RecorderStatePhase = phase) =
            RecorderEvents.EventContext(phase.name, after.name, requested, communicationStableId, recorderRouted)
    }

    private fun evaluateRoute(config: RecorderConfig): RouteEvaluation {
        val requested = config.selectedStableId
        val communicationConfirmed = requested == null || router.isCommunicationConfirmedOn(requested)
        val recorderRouted = engine?.routedDevice?.stableId
        val decision = routeLossDetector.evaluate(
            SystemClock.elapsedRealtime(),
            requested,
            communicationConfirmed,
            recorderRouted,
        )
        return RouteEvaluation(
            decision,
            requested,
            communicationConfirmed,
            router.routeStatus(requested, recorderRouted).communicationStableId,
            recorderRouted,
        )
    }

    /**
     * [cancelPrevious] is false when called from inside the running recheck job
     * itself (it must not cancel itself).
     */
    private fun scheduleRouteRecheck(untilMs: Long, cancelPrevious: Boolean) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay((untilMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            pauseIfRouteStillLost()
        }
        val previous = routeLossJob.getAndSet(job)
        if (cancelPrevious) previous?.cancel()
        job.start()
    }

    /** Re-evaluates under the mutex; pauses only if the loss is still current. */
    private suspend fun pauseIfRouteStillLost() {
        mutex.withLock {
            val config = activeConfig ?: return@withLock
            if (state.phase != RecorderStatePhase.RECORDING) return@withLock
            val evaluation = evaluateRoute(config)
            when (val decision = evaluation.decision) {
                RouteLossDecision.KeepRecording -> {
                    ev { routeLossCleared(evaluation.context(state.phase)) }
                    engine?.confirmRoute()
                }
                RouteLossDecision.PauseNow -> {
                    val before = state.phase
                    runCatching { engine?.pause() }
                    ev {
                        routePaused(
                            RouteLossReason.classify(
                                evaluation.requested,
                                evaluation.communicationConfirmed,
                                evaluation.recorderRouted,
                            ),
                            evaluation.context(before, RecorderStatePhase.PAUSED_ROUTE_LOST),
                            RouteLossReason.trigger(
                                evaluation.requested,
                                evaluation.communicationConfirmed,
                                evaluation.recorderRouted,
                            ),
                        )
                    }
                    publish(RecorderStateMachine.pausedByRouteLoss(state))
                }
                is RouteLossDecision.Pending ->
                    scheduleRouteRecheck(decision.untilMs, cancelPrevious = false)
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
            runCatching { it.setFailureListener(null) }
            runCatching { it.setRouteChangeListener(null) }
            runCatching { it.release() }
        }
        engine = null
    }

    /** Failure that happens after the session config was installed: also drops the config. */
    private fun failStart(code: String, message: String): RecorderState {
        activeConfig = null
        return fail(code, message)
    }

    private fun fail(code: String, message: String): RecorderState {
        ev { error(code, message, evCtx(state.phase, RecorderStatePhase.ERROR), endsSession = true) }
        return publishAndReturn(RecorderStateMachine.error(state, code, message))
    }

    private fun publishAndReturn(next: RecorderState): RecorderState {
        publish(next)
        return next
    }

    companion object {
        private const val TAG = "RecorderCoordinator"
        const val ORIGIN_UNKNOWN = "unknown"
        private const val RECORDER_ROUTE_TIMEOUT_MS = 3_000L

        fun create(context: Context): RecorderCoordinator {
            val app = context.applicationContext
            return RecorderCoordinator(
                app,
                BluetoothAudioRouter(app),
                events = RecorderEventHub.get(app).events,
            )
        }
    }
}
