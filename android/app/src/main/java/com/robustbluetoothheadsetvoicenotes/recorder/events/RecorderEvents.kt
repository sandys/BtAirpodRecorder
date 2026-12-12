package com.robustbluetoothheadsetvoicenotes.recorder.events

import com.robustbluetoothheadsetvoicenotes.router.RouteLossDetector
import java.util.Locale

/**
 * Semantic event recorder on top of [RecorderEventLog]. Observability only: it never
 * influences recorder behaviour and never throws into the caller.
 *
 * It owns the small amount of context that makes events explain each other:
 * the session id, the device presence history (flap timing), the active pause
 * (so a resume can reference the pause reason and duration), and the pending
 * route-loss debounce start. Pure JVM (clocks are injected).
 * All public methods are thread-safe.
 */
class RecorderEvents(
    val log: RecorderEventLog,
    private val wallClock: () -> Long,
    private val uptimeClock: () -> Long,
) {
    /** A registry device as the recorder sees it. [kind] is `AudioDeviceKind.name`. */
    data class DeviceInfo(val stableId: String, val name: String, val kind: String)

    /** Route/phase facts attached to an event. Ids only; names are resolved here. */
    data class EventContext(
        val phaseBefore: String? = null,
        val phaseAfter: String? = null,
        val requestedStableId: String? = null,
        val communicationStableId: String? = null,
        val recorderRoutedStableId: String? = null,
    )

    enum class ResumeKind { USER, AUTO, SWITCH }

    private class ActivePause(val reason: String, val uptimeMs: Long, val eventId: String)

    private val lock = Any()
    private val names = HashMap<String, String>()
    private var presentDevices: Map<String, DeviceInfo>? = null
    private val lastDisconnectUptime = HashMap<String, Long>()
    private val lastConnectUptime = HashMap<String, Long>()
    private var lastCommunicationId: String? = null
    private var lastRecorderRoutedId: String? = null
    private var sessionId: String? = null
    private var sessionRequestedId: String? = null
    private var sessionStartUptime: Long? = null
    private var activePause: ActivePause? = null
    private var pendingSinceUptime: Long? = null

    // ------------------------------------------------------------ device facts

    /**
     * Feed every registry snapshot. The first call only establishes the baseline;
     * later calls log a connect/disconnect per stable id that appeared/vanished.
     */
    fun onDevices(devices: List<DeviceInfo>) {
        synchronized(lock) {
            val now = uptimeClock()
            val current = LinkedHashMap<String, DeviceInfo>()
            for (d in devices) {
                current[d.stableId] = d
                names[d.stableId] = d.name
            }
            val previous = presentDevices
            presentDevices = current
            if (previous == null) return@synchronized
            for ((id, d) in current) if (id !in previous) deviceConnected(d, now)
            for ((id, d) in previous) if (id !in current) deviceDisconnected(d, now)
        }
    }

    private fun deviceConnected(d: DeviceInfo, now: Long) {
        val gap = lastDisconnectUptime[d.stableId]?.let { now - it }
        lastConnectUptime[d.stableId] = now
        val extra = LinkedHashMap<String, String>()
        if (gap != null) extra[EventExtra.SINCE_DISCONNECT_MS] = gap.toString()
        if (gap != null && gap <= FLAP_WINDOW_MS) extra[EventExtra.FLAP] = "true"
        if (d.stableId == sessionRequestedId) extra[EventExtra.SESSION_DEVICE] = "true"
        val message = if (gap == null) {
            "${d.name} connected (${kindLabel(d.kind)})"
        } else {
            "${d.name} reconnected after ${formatMs(gap)}"
        }
        emit(
            EventType.DEVICE, EventSeverity.INFO, EventReason.DEVICE_CONNECTED, message,
            EventContext(requestedStableId = sessionRequestedId), d, extra,
        )
    }

    private fun deviceDisconnected(d: DeviceInfo, now: Long) {
        val up = lastConnectUptime[d.stableId]?.let { now - it }
        lastDisconnectUptime[d.stableId] = now
        val extra = LinkedHashMap<String, String>()
        if (up != null) extra[EventExtra.SINCE_CONNECT_MS] = up.toString()
        if (up != null && up <= FLAP_WINDOW_MS) extra[EventExtra.FLAP] = "true"
        val isSessionDevice = d.stableId == sessionRequestedId
        if (isSessionDevice) extra[EventExtra.SESSION_DEVICE] = "true"
        val suffix = if (up != null && up <= FLAP_WINDOW_MS) " after only ${formatMs(up)} connected" else ""
        emit(
            EventType.DEVICE,
            if (isSessionDevice) EventSeverity.WARNING else EventSeverity.INFO,
            EventReason.DEVICE_DISCONNECTED,
            "${d.name} disconnected (${kindLabel(d.kind)})$suffix",
            EventContext(requestedStableId = sessionRequestedId), d, extra,
        )
    }

    /** The confirmed communication device (router snapshot). Logs only changes. */
    fun onCommunicationDevice(device: DeviceInfo?) {
        synchronized(lock) {
            val newId = device?.stableId
            if (newId == lastCommunicationId) return@synchronized
            val old = lastCommunicationId
            lastCommunicationId = newId
            if (device != null) names[device.stableId] = device.name
            val offRequested = sessionId != null && sessionRequestedId != null && newId != sessionRequestedId
            emit(
                EventType.ROUTE,
                if (offRequested) EventSeverity.WARNING else EventSeverity.INFO,
                EventReason.COMMUNICATION_DEVICE_CHANGED,
                "Communication device: ${nameOrNone(old)} \u2192 ${nameOrNone(newId)}",
                EventContext(requestedStableId = sessionRequestedId, communicationStableId = newId),
                null,
                mapOf(
                    EventExtra.FROM to (old ?: ""),
                    EventExtra.FROM_NAME to nameOrNone(old),
                    EventExtra.TO to (newId ?: ""),
                    EventExtra.TO_NAME to nameOrNone(newId),
                ),
            )
        }
    }

    /** The active recorder's routed device while recording. Logs only changes. */
    fun onRecorderRouted(stableId: String?, name: String?) {
        synchronized(lock) {
            if (stableId == lastRecorderRoutedId) return@synchronized
            val old = lastRecorderRoutedId
            lastRecorderRoutedId = stableId
            if (stableId != null && name != null) names[stableId] = name
            val unexpected = stableId != null &&
                !RouteLossReason.isExpectedRecorderRoute(sessionRequestedId, stableId)
            emit(
                EventType.ROUTE,
                if (unexpected) EventSeverity.WARNING else EventSeverity.INFO,
                EventReason.RECORDER_ROUTE_CHANGED,
                "Recorder input: ${nameOrNone(old)} \u2192 ${nameOrNone(stableId)}",
                EventContext(requestedStableId = sessionRequestedId, recorderRoutedStableId = stableId),
                null,
                mapOf(
                    EventExtra.FROM to (old ?: ""),
                    EventExtra.FROM_NAME to nameOrNone(old),
                    EventExtra.TO to (stableId ?: ""),
                    EventExtra.TO_NAME to nameOrNone(stableId),
                ),
            )
        }
    }

    /** Silently records the recorder-routed device (after start/resume/pause) without an event. */
    fun setRecorderBaseline(stableId: String?) {
        synchronized(lock) { lastRecorderRoutedId = stableId }
    }

    // ----------------------------------------------------------------- session

    fun startRequested(requestedStableId: String?, config: Map<String, String>, ctx: EventContext) {
        synchronized(lock) {
            sessionId = "s" + wallClock().toString(36)
            sessionRequestedId = requestedStableId
            sessionStartUptime = null
            activePause = null
            pendingSinceUptime = null
            lastRecorderRoutedId = null
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.START_REQUESTED,
                "Start requested on ${nameOrPhone(requestedStableId)}",
                ctx.copy(requestedStableId = requestedStableId), null, config,
            )
        }
    }

    fun startSucceeded(ctx: EventContext, fileName: String?) {
        synchronized(lock) {
            sessionStartUptime = uptimeClock()
            lastRecorderRoutedId = ctx.recorderRoutedStableId
            val extra = LinkedHashMap<String, String>()
            if (fileName != null) extra[EventExtra.FILE] = fileName
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.START_OK,
                "Recording started on ${nameOrPhone(sessionRequestedId)}",
                ctx, null, extra,
            )
        }
    }

    /** A user/system stop that finalized the file. Ends the session. */
    fun stopped(ctx: EventContext, fileName: String?) {
        synchronized(lock) {
            val now = uptimeClock()
            val extra = LinkedHashMap<String, String>()
            if (fileName != null) extra[EventExtra.FILE] = fileName
            val duration = sessionStartUptime?.let { now - it }
            if (duration != null) extra[EventExtra.DURATION_MS] = duration.toString()
            activePause?.let {
                extra[EventExtra.STOPPED_WHILE_PAUSED] = it.reason
                extra[EventExtra.PAUSED_MS] = (now - it.uptimeMs).toString()
                extra[EventExtra.PAUSE_EVENT_ID] = it.eventId
            }
            val parts = ArrayList<String>()
            if (fileName != null) parts.add(fileName)
            if (duration != null) parts.add(formatMs(duration))
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.STOP_OK,
                "Recording stopped" + if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})",
                ctx, null, extra,
            )
            endSessionLocked()
        }
    }

    /** Informational transition (PREPARING / AWAITING_ROUTE / STOPPING) not covered elsewhere. */
    fun stateTransition(reason: String, message: String, ctx: EventContext) {
        synchronized(lock) {
            emit(EventType.STATE, EventSeverity.INFO, reason, message, ctx, null, emptyMap())
        }
    }

    /**
     * An error code surfaced to the user ([EventType.ERROR]). [endsSession] when the
     * session is over (phase ERROR / failed start); false for rejected operations
     * that leave the session running.
     */
    fun error(
        code: String,
        message: String,
        ctx: EventContext,
        endsSession: Boolean,
        severity: EventSeverity = EventSeverity.ERROR,
    ) {
        synchronized(lock) {
            val extra = LinkedHashMap<String, String>()
            extra[EventExtra.CODE] = code
            activePause?.let {
                extra[EventExtra.STOPPED_WHILE_PAUSED] = it.reason
                extra[EventExtra.PAUSE_EVENT_ID] = it.eventId
            }
            emit(EventType.ERROR, severity, code, message, ctx, null, extra)
            if (endsSession) endSessionLocked()
        }
    }

    private fun endSessionLocked() {
        sessionId = null
        sessionRequestedId = null
        sessionStartUptime = null
        activePause = null
        pendingSinceUptime = null
        lastRecorderRoutedId = null
    }

    // -------------------------------------------------------- pause and resume

    fun userPaused(ctx: EventContext) {
        synchronized(lock) {
            recordPause(
                EventReason.USER_PAUSE, EventSeverity.INFO,
                "Paused by user", ctx, emptyMap(),
            )
        }
    }

    fun switchPaused(ctx: EventContext) {
        synchronized(lock) {
            recordPause(
                EventReason.SWITCH_PAUSE, EventSeverity.INFO,
                "Paused to switch input", ctx, emptyMap(),
            )
        }
    }

    /**
     * Route-loss pause. [reason] is one of [EventReason.RECORDER_ON_WRONG_DEVICE],
     * [EventReason.COMMUNICATION_ROUTE_LOST], [EventReason.ROUTE_UNVERIFIED_TIMEOUT]
     * (see [RouteLossReason.classify]); [trigger] names the detector input.
     */
    fun routePaused(reason: String, ctx: EventContext, trigger: String) {
        synchronized(lock) {
            val now = uptimeClock()
            val extra = LinkedHashMap<String, String>()
            extra[EventExtra.TRIGGER] = trigger
            val pendingMs = pendingSinceUptime?.let { now - it }
            if (pendingMs != null) extra[EventExtra.PENDING_MS] = pendingMs.toString()
            val requested = nameOrPhone(ctx.requestedStableId)
            val message = when (reason) {
                EventReason.RECORDER_ON_WRONG_DEVICE ->
                    "Paused: recording input moved to ${nameOrNone(ctx.recorderRoutedStableId)} " +
                        "while $requested was selected"
                EventReason.COMMUNICATION_ROUTE_LOST ->
                    "Paused: $requested is no longer the active communication device " +
                        "(now ${nameOrNone(ctx.communicationStableId)})"
                else ->
                    "Paused: could not confirm the recording input on $requested" +
                        (if (pendingMs != null) " for ${formatMs(pendingMs)}" else "")
            }
            recordPause(reason, EventSeverity.WARNING, message, ctx, extra)
        }
    }

    private fun recordPause(
        reason: String,
        severity: EventSeverity,
        message: String,
        ctx: EventContext,
        extra: Map<String, String>,
    ) {
        val stored = emit(EventType.PAUSE, severity, reason, message, ctx, null, extra)
        activePause = ActivePause(reason, uptimeClock(), stored.id)
        pendingSinceUptime = null
        lastRecorderRoutedId = null // a paused recorder reports no routed device
    }

    /** Successful resume; links to the pause that it ends (reason + duration). */
    fun resumed(kind: ResumeKind, ctx: EventContext, attempt: String? = null) {
        synchronized(lock) {
            val now = uptimeClock()
            val pause = activePause
            activePause = null
            pendingSinceUptime = null
            lastRecorderRoutedId = ctx.recorderRoutedStableId
            val extra = LinkedHashMap<String, String>()
            val pausedMs = pause?.let { now - it.uptimeMs }
            if (pause != null) {
                extra[EventExtra.PAUSE_REASON] = pause.reason
                extra[EventExtra.PAUSE_EVENT_ID] = pause.eventId
            }
            if (pausedMs != null) extra[EventExtra.PAUSED_MS] = pausedMs.toString()
            if (attempt != null) extra[EventExtra.ATTEMPT] = attempt
            val where = nameOrPhone(ctx.requestedStableId)
            val after = if (pausedMs != null) " after ${formatMs(pausedMs)}" else ""
            val (reason, message) = when (kind) {
                ResumeKind.AUTO -> EventReason.AUTO_RESUME to "Auto-resumed on $where$after"
                ResumeKind.USER -> EventReason.USER_RESUME to "Resumed on $where$after"
                ResumeKind.SWITCH -> EventReason.SWITCH_RESUME to "Resumed on $where after switching input"
            }
            emit(EventType.RESUME, EventSeverity.INFO, reason, message, ctx, null, extra)
        }
    }

    /**
     * A resume that did not end the pause. [attempt] ("n/max") is set for the
     * automatic resume, which then logs an [EventType.AUTO_RESUME] attempt failure.
     */
    fun resumeFailed(kind: ResumeKind, code: String, message: String, ctx: EventContext, attempt: String?) {
        synchronized(lock) {
            val extra = LinkedHashMap<String, String>()
            extra[EventExtra.FAILURE] = code
            extra[EventExtra.CODE] = code
            activePause?.let {
                extra[EventExtra.PAUSE_REASON] = it.reason
                extra[EventExtra.PAUSE_EVENT_ID] = it.eventId
                extra[EventExtra.PAUSED_MS] = (uptimeClock() - it.uptimeMs).toString()
            }
            if (kind == ResumeKind.AUTO) {
                if (attempt != null) extra[EventExtra.ATTEMPT] = attempt
                emit(
                    EventType.AUTO_RESUME, EventSeverity.WARNING, EventReason.AUTO_RESUME_ATTEMPT_FAILED,
                    "Auto-resume attempt ${attempt ?: "?"} failed: $message", ctx, null, extra,
                )
            } else {
                emit(
                    EventType.RESUME, EventSeverity.WARNING, code,
                    "Resume failed: $message", ctx, null, extra,
                )
            }
        }
    }

    // ------------------------------------------------------- route-loss detail

    /** The detector reported Pending: a debounce window starts (lower severity). */
    fun routeLossPending(ctx: EventContext, remainingMs: Long) {
        synchronized(lock) {
            pendingSinceUptime = pendingSinceUptime ?: uptimeClock()
            emit(
                EventType.ROUTE, EventSeverity.INFO, EventReason.ROUTE_LOSS_PENDING,
                "Recording input not confirmed on ${nameOrPhone(ctx.requestedStableId)}; " +
                    "will pause in ${formatMs(remainingMs)} unless it recovers",
                ctx, null, mapOf(EventExtra.PENDING_MS to remainingMs.toString()),
            )
        }
    }

    /** The route recovered while a debounce was pending. No-op when nothing was pending. */
    fun routeLossCleared(ctx: EventContext) {
        synchronized(lock) {
            val since = pendingSinceUptime ?: return@synchronized
            pendingSinceUptime = null
            emit(
                EventType.ROUTE, EventSeverity.INFO, EventReason.ROUTE_LOSS_CLEARED,
                "Recording input recovered on ${nameOrPhone(ctx.requestedStableId)} " +
                    "after ${formatMs(uptimeClock() - since)}",
                ctx, null, mapOf(EventExtra.PENDING_MS to (uptimeClock() - since).toString()),
            )
        }
    }

    // ------------------------------------------------------------- auto-resume

    fun autoResumeEdge(ctx: EventContext) {
        synchronized(lock) {
            val id = ctx.requestedStableId
            val gap = id?.let { lastDisconnectUptime[it] }?.let { uptimeClock() - it }
            val extra = LinkedHashMap<String, String>()
            if (gap != null) extra[EventExtra.SINCE_DISCONNECT_MS] = gap.toString()
            emit(
                EventType.AUTO_RESUME, EventSeverity.INFO, EventReason.AUTO_RESUME_DEVICE_RETURNED,
                "${nameOrPhone(id)} returned; trying to resume automatically", ctx, null, extra,
            )
        }
    }

    fun autoResumeDisabled(ctx: EventContext) {
        synchronized(lock) {
            emit(
                EventType.AUTO_RESUME, EventSeverity.INFO, EventReason.AUTO_RESUME_DISABLED,
                "${nameOrPhone(ctx.requestedStableId)} returned but same-device auto-resume is off; " +
                    "staying paused",
                ctx, null, emptyMap(),
            )
        }
    }

    /** [why]: RETRIES_EXHAUSTED, DEVICE_UNAVAILABLE or DISABLED. */
    fun autoResumeGaveUp(ctx: EventContext, why: String, attempts: Int) {
        synchronized(lock) {
            emit(
                EventType.AUTO_RESUME, EventSeverity.WARNING, EventReason.AUTO_RESUME_GAVE_UP,
                "Gave up auto-resuming on ${nameOrPhone(ctx.requestedStableId)} after " +
                    "$attempts attempt${if (attempts == 1) "" else "s"} ($why); staying paused",
                ctx, null, mapOf(EventExtra.WHY to why, EventExtra.ATTEMPT to attempts.toString()),
            )
        }
    }

    // ------------------------------------------------------------------ switch

    fun switchRequested(fromId: String?, toId: String?, origin: String, ctx: EventContext) {
        synchronized(lock) {
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.SWITCH_REQUESTED,
                "Switch input: ${nameOrPhone(fromId)} \u2192 ${nameOrPhone(toId)} ($origin)",
                ctx, null, switchExtra(fromId, toId, origin),
            )
        }
    }

    /** Switch verified: the session's requested device becomes [toId]. */
    fun switchCommitted(fromId: String?, toId: String?, origin: String, ctx: EventContext) {
        synchronized(lock) {
            sessionRequestedId = toId
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.SWITCH_OK,
                "Switched input to ${nameOrPhone(toId)}", ctx.copy(requestedStableId = toId), null,
                switchExtra(fromId, toId, origin),
            )
        }
    }

    fun switchNoop(deviceId: String?, ctx: EventContext) {
        synchronized(lock) {
            emit(
                EventType.ACTION, EventSeverity.INFO, EventReason.SWITCH_NOOP,
                "Already recording on ${nameOrPhone(deviceId)}", ctx, null, emptyMap(),
            )
        }
    }

    private fun switchExtra(fromId: String?, toId: String?, origin: String): Map<String, String> = mapOf(
        EventExtra.FROM to (fromId ?: ""),
        EventExtra.FROM_NAME to nameOrPhone(fromId),
        EventExtra.TO to (toId ?: ""),
        EventExtra.TO_NAME to nameOrPhone(toId),
        EventExtra.ORIGIN to origin,
    )

    // ------------------------------------------------------------------ plumbing

    private fun emit(
        type: EventType,
        severity: EventSeverity,
        reason: String,
        message: String,
        ctx: EventContext,
        device: DeviceInfo?,
        extra: Map<String, String>,
    ): RecorderEvent {
        val merged = LinkedHashMap<String, String>(extra)
        if (ctx.communicationStableId != null && EventExtra.COMMUNICATION_NAME !in merged) {
            merged[EventExtra.COMMUNICATION_NAME] = nameOrNone(ctx.communicationStableId)
        }
        if (ctx.recorderRoutedStableId != null && EventExtra.RECORDER_NAME !in merged) {
            merged[EventExtra.RECORDER_NAME] = nameOrNone(ctx.recorderRoutedStableId)
        }
        val requestedName = when {
            ctx.requestedStableId != null -> nameOrNone(ctx.requestedStableId)
            sessionId != null -> PHONE_MIC
            else -> null
        }
        val event = RecorderEvent(
            timeMs = wallClock(),
            uptimeMs = uptimeClock(),
            type = type,
            severity = severity,
            reason = reason,
            message = message,
            sessionId = sessionId,
            phaseBefore = ctx.phaseBefore,
            phaseAfter = ctx.phaseAfter,
            requestedStableId = ctx.requestedStableId,
            requestedName = requestedName,
            communicationStableId = ctx.communicationStableId,
            recorderRoutedStableId = ctx.recorderRoutedStableId,
            deviceStableId = device?.stableId,
            deviceName = device?.name,
            deviceKind = device?.kind,
            extra = merged,
        )
        return log.add(event)
    }

    private fun nameOrNone(stableId: String?): String = when {
        stableId == null || stableId.isEmpty() -> "none"
        stableId.startsWith(RouteLossDetector.BUILTIN_MIC_PREFIX) -> PHONE_MIC
        else -> names[stableId] ?: stableId.substringAfter(':')
    }

    private fun nameOrPhone(stableId: String?): String =
        if (stableId == null || stableId.isEmpty()) PHONE_MIC else nameOrNone(stableId)

    companion object {
        const val PHONE_MIC = "Phone microphone"

        /** A connect/disconnect pair closer than this is flagged `flap`. */
        const val FLAP_WINDOW_MS = 10_000L

        /** "2.1 s" (one decimal, locale-independent). */
        fun formatMs(ms: Long): String =
            String.format(Locale.ROOT, "%.1f s", ms.coerceAtLeast(0L) / 1000.0)

        fun kindLabel(kind: String): String = when (kind) {
            "BLUETOOTH_SCO", "BLUETOOTH_A2DP" -> "Bluetooth"
            "BLE_HEADSET" -> "Bluetooth LE"
            "USB_HEADSET", "USB_DEVICE" -> "USB"
            "WIRED_HEADSET", "WIRED_HEADPHONES" -> "Wired"
            "BUILTIN_MIC" -> "Built-in"
            else -> kind
        }
    }
}
