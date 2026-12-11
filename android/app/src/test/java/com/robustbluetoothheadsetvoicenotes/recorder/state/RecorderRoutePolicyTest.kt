package com.robustbluetoothheadsetvoicenotes.recorder.state

import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderRoutePolicy.SwitchPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure D1 / D1b policy and the switch transitions of the state machine. */
class RecorderRoutePolicyTest {
    private val a = "BLUETOOTH_SCO:AA"
    private val b = "BLUETOOTH_SCO:BB"

    private fun plan(
        phase: RecorderStatePhase,
        session: String? = a,
        target: String? = b,
        available: Boolean = true,
        permissionMissing: Boolean = false,
        stereo: Boolean = false,
    ): SwitchPlan = RecorderRoutePolicy.planSwitch(phase, session, target, available, permissionMissing, stereo)

    // --- D1 switch outcomes ---

    @Test
    fun recordingSwitchPausesReroutesThenResumes() {
        assertEquals(SwitchPlan.Proceed(pauseFirst = true, resumeAfter = true), plan(RecorderStatePhase.RECORDING))
    }

    @Test
    fun userPausedSwitchOnlyReroutesAndStaysPaused() {
        assertEquals(SwitchPlan.Proceed(pauseFirst = false, resumeAfter = false), plan(RecorderStatePhase.PAUSED))
    }

    @Test
    fun routeLostExplicitSwitchReroutesAndResumes() {
        assertEquals(
            SwitchPlan.Proceed(pauseFirst = false, resumeAfter = true),
            plan(RecorderStatePhase.PAUSED_ROUTE_LOST),
        )
    }

    @Test
    fun switchToPhoneMicIsAllowed() {
        assertEquals(
            SwitchPlan.Proceed(pauseFirst = true, resumeAfter = true),
            plan(RecorderStatePhase.RECORDING, target = null),
        )
    }

    @Test
    fun sameDeviceIsNoop() {
        for (phase in listOf(RecorderStatePhase.RECORDING, RecorderStatePhase.PAUSED, RecorderStatePhase.PAUSED_ROUTE_LOST)) {
            assertEquals(SwitchPlan.Noop, plan(phase, session = a, target = a))
            assertEquals(SwitchPlan.Noop, plan(phase, session = null, target = null))
        }
    }

    @Test
    fun nonSessionPhasesAreRejected() {
        for (phase in listOf(
            RecorderStatePhase.IDLE,
            RecorderStatePhase.PREPARING,
            RecorderStatePhase.AWAITING_ROUTE,
            RecorderStatePhase.STOPPING,
            RecorderStatePhase.ERROR,
        )) {
            val result = plan(phase)
            assertTrue("$phase", result is SwitchPlan.Reject)
            assertEquals(RecorderRoutePolicy.CODE_SWITCH_NOT_ALLOWED, (result as SwitchPlan.Reject).code)
        }
    }

    @Test
    fun unavailableTargetIsRejectedBeforePausing() {
        val result = plan(RecorderStatePhase.RECORDING, available = false)
        assertEquals(RecorderRoutePolicy.CODE_DEVICE_UNAVAILABLE, (result as SwitchPlan.Reject).code)
    }

    @Test
    fun missingBluetoothPermissionIsRejectedBeforePausing() {
        val result = plan(RecorderStatePhase.RECORDING, permissionMissing = true)
        assertEquals(RecorderRoutePolicy.CODE_BLUETOOTH_PERMISSION_DENIED, (result as SwitchPlan.Reject).code)
    }

    @Test
    fun stereoSessionCannotSwitchToMonoOnlySco() {
        val result = plan(RecorderStatePhase.PAUSED, stereo = true)
        assertEquals(RecorderRoutePolicy.CODE_INVALID_CONFIG, (result as SwitchPlan.Reject).code)
    }

