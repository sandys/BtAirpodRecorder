package com.robustbluetoothheadsetvoicenotes.recorder.events

import com.robustbluetoothheadsetvoicenotes.router.RouteLossDetector

/**
 * Pure explanation of a [com.robustbluetoothheadsetvoicenotes.router.RouteLossDecision.PauseNow].
 *
 * Mirrors the rule order in `RouteLossDetector.evaluate` (decision 26/27) without
 * changing it: the detector only says "pause"; this says which input triggered it.
 * It is only meaningful for inputs that made the detector return PauseNow.
 */
object RouteLossReason {

    /** [EventReason] code for the detector inputs that produced a PauseNow. */
    fun classify(
        requestedStableId: String?,
        communicationConfirmedOnRequested: Boolean,
        recorderRoutedStableId: String?,
    ): String = when {
        recorderRoutedStableId != null &&
            !isExpectedRecorderRoute(requestedStableId, recorderRoutedStableId) ->
            EventReason.RECORDER_ON_WRONG_DEVICE
        requestedStableId != null && !communicationConfirmedOnRequested ->
            EventReason.COMMUNICATION_ROUTE_LOST
        else -> EventReason.ROUTE_UNVERIFIED_TIMEOUT
    }

    /** Short machine-readable description of the detector input behind [classify]. */
    fun trigger(
        requestedStableId: String?,
        communicationConfirmedOnRequested: Boolean,
        recorderRoutedStableId: String?,
    ): String = when (classify(requestedStableId, communicationConfirmedOnRequested, recorderRoutedStableId)) {
        EventReason.RECORDER_ON_WRONG_DEVICE -> "recorderRouted=$recorderRoutedStableId"
        EventReason.COMMUNICATION_ROUTE_LOST -> "communicationConfirmed=false"
        else -> "recorderRouted=unknown"
    }

    fun isExpectedRecorderRoute(requestedStableId: String?, routedStableId: String): Boolean =
        if (requestedStableId == null) {
            routedStableId.startsWith(RouteLossDetector.BUILTIN_MIC_PREFIX)
        } else {
            routedStableId == requestedStableId
        }
}
