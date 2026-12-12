package com.robustbluetoothheadsetvoicenotes.recorder.events

import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvents.DeviceInfo
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvents.EventContext
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvents.ResumeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Semantic recorder: flap timing, pause/resume linking, route-loss classification, sessions. */
class RecorderEventsTest {
    private var wall = 1_700_000_000_000L
    private var up = 10_000L
    private val log = RecorderEventLog(capacity = 100, idPrefix = "t")
    private val events = RecorderEvents(log, { wall }, { up })

    private val buds = DeviceInfo("BLUETOOTH_SCO:AA", "soundcore Liberty 5 Pro", "BLUETOOTH_SCO")
    private val other = DeviceInfo("BLUETOOTH_SCO:BB", "Headset B", "BLUETOOTH_SCO")
    private val phone = DeviceInfo("BUILTIN_MIC:mic#15", "Built-in mic", "BUILTIN_MIC")

    private fun advance(ms: Long) {
        wall += ms
        up += ms
    }

    private fun all(): List<RecorderEvent> = log.all()
    private fun last(): RecorderEvent = all().last()

    private fun ctx(requested: String? = buds.stableId, comm: String? = null, rec: String? = null) =
        EventContext("RECORDING", "PAUSED_ROUTE_LOST", requested, comm, rec)

    private fun startSession(requested: String? = buds.stableId) {
        events.startRequested(requested, mapOf("engine" to "MEDIA_RECORDER"), EventContext("IDLE", "PREPARING", requested))
        events.startSucceeded(EventContext("AWAITING_ROUTE", "RECORDING", requested, requested, requested), "rec_1.m4a")
    }

    // ------------------------------------------------------------ flap timing

    @Test
    fun firstSnapshotIsOnlyABaseline() {
        events.onDevices(listOf(buds, phone))
        assertTrue(all().isEmpty())
    }

    @Test
    fun reconnectReportsTimeSinceDisconnectAndFlagsAFlap() {
        events.onDevices(listOf(buds, phone))
        advance(5_000)
        events.onDevices(listOf(phone))
        val disconnect = last()
        assertEquals(EventType.DEVICE, disconnect.type)
        assertEquals(EventReason.DEVICE_DISCONNECTED, disconnect.reason)
        assertEquals(buds.stableId, disconnect.deviceStableId)
        assertEquals("soundcore Liberty 5 Pro disconnected (Bluetooth)", disconnect.message)
        assertNull("no connect time known for a baseline device", disconnect.extra[EventExtra.SINCE_CONNECT_MS])

        advance(2_100)
        events.onDevices(listOf(buds, phone))
        val connect = last()
        assertEquals(EventReason.DEVICE_CONNECTED, connect.reason)
        assertEquals("2100", connect.extra[EventExtra.SINCE_DISCONNECT_MS])
        assertEquals("true", connect.extra[EventExtra.FLAP])
        assertEquals("soundcore Liberty 5 Pro reconnected after 2.1 s", connect.message)
        assertEquals("BLUETOOTH_SCO", connect.deviceKind)
    }

    @Test
    fun aLongAbsenceIsNotAFlapAndALoneConnectHasNoGap() {
        events.onDevices(listOf(phone))
        advance(1_000)
        events.onDevices(listOf(phone, buds))
        assertEquals("soundcore Liberty 5 Pro connected (Bluetooth)", last().message)
        assertNull(last().extra[EventExtra.SINCE_DISCONNECT_MS])

        advance(60_000)
        events.onDevices(listOf(phone))
        advance(RecorderEvents.FLAP_WINDOW_MS + 1)
        events.onDevices(listOf(phone, buds))
        assertNull("beyond the window", last().extra[EventExtra.FLAP])
        assertEquals((RecorderEvents.FLAP_WINDOW_MS + 1).toString(), last().extra[EventExtra.SINCE_DISCONNECT_MS])
    }