    @Test
    fun failedSwitchStaysPausedAndNeverResumes() {
        assertEquals(
            RecorderStatePhase.PAUSED,
            RecorderRoutePolicy.phaseAfterFailedSwitch(RecorderStatePhase.RECORDING),
        )
        assertEquals(
            RecorderStatePhase.PAUSED,
            RecorderRoutePolicy.phaseAfterFailedSwitch(RecorderStatePhase.PAUSED),
        )
        assertEquals(
            RecorderStatePhase.PAUSED_ROUTE_LOST,
            RecorderRoutePolicy.phaseAfterFailedSwitch(RecorderStatePhase.PAUSED_ROUTE_LOST),
        )
    }

    // --- resuming a paused engine (finding 14) ---

    @Test
    fun pausedEngineResumeDoesNotRequireRecorderRoute() {
        // There is no recorder-routed parameter at all: a stopped AudioRecord reports null.
        assertTrue(RecorderRoutePolicy.canResumePausedEngine(a, true, true))
    }

    @Test
    fun pausedEngineResumeRequiresAvailabilityAndCommunicationForSelectedDevice() {
        assertFalse(RecorderRoutePolicy.canResumePausedEngine(a, false, true))
        assertFalse(RecorderRoutePolicy.canResumePausedEngine(a, true, false))
        assertTrue(RecorderRoutePolicy.canResumePausedEngine(null, true, false))
    }

    // --- D1b auto-resume ---

    private fun auto(
        phase: RecorderStatePhase = RecorderStatePhase.PAUSED_ROUTE_LOST,
        allow: Boolean = true,
        session: String? = a,
        was: Boolean = false,
        now: Boolean = true,
    ): Boolean = RecorderRoutePolicy.shouldAutoResume(phase, allow, session, was, now)

    @Test
    fun autoResumesWhenSameDeviceReturnsAfterRouteLoss() {
        assertTrue(auto())
    }

    @Test
    fun noAutoResumeAfterUserPauseOrWhileRecording() {
        assertFalse(auto(phase = RecorderStatePhase.PAUSED))
        assertFalse(auto(phase = RecorderStatePhase.RECORDING))
        assertFalse(auto(phase = RecorderStatePhase.ERROR))
    }

    @Test
    fun noAutoResumeWhenSameDeviceResumeDisabled() {
        assertFalse(auto(allow = false))
    }

    @Test
    fun noAutoResumeWithoutAnUnavailableToAvailableEdge() {
        assertFalse(auto(was = true, now = true))
        assertFalse(auto(was = false, now = false))
        assertFalse(auto(was = true, now = false))
    }

    @Test
    fun noAutoResumeForPhoneMicOrOntoAFallbackDevice() {
        // The policy only ever evaluates the SESSION's requested id: a different
        // device appearing/disappearing cannot produce an edge for it.
        assertFalse(auto(session = null))
    }

    // --- state transitions used by the coordinator ---

    private val recording = RecorderStateMachine.afterRouteVerification(
        RecorderStateMachine.preparing(RecorderEngine.AUDIO_RECORD, a),
        a,
        a,
        "/f.m4a",
    )

    @Test
    fun failedSwitchKeepsOldRequestedDeviceAndReportsTruthfulRoute() {
        val failed = RecorderStateMachine.switchFailed(
            RecorderStateMachine.pausedForSwitch(recording),
            RecorderStatePhase.PAUSED,
            null,
            null,
            RecorderRoutePolicy.CODE_SWITCH_ROUTE_FAILED,
            "x",
        )
        assertEquals(RecorderStatePhase.PAUSED, failed.phase)
        assertEquals(a, failed.route.requestedStableId)
        assertFalse(failed.route.verifiedOnRequestedDevice)
        assertEquals(RecorderRoutePolicy.CODE_SWITCH_ROUTE_FAILED, failed.errorCode)
        assertEquals("/f.m4a", failed.outputFilePath)
    }

