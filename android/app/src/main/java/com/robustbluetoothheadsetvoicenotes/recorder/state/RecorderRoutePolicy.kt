package com.robustbluetoothheadsetvoicenotes.recorder.state

import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase

/**
 * Pure (no android.* types) policy for mid-session device changes and for
 * automatic resume after route loss (decision 27: D1, D1b). The coordinator
 * gathers the facts, asks this object what to do, and performs the effects.
 *
 * Every rule lives here so it is easy to find and change:
 *
 * D1 switch ([planSwitch]):
 *  - RECORDING: pause first, re-route, verify both layers, then resume into the
 *    same file ([SwitchPlan.Proceed] pauseFirst + resumeAfter);
 *  - PAUSED (user pause): re-route and verify only; stay paused;
 *  - PAUSED_ROUTE_LOST: an explicit switch is allowed; re-route, verify, then
 *    resume on the new device;
 *  - any other phase: rejected;
 *  - the target equal to the session's current device is a no-op.
 *
 * D1b auto-resume ([shouldAutoResume]): only from PAUSED_ROUTE_LOST, only when
 * `allowSameDeviceResume` is on, only for a selected (non-null) device that
 * just became available again (unavailable -> available edge). It never
 * resumes onto another device, never after a user pause, and never for the
 * phone-mic session.
 *
 * G4 auto-resume retry ([autoResumeRetryDelayMs]): the D1b edge fires once. If the
 * route cannot be confirmed when the device comes back, the coordinator retries
 * up to [AUTO_RESUME_MAX_RETRIES] more times with exponential backoff
 * (1 s, 2 s, 4 s) while the session is still PAUSED_ROUTE_LOST and its device is
 * still available. A user action (pause/resume/switch), stop, device removal or a
 * different phase ends the retries.
 */
object RecorderRoutePolicy {
    const val CODE_SWITCH_NOT_ALLOWED: String = "SWITCH_NOT_ALLOWED"
    const val CODE_DEVICE_UNAVAILABLE: String = "DEVICE_UNAVAILABLE"
    const val CODE_BLUETOOTH_PERMISSION_DENIED: String = "BLUETOOTH_PERMISSION_DENIED"
    const val CODE_INVALID_CONFIG: String = "INVALID_CONFIG"
    const val CODE_SWITCH_ROUTE_FAILED: String = "SWITCH_ROUTE_FAILED"

    /** Retries after the initial edge-triggered auto-resume attempt (G4). */
    const val AUTO_RESUME_MAX_RETRIES: Int = 3
    const val AUTO_RESUME_BASE_DELAY_MS: Long = 1_000L

    sealed interface SwitchPlan {
        /** Target is already the session's device; nothing to do. */
        data object Noop : SwitchPlan

        /** Refused before touching the recorder; the session is unchanged. */
        data class Reject(val code: String, val message: String) : SwitchPlan

        /**
         * @property pauseFirst pause the engine before re-routing (was RECORDING).
         * @property resumeAfter resume into the same file once both layers are verified.
         */
        data class Proceed(val pauseFirst: Boolean, val resumeAfter: Boolean) : SwitchPlan
    }