    @Test
    fun disconnectSoonAfterConnectIsFlaggedAndMessageSaysSo() {
        events.onDevices(listOf(phone))
        advance(100)
        events.onDevices(listOf(phone, buds))
        advance(3_400)
        events.onDevices(listOf(phone))
        assertEquals("3400", last().extra[EventExtra.SINCE_CONNECT_MS])
        assertEquals("true", last().extra[EventExtra.FLAP])
        assertEquals("soundcore Liberty 5 Pro disconnected (Bluetooth) after only 3.4 s connected", last().message)
    }

    @Test
    fun sessionDeviceDisconnectIsAWarningOthersAreInfo() {
        events.onDevices(listOf(buds, other, phone))
        startSession()
        val before = all().size
        advance(10)
        events.onDevices(listOf(other, phone))
        advance(10)
        events.onDevices(listOf(phone))
        val newEvents = all().drop(before)
        assertEquals(EventSeverity.WARNING, newEvents[0].severity)
        assertEquals("true", newEvents[0].extra[EventExtra.SESSION_DEVICE])
        assertEquals(EventSeverity.INFO, newEvents[1].severity)
        assertEquals(buds.stableId, newEvents[0].requestedStableId)
    }

    // ------------------------------------------------------ communication/route

    @Test
    fun communicationDeviceChangesAreLoggedOnlyOnChange() {
        events.onCommunicationDevice(null)
        assertTrue(all().isEmpty())
        events.onCommunicationDevice(buds)
        events.onCommunicationDevice(buds)
        events.onCommunicationDevice(null)
        assertEquals(2, all().size)
        assertEquals("Communication device: none \u2192 soundcore Liberty 5 Pro", all()[0].message)
        assertEquals("Communication device: soundcore Liberty 5 Pro \u2192 none", all()[1].message)
        assertEquals(buds.stableId, all()[0].extra[EventExtra.TO])
        assertEquals("", all()[1].extra[EventExtra.TO])
    }

    @Test
    fun recorderRoutedChangesAreLoggedAndUnexpectedOnesWarn() {
        events.onDevices(listOf(buds, other, phone)) // learns display names
        startSession()
        events.onRecorderRouted(buds.stableId, buds.name) // equals the baseline from startSucceeded
        val n = all().size
        events.onRecorderRouted(phone.stableId, phone.name)
        val e = last()
        assertEquals(n + 1, all().size)
        assertEquals(EventReason.RECORDER_ROUTE_CHANGED, e.reason)
        assertEquals(EventSeverity.WARNING, e.severity)
        assertEquals("Recorder input: soundcore Liberty 5 Pro \u2192 Phone microphone", e.message)
        events.onRecorderRouted(phone.stableId, phone.name)
        assertEquals("unchanged route logs nothing", n + 1, all().size)
    }

    // ----------------------------------------------------- pause/resume linking

    @Test
    fun autoResumeReferencesThePauseReasonAndDuration() {
        events.onDevices(listOf(buds, phone))
        startSession()
        advance(30_000)
        events.routePaused(
            EventReason.COMMUNICATION_ROUTE_LOST,
            ctx(comm = null, rec = null),
            "communicationConfirmed=false",
        )
        val pause = last()
        assertEquals(EventType.PAUSE, pause.type)
        assertEquals(EventSeverity.WARNING, pause.severity)
        assertEquals("communicationConfirmed=false", pause.extra[EventExtra.TRIGGER])

        advance(2_100)
        events.resumed(
            ResumeKind.AUTO,
            EventContext("PAUSED_ROUTE_LOST", "RECORDING", buds.stableId, buds.stableId, buds.stableId),
            "1/4",
        )
        val resume = last()
        assertEquals(EventType.RESUME, resume.type)
        assertEquals(EventReason.AUTO_RESUME, resume.reason)
        assertEquals(EventReason.COMMUNICATION_ROUTE_LOST, resume.extra[EventExtra.PAUSE_REASON])
        assertEquals("2100", resume.extra[EventExtra.PAUSED_MS])
        assertEquals(pause.id, resume.extra[EventExtra.PAUSE_EVENT_ID])
        assertEquals("1/4", resume.extra[EventExtra.ATTEMPT])
        assertEquals("Auto-resumed on soundcore Liberty 5 Pro after 2.1 s", resume.message)
        assertEquals(pause.sessionId, resume.sessionId)
        assertNotNull(resume.sessionId)
    }