    @Test
    fun committedSwitchAdoptsNewRequestedDeviceAndClearsError() {
        val failed = RecorderStateMachine.rejected(recording, "X", "y")
        val committed = RecorderStateMachine.switchCommitted(failed, RecorderStatePhase.RECORDING, b, b, b)
        assertEquals(RecorderStatePhase.RECORDING, committed.phase)
        assertEquals(b, committed.route.requestedStableId)
        assertTrue(committed.route.verifiedOnRequestedDevice)
        assertNull(committed.errorCode)
        assertEquals("/f.m4a", committed.outputFilePath)
    }

    @Test
    fun rejectedRequestLeavesPhaseAndRouteUntouched() {
        val rejected = RecorderStateMachine.rejected(recording, "X", "y")
        assertEquals(recording.phase, rejected.phase)
        assertEquals(recording.route, rejected.route)
        assertEquals("X", rejected.errorCode)
    }

    @Test
    fun resumedClearsStaleErrors() {
        val paused = RecorderStateMachine.rejected(RecorderStateMachine.pausedByUser(recording), "X", "y")
        assertNull(RecorderStateMachine.resumed(paused, a, a).errorCode)
    }

    // --- G6: stale errors cleared by successful user actions ---

    @Test
    fun userPauseClearsStaleRejectedSwitchError() {
        val rejected = RecorderStateMachine.rejected(recording, "SWITCH_ROUTE_FAILED", "old")
        val paused = RecorderStateMachine.pausedByUser(rejected)
        assertEquals(RecorderStatePhase.PAUSED, paused.phase)
        assertNull(paused.errorCode)
        assertNull(paused.errorMessage)
    }

    @Test
    fun errorClearedDropsErrorButKeepsPhaseAndRoute() {
        val rejected = RecorderStateMachine.rejected(recording, "X", "y")
        val cleared = RecorderStateMachine.errorCleared(rejected)
        assertNull(cleared.errorCode)
        assertNull(cleared.errorMessage)
        assertEquals(recording.phase, cleared.phase)
        assertEquals(recording.route, cleared.route)
        // No error present: identical instance (nothing to publish).
        assertTrue(RecorderStateMachine.errorCleared(recording) === recording)
    }

    // --- G4: bounded auto-resume retries ---

    private fun retry(
        retriesDone: Int,
        phase: RecorderStatePhase = RecorderStatePhase.PAUSED_ROUTE_LOST,
        allow: Boolean = true,
        session: String? = a,
        available: Boolean = true,
    ): Long? = RecorderRoutePolicy.autoResumeRetryDelayMs(retriesDone, phase, allow, session, available)

    @Test
    fun autoResumeRetriesBackOffOneTwoFourSecondsThenStop() {
        assertEquals(1_000L, retry(0))
        assertEquals(2_000L, retry(1))
        assertEquals(4_000L, retry(2))
        assertNull(retry(3))
        assertNull(retry(10))
        assertEquals(3, RecorderRoutePolicy.AUTO_RESUME_MAX_RETRIES)
    }

    @Test
    fun autoResumeRetryStopsOnUserActionStopOrOtherPhases() {
        // user pause / resume / switch outcomes and stop leave PAUSED_ROUTE_LOST
        assertNull(retry(0, phase = RecorderStatePhase.PAUSED))
        assertNull(retry(0, phase = RecorderStatePhase.RECORDING))
        assertNull(retry(0, phase = RecorderStatePhase.STOPPING))
        assertNull(retry(0, phase = RecorderStatePhase.IDLE))
        assertNull(retry(0, phase = RecorderStatePhase.ERROR))
    }

    @Test
    fun autoResumeRetryStopsWhenDeviceRemovedOrNotAllowedOrPhoneMic() {
        assertNull(retry(0, available = false))
        assertNull(retry(1, available = false))
        assertNull(retry(0, allow = false))
        assertNull(retry(0, session = null))
    }

    @Test
    fun autoResumeRetryRejectsNegativeCounter() {
        assertNull(retry(-1))
    }
}
