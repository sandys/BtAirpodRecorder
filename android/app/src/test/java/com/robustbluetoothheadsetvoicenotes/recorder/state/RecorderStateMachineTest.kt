package com.robustbluetoothheadsetvoicenotes.recorder.state

import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tests the pure state machine, especially the no-silent-fallback rule (#9). */
class RecorderStateMachineTest {

    private val device = "BLUETOOTH_SCO:AA:BB:CC:DD:EE:FF"

    @Test
    fun preparing_carriesRequestedIdentity() {
        val s = RecorderStateMachine.preparing(RecorderEngine.MEDIA_RECORDER, device)
        assertEquals(RecorderStatePhase.PREPARING, s.phase)
        assertEquals(device, s.route.requestedStableId)
    }

    @Test
    fun verification_entersRecordingWhenBothLayersMatch() {
        val prep = RecorderStateMachine.preparing(RecorderEngine.AUDIO_RECORD, device)
        val s = RecorderStateMachine.afterRouteVerification(
            prev = prep,
            communicationStableId = device,
            recorderRoutedStableId = device,
            outputFilePath = "/data/rec.m4a",
        )
        assertEquals(RecorderStatePhase.RECORDING, s.phase)
        assertEquals("/data/rec.m4a", s.outputFilePath)
    }

    @Test
    fun verification_errorsWhenRecorderRoutedToPhoneMic_noSilentFallback() {
        val prep = RecorderStateMachine.preparing(RecorderEngine.MEDIA_RECORDER, device)
        val s = RecorderStateMachine.afterRouteVerification(
            prev = prep,
            communicationStableId = device,
            recorderRoutedStableId = "BUILTIN_MIC:mic#15",
            outputFilePath = "/data/rec.m4a",
        )
        assertEquals(RecorderStatePhase.ERROR, s.phase)
        assertEquals("ROUTE_VERIFICATION_FAILED", s.errorCode)
    }

    @Test
    fun builtInMic_verifiesWithoutCommunicationDevice() {
        val prep = RecorderStateMachine.preparing(RecorderEngine.MEDIA_RECORDER, null)
        val s = RecorderStateMachine.afterRouteVerification(
            prev = prep,
            communicationStableId = null,
            recorderRoutedStableId = "BUILTIN_MIC:mic#15",
            outputFilePath = "/data/rec.m4a",
        )
        assertEquals(RecorderStatePhase.RECORDING, s.phase)
    }

    @Test
    fun routeLossPause_clearsLiveRouteIds() {
        val prep = RecorderStateMachine.preparing(RecorderEngine.MEDIA_RECORDER, device)
        val recording = RecorderStateMachine.afterRouteVerification(prep, device, device, "/x.m4a")
        val paused = RecorderStateMachine.pausedByRouteLoss(recording)
        assertEquals(RecorderStatePhase.PAUSED_ROUTE_LOST, paused.phase)
        assertNull(paused.route.communicationStableId)
        assertNull(paused.route.recorderRoutedStableId)
        // Requested identity must be preserved for same-device resume (#15).
        assertEquals(device, paused.route.requestedStableId)
    }
}