    @Test
    fun aResumeWithoutAPauseCarriesNoLink() {
        events.onDevices(listOf(buds, other, phone))
        startSession()
        events.resumed(ResumeKind.USER, EventContext("PAUSED", "RECORDING", buds.stableId))
        assertNull(last().extra[EventExtra.PAUSE_EVENT_ID])
        assertNull(last().extra[EventExtra.PAUSED_MS])
        assertEquals("Resumed on soundcore Liberty 5 Pro", last().message)
    }

    @Test
    fun aPauseIsConsumedByTheFirstResumeOnly() {
        startSession()
        events.userPaused(EventContext("RECORDING", "PAUSED", buds.stableId))
        advance(12_300)
        events.resumed(ResumeKind.USER, EventContext("PAUSED", "RECORDING", buds.stableId))
        assertEquals(EventReason.USER_PAUSE, last().extra[EventExtra.PAUSE_REASON])
        assertEquals("12300", last().extra[EventExtra.PAUSED_MS])
        advance(5)
        events.resumed(ResumeKind.USER, EventContext("PAUSED", "RECORDING", buds.stableId))
        assertNull(last().extra[EventExtra.PAUSE_EVENT_ID])
    }

    @Test
    fun switchPauseAndSwitchResumeAreLinkedToo() {
        startSession()
        events.switchPaused(EventContext("RECORDING", "PAUSED", buds.stableId))
        advance(800)
        events.resumed(ResumeKind.SWITCH, EventContext("PAUSED", "RECORDING", other.stableId))
        assertEquals(EventReason.SWITCH_RESUME, last().reason)
        assertEquals(EventReason.SWITCH_PAUSE, last().extra[EventExtra.PAUSE_REASON])
        assertEquals("800", last().extra[EventExtra.PAUSED_MS])
    }

    @Test
    fun stoppingWhilePausedRecordsThePauseAndEndsTheSession() {
        startSession()
        events.routePaused(EventReason.ROUTE_UNVERIFIED_TIMEOUT, ctx(), "recorderRouted=unknown")
        advance(4_000)
        events.stopped(EventContext("PAUSED_ROUTE_LOST", "IDLE", buds.stableId), "rec_1.m4a")
        val stop = last()
        assertEquals(EventReason.STOP_OK, stop.reason)
        assertEquals(EventReason.ROUTE_UNVERIFIED_TIMEOUT, stop.extra[EventExtra.STOPPED_WHILE_PAUSED])
        assertEquals("4000", stop.extra[EventExtra.PAUSED_MS])
        assertEquals("rec_1.m4a", stop.extra[EventExtra.FILE])
        assertNotNull(stop.sessionId)
        assertTrue(stop.message.startsWith("Recording stopped (rec_1.m4a, "))
        // The session is over: later events carry no session id and no stale pause link.
        events.onDevices(listOf(buds))
        events.onDevices(emptyList())
        assertNull(last().sessionId)
    }

    // ------------------------------------------------------ route-loss reasons

    @Test
    fun wrongDevicePauseMessageNamesBothDevices() {
        events.onDevices(listOf(buds, phone))
        startSession()
        events.routePaused(
            EventReason.RECORDER_ON_WRONG_DEVICE,
            ctx(rec = phone.stableId),
            RouteLossReason.trigger(buds.stableId, true, phone.stableId),
        )
        assertEquals(
            "Paused: recording input moved to Phone microphone while soundcore Liberty 5 Pro was selected",
            last().message,
        )
        assertEquals("recorderRouted=${phone.stableId}", last().extra[EventExtra.TRIGGER])
        assertEquals("Phone microphone", last().extra[EventExtra.RECORDER_NAME])
        assertEquals("soundcore Liberty 5 Pro", last().requestedName)
    }

