package com.robustbluetoothheadsetvoicenotes.router

/**
 * Pure route-loss and exact-device resume policy for recorder integrations.
 *
 * Policy (see [evaluate]):
 *  - recorder routed to a known identity that is not the expected route
 *    -> [RouteLossDecision.PauseNow] with no debounce (wrong-device audio is
 *    already being captured; AudioFlinger can re-patch a live input to the
 *    built-in mic within ~250 ms of an SCO drop);
 *  - recorder route unknown (null) or, for selected sessions, communication
 *    layer unconfirmed while the recorder route still matches
 *    -> [RouteLossDecision.Pending] for [DEFAULT_DEBOUNCE_MS], then PauseNow;
 *  - everything good -> [RouteLossDecision.KeepRecording] and pending is reset.
 *
 * Expected route: the requested stable id when a device is selected; any
 * identity starting with [BUILTIN_MIC_PREFIX] when [evaluate] is called with a
 * null requested id (explicit phone-mic session).
 */
public class RouteLossDetector public constructor(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private var pendingLossSinceMs: Long? = null

    /**
     * Decide what to do with a recording session given the current route truth.
     *
     * @param nowMs monotonic clock (e.g. `SystemClock.elapsedRealtime()`).
     * @param requestedStableId selected device, or null for a built-in-mic session.
     * @param communicationConfirmedOnRequested ignored when [requestedStableId] is null.
     * @param recorderRoutedStableId stable id from the recorder's routed device, null if unknown.
     */
    @Synchronized
    public fun evaluate(
        nowMs: Long,
        requestedStableId: String?,
        communicationConfirmedOnRequested: Boolean,
        recorderRoutedStableId: String?,
    ): RouteLossDecision {
        if (recorderRoutedStableId != null &&
            !isExpectedRecorderRoute(requestedStableId, recorderRoutedStableId)
        ) {
            pendingLossSinceMs = null
            return RouteLossDecision.PauseNow
        }
        val recorderRouteKnownGood = recorderRoutedStableId != null
        val communicationGood = requestedStableId == null || communicationConfirmedOnRequested
        if (recorderRouteKnownGood && communicationGood) {
            pendingLossSinceMs = null
            return RouteLossDecision.KeepRecording
        }
        val since = pendingLossSinceMs ?: nowMs.also { pendingLossSinceMs = it }
        val until = since + debounceMs
        if (nowMs >= until) {
            pendingLossSinceMs = null
            return RouteLossDecision.PauseNow
        }
        return RouteLossDecision.Pending(until)
    }

    /**
     * Boolean convenience over [evaluate]: true only for [RouteLossDecision.PauseNow].
     * Unlike earlier versions, a null [requestedStableId] (built-in-mic session)
     * is now evaluated rather than ignored.
     */
    public fun shouldPauseOnLoss(
        nowMs: Long,
        requestedStableId: String?,
        communicationConfirmedOnRequested: Boolean,
        recorderRoutedStableId: String?,
    ): Boolean = evaluate(
        nowMs,
        requestedStableId,
        communicationConfirmedOnRequested,
        recorderRoutedStableId,
    ) == RouteLossDecision.PauseNow

    public fun canResumeSameDevice(
        requestedStableId: String?,
        deviceAvailable: Boolean,
        communicationConfirmedOnRequested: Boolean,
        recorderRoutedStableId: String?,
    ): Boolean {
        if (requestedStableId == null) {
            return recorderRoutedStableId?.startsWith(BUILTIN_MIC_PREFIX) == true
        }
        return deviceAvailable &&
            communicationConfirmedOnRequested &&
            recorderRoutedStableId == requestedStableId
    }

    @Synchronized
    public fun reset(): Unit { pendingLossSinceMs = null }

    private fun isExpectedRecorderRoute(requestedStableId: String?, routedStableId: String): Boolean =
        if (requestedStableId == null) {
            routedStableId.startsWith(BUILTIN_MIC_PREFIX)
        } else {
            routedStableId == requestedStableId
        }

    public companion object {
        public const val DEFAULT_DEBOUNCE_MS: Long = 1_500L

        /** Stable-id prefix of built-in microphone identities. */
        public const val BUILTIN_MIC_PREFIX: String = "BUILTIN_MIC:"
    }
}
