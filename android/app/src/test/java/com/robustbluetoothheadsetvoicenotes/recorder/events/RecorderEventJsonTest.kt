package com.robustbluetoothheadsetvoicenotes.recorder.events

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-rolled JSONL codec: round-trip, escaping, tolerance. */
class RecorderEventJsonTest {

    private fun sample(
        name: String = "soundcore Liberty 5 Pro",
        extra: Map<String, String> = mapOf("recorderName" to "Phone microphone"),
    ) = RecorderEvent(
        id = "abc-1",
        timeMs = 1_700_000_123_456L,
        uptimeMs = 987_654L,
        type = EventType.PAUSE,
        severity = EventSeverity.WARNING,
        reason = EventReason.RECORDER_ON_WRONG_DEVICE,
        message = "Paused: $name",
        sessionId = "s1",
        phaseBefore = "RECORDING",
        phaseAfter = "PAUSED_ROUTE_LOST",
        requestedStableId = "BLUETOOTH_SCO:AA:BB",
        requestedName = name,
        communicationStableId = null,
        recorderRoutedStableId = "BUILTIN_MIC:x",
        deviceStableId = "BLUETOOTH_SCO:AA:BB",
        deviceName = name,
        deviceKind = "BLUETOOTH_SCO",
        extra = extra,
    )

    private fun roundTrip(e: RecorderEvent): RecorderEvent? = RecorderEventJson.decode(RecorderEventJson.encode(e))

    @Test
    fun roundTripsEveryField() {
        val e = sample()
        assertEquals(e, roundTrip(e))
    }

    @Test
    fun roundTripsNullsAndEmptyExtra() {
        val e = RecorderEvent(
            timeMs = 5L, uptimeMs = 6L, type = EventType.DEVICE, severity = EventSeverity.INFO,
            reason = "X", message = "",
        )
        assertEquals(e, roundTrip(e))
    }

    @Test
    fun roundTripsQuotesBackslashesAndNewlinesInDeviceNames() {
        val nasty = "Bud\"s \\ \"quoted\"\nline2\r\n\ttabbed \u0001ctrl \u007f del"
        val e = sample(name = nasty, extra = mapOf("k\"ey\n" to nasty, "recorderName" to nasty))
        val line = RecorderEventJson.encode(e)
        assertFalse("must stay a single line", line.contains('\n') || line.contains('\r'))
        assertEquals(e, RecorderEventJson.decode(line))
    }

    @Test
    fun roundTripsUnicodeIncludingSurrogatePairs() {
        val name = "Bose\u00AE QC \u00DCber \u65E5\u672C\u8A9E \uD83D\uDE00 \u2028 end"
        val e = sample(name = name)
        val line = RecorderEventJson.encode(e)
        assertTrue("output is ASCII only", line.all { it.code in 0x20..0x7E })
        assertEquals(e, RecorderEventJson.decode(line))
    }

    @Test
    fun escapesAreStandardJson() {
        val sb = StringBuilder()
        RecorderEventJson.quote(sb, "a\"b\\c\nd\u0001\u00E9")
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001\\u00e9\"", sb.toString())
    }

    @Test
    fun decodesStandardJsonWithWhitespaceAndEscapes() {
        val json = """
            { "id" : "i", "timeMs" : 12 , "uptimeMs": 3.0, "type":"ROUTE", "severity":"INFO",
              "reason":"R", "message":"a\/b \u00e9 \b\f", "extra": { "k": "v" }, "ignored": [1, 2, {"x": null}, true] }
        """.trimIndent()
        val e = RecorderEventJson.decode(json)
        assertNotNull(e)
        assertEquals(12L, e!!.timeMs)
        assertEquals(3L, e.uptimeMs)
        assertEquals("a/b \u00e9 \b\u000C", e.message)
        assertEquals(mapOf("k" to "v"), e.extra)
    }

    @Test
    fun malformedInputYieldsNullNeverThrows() {
        val bad = listOf(
            "", "   ", "not json", "{", "{\"a\":", "{\"a\" 1}", "[1,2]", "\"str\"", "{\"timeMs\":1}",
            "{\"timeMs\":1,\"type\":\"NOPE\",\"reason\":\"R\"}",
            "{\"timeMs\":\"x\",\"type\":\"STATE\",\"reason\":\"R\"}",
            "{\"timeMs\":1,\"type\":\"STATE\"}",
            "{\"a\":\"\\u12\"}", "{\"a\":\"\\q\"}", "{\"a\":\"unterminated}",
            "{\"timeMs\":1,\"type\":\"STATE\",\"reason\":\"R\"} trailing",
            "[".repeat(5_000),
        )
        for (line in bad) assertNull("should reject: ${line.take(40)}", RecorderEventJson.decode(line))
    }

    @Test
    fun unknownSeverityDefaultsToInfoAndNonStringExtraValuesAreDropped() {
        val e = RecorderEventJson.decode(
            """{"timeMs":1,"type":"STATE","severity":"LOUD","reason":"R","extra":{"a":"1","b":2}}""",
        )
        assertNotNull(e)
        assertEquals(EventSeverity.INFO, e!!.severity)
        assertEquals(mapOf("a" to "1"), e.extra)
    }
}