    @Test
    fun communicationLostMessageSaysWhatIsActiveNow() {
        events.onDevices(listOf(buds, other, phone))
        startSession()
        events.routePaused(EventReason.COMMUNICATION_ROUTE_LOST, ctx(comm = other.stableId), "communicationConfirmed=false")
        assertEquals(
            "Paused: soundcore Liberty 5 Pro is no longer the active communication device (now Headset B)",
            last().message,
        )
        events.resumed(ResumeKind.USER, EventContext("PAUSED_ROUTE_LOST", "RECORDING", buds.stableId))
        events.routePaused(EventReason.COMMUNICATION_ROUTE_LOST, ctx(comm = null), "communicationConfirmed=false")
        assertTrue(last().message.endsWith("(now none)"))
    }

    @Test
    fun pendingDebounceIsRecordedAndTimeoutPauseReportsHowLongItWaited() {
        events.onDevices(listOf(buds, other, phone))
        startSession()
        events.routeLossPending(ctx(), 1_500)
        val pending = last()
        assertEquals(EventType.ROUTE, pending.type)
        assertEquals(EventSeverity.INFO, pending.severity)
        assertEquals(EventReason.ROUTE_LOSS_PENDING, pending.reason)
        assertEquals("1500", pending.extra[EventExtra.PENDING_MS])
        advance(1_500)
        events.routePaused(EventReason.ROUTE_UNVERIFIED_TIMEOUT, ctx(), "recorderRouted=unknown")
        assertEquals("1500", last().extra[EventExtra.PENDING_MS])
        assertEquals(
            "Paused: could not confirm the recording input on soundcore Liberty 5 Pro for 1.5 s",
            last().message,
        )
    }

    @Test
    fun routeLossClearedOnlyAppearsAfterAPending() {
        startSession()
        val n = all().size
        events.routeLossCleared(ctx())
        assertEquals("nothing pending -> nothing logged", n, all().size)
        events.routeLossPending(ctx(), 1_500)
        advance(700)
        events.routeLossCleared(ctx())
        assertEquals(EventReason.ROUTE_LOSS_CLEARED, last().reason)
        assertEquals("700", last().extra[EventExtra.PENDING_MS])
        events.routeLossCleared(ctx())
        assertEquals("cleared only once", n + 2, all().size)
    }

    // --------------------------------------------------------------- auto-resume

    @Test
    fun autoResumeEdgeAttemptsAndGiveUp() {
        events.onDevices(listOf(buds, phone))
        startSession()
        events.routePaused(EventReason.COMMUNICATION_ROUTE_LOST, ctx(), "communicationConfirmed=false")
        advance(1_000)
        events.onDevices(listOf(phone))
        advance(2_000)
        events.onDevices(listOf(buds, phone))
        events.autoResumeEdge(ctx())
        assertEquals(EventReason.AUTO_RESUME_DEVICE_RETURNED, last().reason)
        assertEquals("2000", last().extra[EventExtra.SINCE_DISCONNECT_MS])

        events.resumeFailed(ResumeKind.AUTO, "RESUME_ROUTE_NOT_VERIFIED", "route not verified", ctx(), "1/4")
        val failed = last()
        assertEquals(EventType.AUTO_RESUME, failed.type)
        assertEquals(EventReason.AUTO_RESUME_ATTEMPT_FAILED, failed.reason)
        assertEquals("1/4", failed.extra[EventExtra.ATTEMPT])
        assertEquals("RESUME_ROUTE_NOT_VERIFIED", failed.extra[EventExtra.FAILURE])
        assertEquals(EventReason.COMMUNICATION_ROUTE_LOST, failed.extra[EventExtra.PAUSE_REASON])
        assertEquals("Auto-resume attempt 1/4 failed: route not verified", failed.message)

        events.autoResumeGaveUp(ctx(), "RETRIES_EXHAUSTED", 4)
        assertEquals(EventReason.AUTO_RESUME_GAVE_UP, last().reason)
        assertEquals(EventSeverity.WARNING, last().severity)
        assertEquals("RETRIES_EXHAUSTED", last().extra[EventExtra.WHY])
        assertEquals("4", last().extra[EventExtra.ATTEMPT])
        // A failed attempt does not end the pause: the later success still links to it.
        events.resumed(ResumeKind.AUTO, EventContext("PAUSED_ROUTE_LOST", "RECORDING", buds.stableId), "5/4")
        assertEquals(EventReason.COMMUNICATION_ROUTE_LOST, last().extra[EventExtra.PAUSE_REASON])
    }

