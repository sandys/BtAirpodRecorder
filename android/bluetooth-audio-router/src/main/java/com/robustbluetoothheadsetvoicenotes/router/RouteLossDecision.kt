package com.robustbluetoothheadsetvoicenotes.router

/**
 * Explicit outcome of [RouteLossDetector.evaluate].
 *
 * Callers must handle all three cases; `when` over this sealed type is exhaustive.
 */
public sealed interface RouteLossDecision {
    /** Both route layers are good (or not applicable); nothing is pending. */
    public object KeepRecording : RouteLossDecision {
        override fun toString(): String = "KeepRecording"
    }

    /**
     * Pause the recorder immediately. Either the recorder is demonstrably capturing
     * from the wrong device (wrong-device audio is already being written) or a
     * pending communication-only loss outlived its debounce.
     */
    public object PauseNow : RouteLossDecision {
        override fun toString(): String = "PauseNow"
    }

    /**
     * Possible loss with no wrong-device audio proven yet. Re-evaluate at
     * [untilMs] (same clock as the `nowMs` passed to the detector); if the loss
     * persists the detector then returns [PauseNow].
     */
    public data class Pending(public val untilMs: Long) : RouteLossDecision
}