    /**
     * @param sessionStableId device the session currently requests (null = phone mic).
     * @param targetStableId requested new device (null = phone mic).
     * @param targetAvailable target is currently listed (always true for the phone mic).
     * @param bluetoothPermissionMissing target needs BLUETOOTH_CONNECT and it is not granted.
     * @param monoRequiredButConfiguredStereo target is classic SCO and the session is not mono.
     */
    fun planSwitch(
        phase: RecorderStatePhase,
        sessionStableId: String?,
        targetStableId: String?,
        targetAvailable: Boolean,
        bluetoothPermissionMissing: Boolean,
        monoRequiredButConfiguredStereo: Boolean,
    ): SwitchPlan {
        val proceed = when (phase) {
            RecorderStatePhase.RECORDING -> SwitchPlan.Proceed(pauseFirst = true, resumeAfter = true)
            RecorderStatePhase.PAUSED -> SwitchPlan.Proceed(pauseFirst = false, resumeAfter = false)
            RecorderStatePhase.PAUSED_ROUTE_LOST ->
                SwitchPlan.Proceed(pauseFirst = false, resumeAfter = true)
            RecorderStatePhase.IDLE,
            RecorderStatePhase.PREPARING,
            RecorderStatePhase.AWAITING_ROUTE,
            RecorderStatePhase.STOPPING,
            RecorderStatePhase.ERROR,
            -> return SwitchPlan.Reject(
                CODE_SWITCH_NOT_ALLOWED,
                "Input can only be switched while recording or paused (phase=$phase).",
            )
        }
        return when {
            targetStableId == sessionStableId -> SwitchPlan.Noop
            !targetAvailable -> SwitchPlan.Reject(
                CODE_DEVICE_UNAVAILABLE,
                "Requested input is unavailable.",
            )
            bluetoothPermissionMissing -> SwitchPlan.Reject(
                CODE_BLUETOOTH_PERMISSION_DENIED,
                "BLUETOOTH_CONNECT is required to route to a Bluetooth input.",
            )
            monoRequiredButConfiguredStereo -> SwitchPlan.Reject(
                CODE_INVALID_CONFIG,
                "Classic Bluetooth SCO capture is mono; this session is not mono.",
            )
            else -> proceed
        }
    }

    /** Phase to publish when a switch fails verification: stay paused, never resume elsewhere. */
    fun phaseAfterFailedSwitch(startPhase: RecorderStatePhase): RecorderStatePhase =
        if (startPhase == RecorderStatePhase.PAUSED_ROUTE_LOST) {
            RecorderStatePhase.PAUSED_ROUTE_LOST
        } else {
            RecorderStatePhase.PAUSED
        }

    /**
     * D1b: should the coordinator itself try to resume now?
     *
     * @param sessionStableId device the session requested (null = phone mic: never auto-resumed).
     * @param wasAvailable that device was listed at the previous route signal.
     * @param isAvailable that device is listed now.
     */
    fun shouldAutoResume(
        phase: RecorderStatePhase,
        allowSameDeviceResume: Boolean,
        sessionStableId: String?,
        wasAvailable: Boolean,
        isAvailable: Boolean,
    ): Boolean = phase == RecorderStatePhase.PAUSED_ROUTE_LOST &&
        allowSameDeviceResume &&
        sessionStableId != null &&
        !wasAvailable &&
        isAvailable

    /**
     * G4: delay before the next auto-resume retry, or null to stop retrying.
     *
     * @param retriesDone retries already scheduled after the initial attempt (0 = none yet).
     * @param deviceStillAvailable the session's device is still listed now.
     * @return 1 s, 2 s, 4 s for retriesDone = 0, 1, 2; null afterwards or when the
     *   session is no longer an auto-resumable PAUSED_ROUTE_LOST session.
     */
    fun autoResumeRetryDelayMs(
        retriesDone: Int,
        phase: RecorderStatePhase,
        allowSameDeviceResume: Boolean,
        sessionStableId: String?,
        deviceStillAvailable: Boolean,
    ): Long? = if (
        retriesDone in 0 until AUTO_RESUME_MAX_RETRIES &&
        phase == RecorderStatePhase.PAUSED_ROUTE_LOST &&
        allowSameDeviceResume &&
        sessionStableId != null &&
        deviceStillAvailable
    ) {
        AUTO_RESUME_BASE_DELAY_MS shl retriesDone
    } else {
        null
    }

    /**
     * May a PAUSED engine be resumed after re-routing to [requestedStableId]?
     *
     * The recorder-routed device is deliberately NOT required here: a paused
     * AudioRecord has been stopped, so its routed device is typically null.
     * Recorder-level proof is taken after resume (see the coordinator), which
     * pauses again if it fails.
     */
    fun canResumePausedEngine(
        requestedStableId: String?,
        deviceAvailable: Boolean,
        communicationConfirmedOnRequested: Boolean,
    ): Boolean = requestedStableId == null ||
        (deviceAvailable && communicationConfirmedOnRequested)

    /** Human-readable failure text for a switch that could not be verified. */
    fun switchFailureMessage(
        target: String?,
        communicationStableId: String?,
        recorderRoutedStableId: String?,
    ): String = "Switch to ${target ?: "phone microphone"} not verified " +
        "(communication=$communicationStableId, recorder=$recorderRoutedStableId); " +
        "staying paused."
}