    @Test
    fun aFailedUserResumeIsAResumeEventWithTheFailureCodeAsReason() {
        startSession()
        events.userPaused(EventContext("RECORDING", "PAUSED", buds.stableId))
        events.resumeFailed(ResumeKind.USER, "RESUME_ROUTE_UNAVAILABLE", "could not re-establish", ctx(), null)
        assertEquals(EventType.RESUME, last().type)
        assertEquals("RESUME_ROUTE_UNAVAILABLE", last().reason)
        assertEquals(EventSeverity.WARNING, last().severity)
    }

    // ---------------------------------------------------------- session & errors

    @Test
    fun startRequestedCarriesTheConfigSummaryAndSessionId() {
        events.startRequested(
            buds.stableId,
            mapOf("engine" to "AUDIO_RECORD", "sampleRate" to "48000"),
            EventContext("IDLE", "PREPARING", buds.stableId),
        )
        val e = last()
        assertEquals(EventReason.START_REQUESTED, e.reason)
        assertEquals("AUDIO_RECORD", e.extra["engine"])
        assertEquals("48000", e.extra["sampleRate"])
        assertTrue(e.sessionId!!.startsWith("s"))
        assertEquals("IDLE", e.phaseBefore)
        assertEquals("PREPARING", e.phaseAfter)
    }

    @Test
    fun errorsEndTheSessionOnlyWhenAskedTo() {
        startSession()
        events.error(
            "SWITCH_ROUTE_FAILED", "Switch not verified", ctx(), endsSession = false,
            severity = EventSeverity.WARNING,
        )
        assertEquals(EventType.ERROR, last().type)
        assertEquals(EventSeverity.WARNING, last().severity)
        assertNotNull(last().sessionId)
        events.error("ENGINE_FAILED", "codec died", ctx(), endsSession = true)
        assertEquals("ENGINE_FAILED", last().reason)
        assertEquals(EventSeverity.ERROR, last().severity)
        assertEquals("ENGINE_FAILED", last().extra[EventExtra.CODE])
        assertNotNull(last().sessionId)
        events.onDevices(listOf(buds))
        events.onDevices(emptyList())
        assertNull("session ended by the error", last().sessionId)
    }

    @Test
    fun phoneMicSessionNamesThePhoneMicrophone() {
        startSession(requested = null)
        val start = all().first()
        assertEquals("Start requested on Phone microphone", start.message)
        assertEquals("Phone microphone", start.requestedName)
        assertNull(start.requestedStableId)
    }

    @Test
    fun switchEventsRecordFromToAndOriginAndRetargetTheSession() {
        events.onDevices(listOf(buds, other, phone))
        startSession()
        events.switchRequested(buds.stableId, other.stableId, "new-connection", EventContext("RECORDING", "RECORDING", buds.stableId))
        assertEquals("Switch input: soundcore Liberty 5 Pro \u2192 Headset B (new-connection)", last().message)
        assertEquals("new-connection", last().extra[EventExtra.ORIGIN])
        events.switchCommitted(buds.stableId, other.stableId, "new-connection", EventContext("PAUSED", "RECORDING", other.stableId))
        assertEquals(EventReason.SWITCH_OK, last().reason)
        assertEquals("Headset B", last().requestedName)
        // The retargeted session device now drives the warning level of disconnects.
        events.onDevices(listOf(buds, phone))
        assertEquals(EventSeverity.WARNING, last().severity)
        assertEquals(other.stableId, last().deviceStableId)
    }

