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
     * from the wrong device, the communication route is no longer confirmed on
     * the requested device (it drops before the recorder is re-patched), or a
     * pending unknown-recorder-route window outlived its debounce.
     */
    public object PauseNow : RouteLossDecision {
        override fun toString(): String = "PauseNow"
    }

    /**
     * Recorder route unknown (null) and no wrong-device evidence yet. Re-evaluate at
     * [untilMs] (same clock as the `nowMs` passed to the detector); if the loss
     * persists the detector then returns [PauseNow].
     */
    public data class Pending(public val untilMs: Long) : RouteLossDecision
}
