package com.robustbluetoothheadsetvoicenotes.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

public class RouteLossDetectorTest {
    private val device: String = "BLUETOOTH_SCO:AA:BB"
    private val phoneMic: String = "BUILTIN_MIC:phone#15"

    // --- legacy Boolean wrapper ---

    @Test
    public fun unknownRecorderRouteMustRemainPastDebounce() {
        val detector = RouteLossDetector(1_000)
        assertFalse(detector.shouldPauseOnLoss(100, device, true, null))
        assertFalse(detector.shouldPauseOnLoss(900, device, true, null))
        assertTrue(detector.shouldPauseOnLoss(1_200, device, true, null))
    }

    @Test
    public fun recoveryCancelsPendingUnknownRoute() {
        val detector = RouteLossDetector(1_000)
        detector.shouldPauseOnLoss(100, device, true, null)
        assertFalse(detector.shouldPauseOnLoss(500, device, true, device))
        assertFalse(detector.shouldPauseOnLoss(2_000, device, true, device))
    }

    // --- D5: early pause when communication leaves the requested device ---

    @Test
    public fun communicationUnconfirmedPausesImmediatelyWhenRecorderRouteStillMatches() {
        val detector = RouteLossDetector(1_000)
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(100, device, false, device))
    }

    @Test
    public fun communicationUnconfirmedPausesImmediatelyWhenRecorderRouteUnknown() {
        val detector = RouteLossDetector(1_000)
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(100, device, false, null))
        assertTrue(detector.shouldPauseOnLoss(100, device, false, null))
    }

    @Test
    public fun communicationUnconfirmedPausesImmediatelyWhenRecorderAlreadyOnPhoneMic() {
        val detector = RouteLossDetector(1_000)
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(100, device, false, phoneMic))
    }

    @Test
    public fun communicationPauseNowClearsPendingState() {
        val detector = RouteLossDetector(1_000)
        assertTrue(detector.evaluate(100, device, true, null) is RouteLossDecision.Pending)
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(150, device, false, null))
        // A later unknown-route window starts fresh rather than inheriting t=100.
        assertEquals(RouteLossDecision.Pending(2_150), detector.evaluate(1_150, device, true, null))
    }

    // --- immediate pause on wrong recorder route ---

    @Test
    public fun selectedSessionRecorderMismatchPausesImmediately() {
        val detector = RouteLossDetector(1_000)
        // SCO dropped; AudioFlinger re-patched the live input to the phone mic.
        assertEquals(
            RouteLossDecision.PauseNow,
            detector.evaluate(100, device, false, phoneMic),
        )
    }

    @Test
    public fun selectedSessionRecorderMismatchPausesImmediatelyEvenIfCommunicationStillConfirmed() {
        val detector = RouteLossDetector(1_000)
        assertEquals(
            RouteLossDecision.PauseNow,
            detector.evaluate(100, device, true, "BLUETOOTH_SCO:other"),
        )
    }

    @Test
    public fun builtInSessionReroutedToBluetoothPausesImmediately() {
        val detector = RouteLossDetector(1_000)
        assertEquals(
            RouteLossDecision.PauseNow,
            detector.evaluate(100, null, false, "BLUETOOTH_SCO:AA:BB"),
        )
    }

    @Test
    public fun mismatchPauseNowIgnoresPendingState() {
        val detector = RouteLossDetector(1_000)
        assertTrue(detector.evaluate(100, device, true, null) is RouteLossDecision.Pending)
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(150, device, false, phoneMic))
    }

    // --- debounce only when no wrong-device audio is proven ---

    @Test
    public fun unknownRecorderRouteIsDebouncedNotImmediate() {
        val detector = RouteLossDetector(1_000)
        assertEquals(
            RouteLossDecision.Pending(1_200),
            detector.evaluate(200, device, true, null),
        )
        assertEquals(
            RouteLossDecision.Pending(1_200),
            detector.evaluate(300, null, true, null),
        )
        assertEquals(RouteLossDecision.PauseNow, detector.evaluate(1_200, null, true, null))
    }

    @Test
    public fun defaultDebounceIsFifteenHundredMs() {
        val detector = RouteLossDetector()
        assertEquals(
            RouteLossDecision.Pending(10 + RouteLossDetector.DEFAULT_DEBOUNCE_MS),
            detector.evaluate(10, device, true, null),
        )
        assertEquals(1_500L, RouteLossDetector.DEFAULT_DEBOUNCE_MS)
    }

    @Test
    public fun builtInSessionIgnoresCommunicationFlag() {
        val detector = RouteLossDetector(1_000)
        assertEquals(RouteLossDecision.KeepRecording, detector.evaluate(100, null, false, phoneMic))
    }

    // --- recovery and steady state ---

    @Test
    public fun recoveryResetsPendingWindow() {
        val detector = RouteLossDetector(1_000)
        assertTrue(detector.evaluate(100, device, true, null) is RouteLossDecision.Pending)
        assertEquals(RouteLossDecision.KeepRecording, detector.evaluate(500, device, true, device))
        // A new loss starts a fresh window instead of inheriting the old start time.
        assertEquals(
            RouteLossDecision.Pending(3_000),
            detector.evaluate(2_000, device, true, null),
        )
    }

    @Test
    public fun explicitResetClearsPending() {
        val detector = RouteLossDetector(1_000)
        detector.evaluate(100, device, true, null)
        detector.reset()
        assertEquals(
            RouteLossDecision.Pending(2_500),
            detector.evaluate(1_500, device, true, null),
        )
    }

    @Test
    public fun bothGoodKeepsRecordingForSelectedAndBuiltIn() {
        val detector = RouteLossDetector(1_000)
        assertEquals(RouteLossDecision.KeepRecording, detector.evaluate(100, device, true, device))
        assertEquals(RouteLossDecision.KeepRecording, detector.evaluate(100, null, true, phoneMic))
    }

    // --- resume rules (unchanged) ---

    @Test
    public fun externalResumeRequiresSameDeviceAndBothLayers() {
        val detector = RouteLossDetector()
        assertTrue(detector.canResumeSameDevice(device, true, true, device))
        assertFalse(detector.canResumeSameDevice(device, true, true, "BLUETOOTH_SCO:other"))
        assertFalse(detector.canResumeSameDevice(device, true, false, device))
        assertFalse(detector.canResumeSameDevice(device, false, true, device))
    }

    @Test
    public fun builtInResumeRequiresActualBuiltInMic() {
        val detector = RouteLossDetector()
        assertTrue(detector.canResumeSameDevice(null, true, true, "BUILTIN_MIC:phone#15"))
        assertFalse(detector.canResumeSameDevice(null, true, true, null))
        assertFalse(detector.canResumeSameDevice(null, true, true, device))
    }
}
