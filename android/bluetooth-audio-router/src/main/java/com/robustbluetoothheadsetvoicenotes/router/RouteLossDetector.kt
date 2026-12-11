package com.robustbluetoothheadsetvoicenotes.router

/**
 * Pure route-loss and exact-device resume policy for recorder integrations.
 *
 * Policy (see [evaluate]); the rules are checked in this order (decision 27):
 *  1. recorder routed to a known identity that is not the expected route
 *     -> [RouteLossDecision.PauseNow], no debounce (wrong-device audio is
 *     already being captured; AudioFlinger can re-patch a live input to the
 *     built-in mic within ~250 ms of an SCO drop);
 *  2. selected-device session whose communication route is NOT confirmed on the
 *     requested device -> [RouteLossDecision.PauseNow], no debounce. The
 *     communication/SCO state drops ~250 ms BEFORE the recorder is re-patched,
 *     so this is the earliest reliable evidence and pausing here keeps the
 *     wrong-device window as small as possible;
 *  3. recorder route unknown (null) while no wrong-device evidence exists
 *     -> [RouteLossDecision.Pending] for [DEFAULT_DEBOUNCE_MS], then PauseNow;
 *  4. everything good -> [RouteLossDecision.KeepRecording] and pending is reset.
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
     * @param communicationConfirmedOnRequested ignored when [requestedStableId] is null;
     *   false for a selected device is an immediate [RouteLossDecision.PauseNow].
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
        // D5: communication not confirmed on the requested device is proof enough.
        if (requestedStableId != null && !communicationConfirmedOnRequested) {
            pendingLossSinceMs = null
            return RouteLossDecision.PauseNow
        }
        if (recorderRoutedStableId != null) {
            pendingLossSinceMs = null
            return RouteLossDecision.KeepRecording
        }
        // Only unknown recorder route reaches here: no wrong-device evidence, debounce.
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
