package com.robustbluetoothheadsetvoicenotes.recorder.state

import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.model.RouteStatus

/**
 * Pure, side-effect-free state transitions (decision 2 & testability).
 *
 * The coordinator performs IO (route requests, recorder calls) and then folds
 * the outcome through these functions. Keeping transitions pure lets the unit
 * tests assert the Samsung-style state machine without an Android device.
 */
object RecorderStateMachine {

    fun idle(): RecorderState = RecorderState(phase = RecorderStatePhase.IDLE)

    fun preparing(engine: RecorderEngine, requestedStableId: String?): RecorderState =
        RecorderState(
            phase = RecorderStatePhase.PREPARING,
            engine = engine,
            route = RouteStatus(requestedStableId = requestedStableId),
        )

    fun awaitingRoute(prev: RecorderState): RecorderState =
        prev.copy(
            phase = RecorderStatePhase.AWAITING_ROUTE,
            route = prev.route.copy(awaitingCommunicationConfirmation = true),
        )

    /**
     * Fold a route-confirmation result. Recording is only entered when BOTH
     * the communication and recorder routes match the requested device
     * (decisions 5, 8). Otherwise an ERROR is produced (no silent fallback,
     * decision 9) unless it is the built-in mic path.
     */
    fun afterRouteVerification(
        prev: RecorderState,
        communicationStableId: String?,
        recorderRoutedStableId: String?,
        outputFilePath: String?,
    ): RecorderState {
        val route = prev.route.copy(
            communicationStableId = communicationStableId,
            recorderRoutedStableId = recorderRoutedStableId,
            awaitingCommunicationConfirmation = false,
        )
        return if (route.verifiedOnRequestedDevice) {
            prev.copy(
                phase = RecorderStatePhase.RECORDING,
                route = route,
                outputFilePath = outputFilePath,
                errorCode = null,
                errorMessage = null,
            )
        } else {
            prev.copy(
                phase = RecorderStatePhase.ERROR,
                route = route,
                errorCode = "ROUTE_VERIFICATION_FAILED",
                errorMessage = "Communication/recorder route did not match the " +
                    "requested device (requested=${route.requestedStableId}, " +
                    "communication=${route.communicationStableId}, " +
                    "recorder=${route.recorderRoutedStableId}).",
            )
        }
    }

    fun pausedByUser(prev: RecorderState): RecorderState =
        prev.copy(phase = RecorderStatePhase.PAUSED)

    fun pausedByRouteLoss(prev: RecorderState): RecorderState =
        prev.copy(
            phase = RecorderStatePhase.PAUSED_ROUTE_LOST,
            route = prev.route.copy(
                communicationStableId = null,
                recorderRoutedStableId = null,
            ),
        )

    fun resumed(
        prev: RecorderState,
        communicationStableId: String?,
        recorderRoutedStableId: String?,
    ): RecorderState =
        prev.copy(
            phase = RecorderStatePhase.RECORDING,
            route = prev.route.copy(
                communicationStableId = communicationStableId,
                recorderRoutedStableId = recorderRoutedStableId,
                awaitingCommunicationConfirmation = false,
            ),
        )

    fun stopping(prev: RecorderState): RecorderState =
        prev.copy(phase = RecorderStatePhase.STOPPING)

    fun error(prev: RecorderState, code: String, message: String): RecorderState =
        prev.copy(
            phase = RecorderStatePhase.ERROR,
            errorCode = code,
            errorMessage = message,
        )
}
