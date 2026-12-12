package com.robustbluetoothheadsetvoicenotes.recorder.events

/** Severity of a [RecorderEvent]. Serialized by name. */
enum class EventSeverity { INFO, WARNING, ERROR }

/** Coarse category of a [RecorderEvent]; the precise cause is [RecorderEvent.reason]. */
enum class EventType {
    /** A device appeared in / disappeared from the registry. */
    DEVICE,

    /** Communication device / recorder-routed device changes and pending route loss. */
    ROUTE,

    /** The recording was paused (by the user, a switch, or a route loss). */
    PAUSE,

    /** The recording was resumed, or a resume was attempted and failed. */
    RESUME,

    /** Automatic resume bookkeeping: device returned, failed attempt, give-up. */
    AUTO_RESUME,

    /** User-initiated actions and their outcomes (start, stop, switch). */
    ACTION,

    /** Unrecoverable or rejected operations with an error code. */
    ERROR,

    /** Transitional state changes not explained by another event. */
    STATE,
}

/**
 * One observable fact about the recorder. Pure data: no Android types, so the
 * event log can be exercised on the JVM.
 *
 * [timeMs] is wall-clock (for display / export); [uptimeMs] is the monotonic
 * `elapsedRealtime` clock (for intervals). [id] is unique per event, assigned by
 * [RecorderEventLog.add] when empty.
 *
 * Names live in [extra] under the [EventExtra] keys, so the schema stays flat.
 */
data class RecorderEvent(
    val id: String = "",
    val timeMs: Long,
    val uptimeMs: Long,
    val type: EventType,
    val severity: EventSeverity,
    val reason: String,
    val message: String,
    val sessionId: String? = null,
    val phaseBefore: String? = null,
    val phaseAfter: String? = null,
    val requestedStableId: String? = null,
    val requestedName: String? = null,
    val communicationStableId: String? = null,
    val recorderRoutedStableId: String? = null,
    val deviceStableId: String? = null,
    val deviceName: String? = null,
    val deviceKind: String? = null,
    val extra: Map<String, String> = emptyMap(),
)

/** Keys used in [RecorderEvent.extra]; the JS formatter (src/eventLogFormat.ts) reads the same strings. */
object EventExtra {
    const val RECORDER_NAME = "recorderName"
    const val COMMUNICATION_NAME = "communicationName"
    const val PAUSE_REASON = "pauseReason"
    const val PAUSE_EVENT_ID = "pauseEventId"
    const val PAUSED_MS = "pausedMs"
    const val SINCE_DISCONNECT_MS = "sinceDisconnectMs"
    const val SINCE_CONNECT_MS = "sinceConnectMs"
    const val FLAP = "flap"
    const val SESSION_DEVICE = "sessionDevice"
    const val ATTEMPT = "attempt"
    const val FAILURE = "failure"
    const val WHY = "why"
    const val TRIGGER = "trigger"
    const val PENDING_MS = "pendingMs"
    const val FROM = "from"
    const val FROM_NAME = "fromName"
    const val TO = "to"
    const val TO_NAME = "toName"
    const val ORIGIN = "origin"
    const val FILE = "file"
    const val DURATION_MS = "durationMs"
    const val CODE = "code"
    const val STOPPED_WHILE_PAUSED = "stoppedWhilePaused"
}

/** Reason codes written to [RecorderEvent.reason]. The catalogue is documented in decision 29. */
object EventReason {
    // DEVICE
    const val DEVICE_CONNECTED = "DEVICE_CONNECTED"
    const val DEVICE_DISCONNECTED = "DEVICE_DISCONNECTED"

    // ROUTE
    const val COMMUNICATION_DEVICE_CHANGED = "COMMUNICATION_DEVICE_CHANGED"
    const val RECORDER_ROUTE_CHANGED = "RECORDER_ROUTE_CHANGED"
    const val ROUTE_LOSS_PENDING = "ROUTE_LOSS_PENDING"
    const val ROUTE_LOSS_CLEARED = "ROUTE_LOSS_CLEARED"

    // PAUSE (route-loss reasons mirror RouteLossDetector's rules)
    const val RECORDER_ON_WRONG_DEVICE = "RECORDER_ON_WRONG_DEVICE"
    const val COMMUNICATION_ROUTE_LOST = "COMMUNICATION_ROUTE_LOST"
    const val ROUTE_UNVERIFIED_TIMEOUT = "ROUTE_UNVERIFIED_TIMEOUT"
    const val USER_PAUSE = "USER_PAUSE"
    const val SWITCH_PAUSE = "SWITCH_PAUSE"

    // RESUME
    const val USER_RESUME = "USER_RESUME"
    const val AUTO_RESUME = "AUTO_RESUME"
    const val SWITCH_RESUME = "SWITCH_RESUME"

    // AUTO_RESUME
    const val AUTO_RESUME_DEVICE_RETURNED = "AUTO_RESUME_DEVICE_RETURNED"
    const val AUTO_RESUME_DISABLED = "AUTO_RESUME_DISABLED"
    const val AUTO_RESUME_ATTEMPT_FAILED = "AUTO_RESUME_ATTEMPT_FAILED"
    const val AUTO_RESUME_GAVE_UP = "AUTO_RESUME_GAVE_UP"

    // ACTION
    const val START_REQUESTED = "START_REQUESTED"
    const val START_OK = "START_OK"
    const val STOP_OK = "STOP_OK"
    const val SWITCH_REQUESTED = "SWITCH_REQUESTED"
    const val SWITCH_OK = "SWITCH_OK"
    const val SWITCH_NOOP = "SWITCH_NOOP"

    // STATE
    const val STATE_PREPARING = "STATE_PREPARING"
    const val STATE_AWAITING_ROUTE = "STATE_AWAITING_ROUTE"
    const val STATE_STOPPING = "STATE_STOPPING"
}