    // ------------------------------------------------------------ classification

    @Test
    fun classificationMirrorsTheDetectorRuleOrder() {
        val req = buds.stableId
        // Rule 1: a known, unexpected recorder route wins even if communication is also lost.
        assertEquals(
            EventReason.RECORDER_ON_WRONG_DEVICE,
            RouteLossReason.classify(req, communicationConfirmedOnRequested = false, recorderRoutedStableId = phone.stableId),
        )
        // Rule 2: communication lost, recorder unknown or correct.
        assertEquals(EventReason.COMMUNICATION_ROUTE_LOST, RouteLossReason.classify(req, false, null))
        assertEquals(EventReason.COMMUNICATION_ROUTE_LOST, RouteLossReason.classify(req, false, req))
        // Rule 3: only an unknown recorder route that outlived the debounce.
        assertEquals(EventReason.ROUTE_UNVERIFIED_TIMEOUT, RouteLossReason.classify(req, true, null))
        // Phone-mic session: a Bluetooth recorder route is the wrong device; the mic itself is fine.
        assertEquals(EventReason.RECORDER_ON_WRONG_DEVICE, RouteLossReason.classify(null, true, buds.stableId))
        assertEquals(EventReason.ROUTE_UNVERIFIED_TIMEOUT, RouteLossReason.classify(null, true, null))
        assertEquals("communicationConfirmed=false", RouteLossReason.trigger(req, false, null))
        assertEquals("recorderRouted=unknown", RouteLossReason.trigger(req, true, null))
    }

    @Test
    fun classificationAgreesWithTheRealDetectorForEveryPauseNowInput() {
        val detector = { com.robustbluetoothheadsetvoicenotes.router.RouteLossDetector(debounceMs = 0L) }
        val requestedOptions = listOf(null, buds.stableId)
        val routedOptions = listOf(null, buds.stableId, other.stableId, phone.stableId)
        for (requested in requestedOptions) for (confirmed in listOf(true, false)) for (routed in routedOptions) {
            val decision = detector().evaluate(1_000L, requested, confirmed, routed)
            if (decision == com.robustbluetoothheadsetvoicenotes.router.RouteLossDecision.PauseNow) {
                val reason = RouteLossReason.classify(requested, confirmed, routed)
                val expectWrong = routed != null && !RouteLossReason.isExpectedRecorderRoute(requested, routed)
                val expectComm = !expectWrong && requested != null && !confirmed
                val expected = when {
                    expectWrong -> EventReason.RECORDER_ON_WRONG_DEVICE
                    expectComm -> EventReason.COMMUNICATION_ROUTE_LOST
                    else -> EventReason.ROUTE_UNVERIFIED_TIMEOUT
                }
                assertEquals("requested=$requested confirmed=$confirmed routed=$routed", expected, reason)
            }
        }
    }

    @Test
    fun formatMsAndKindLabels() {
        assertEquals("2.1 s", RecorderEvents.formatMs(2_100))
        assertEquals("0.0 s", RecorderEvents.formatMs(-5))
        assertEquals("1.5 s", RecorderEvents.formatMs(1_500))
        assertEquals("Bluetooth", RecorderEvents.kindLabel("BLUETOOTH_SCO"))
        assertEquals("Bluetooth LE", RecorderEvents.kindLabel("BLE_HEADSET"))
        assertEquals("USB", RecorderEvents.kindLabel("USB_HEADSET"))
        assertEquals("Wired", RecorderEvents.kindLabel("WIRED_HEADSET"))
        assertEquals("Built-in", RecorderEvents.kindLabel("BUILTIN_MIC"))
        assertEquals("WEIRD", RecorderEvents.kindLabel("WEIRD"))
    }
}
