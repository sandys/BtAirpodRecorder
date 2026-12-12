package com.robustbluetoothheadsetvoicenotes.recorder.events

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** JSONL persistence on a temp dir: round trip, compaction, byte cap, corruption, I/O failure. */
class EventFileStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun event(n: Int, name: String = "dev$n") = RecorderEvent(
        id = "id$n",
        timeMs = 1_000L + n,
        uptimeMs = n.toLong(),
        type = EventType.DEVICE,
        severity = EventSeverity.INFO,
        reason = EventReason.DEVICE_CONNECTED,
        message = "$name connected",
        deviceName = name,
    )

    private fun lines(file: File): List<String> =
        if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    @Test
    fun appendThenLoadRoundTripsInOrder() {
        val file = File(tmp.root, "recorder-events.jsonl")
        val store = EventFileStore(file, maxLines = 100)
        for (i in 1..5) store.append(event(i))
        val loaded = EventFileStore(file, maxLines = 100).load()
        assertEquals((1..5).map { "id$it" }, loaded.map { it.id })
        assertEquals(event(3), loaded[2])
    }

    @Test
    fun loadOfMissingFileIsEmpty() {
        assertTrue(EventFileStore(File(tmp.root, "none.jsonl")).load().isEmpty())
    }

    @Test
    fun createsMissingParentDirectories() {
        val file = File(tmp.root, "a/b/events.jsonl")
        EventFileStore(file).append(event(1))
        assertEquals(1, lines(file).size)
    }

    @Test
    fun compactsToTheNewestLinesOnceSlackIsExceeded() {
        val file = File(tmp.root, "e.jsonl")
        val store = EventFileStore(file, maxLines = 10) // slack = 2
        for (i in 1..12) store.append(event(i))
        assertEquals("up to the slack the file just grows", 12, lines(file).size)
        store.append(event(13))
        val kept = lines(file)
        assertEquals(10, kept.size)
        assertEquals((4..13).map { "id$it" }, kept.map { RecorderEventJson.decode(it)!!.id })
        for (i in 14..20) store.append(event(i))
        assertTrue(lines(file).size <= 12)
        assertEquals("id20", RecorderEventJson.decode(lines(file).last())!!.id)
    }

    @Test
    fun loadTrimsAnOverlongFileAndRewritesIt() {
        val file = File(tmp.root, "e.jsonl")
        file.writeText((1..50).joinToString("\n") { RecorderEventJson.encode(event(it)) } + "\n")
        val loaded = EventFileStore(file, maxLines = 10).load()
        assertEquals((41..50).map { "id$it" }, loaded.map { it.id })
        assertEquals(10, lines(file).size)
        assertFalse("temp file must not linger", File(tmp.root, "e.jsonl.tmp").exists())
    }

    @Test
    fun byteCapKeepsOnlyTheNewestLinesThatFit() {
        val file = File(tmp.root, "e.jsonl")
        val oneLine = RecorderEventJson.encode(event(1)).length + 1L
        val store = EventFileStore(file, maxLines = 1000, maxBytes = oneLine * 3 + 5)
        file.writeText((1..10).joinToString("\n") { RecorderEventJson.encode(event(it)) } + "\n")
        val loaded = store.load()
        assertEquals(3, loaded.size)
        assertEquals(listOf("id8", "id9", "id10"), loaded.map { it.id })
        assertTrue(file.length() <= oneLine * 3 + 5)
    }

    @Test
    fun alwaysKeepsAtLeastTheNewestLineEvenIfItAloneExceedsTheByteCap() {
        val file = File(tmp.root, "e.jsonl")
        val store = EventFileStore(file, maxLines = 1000, maxBytes = 10)
        file.writeText(RecorderEventJson.encode(event(1)) + "\n" + RecorderEventJson.encode(event(2)) + "\n")
        assertEquals(listOf("id2"), store.load().map { it.id })
    }

    @Test
    fun corruptAndBlankLinesAreSkippedOnLoad() {
        val file = File(tmp.root, "e.jsonl")
        file.writeText(
            RecorderEventJson.encode(event(1)) + "\n\n" + "{broken json\n" +
                "garbage\n" + RecorderEventJson.encode(event(2)) + "\n",
        )
        val loaded = EventFileStore(file, maxLines = 100).load()
        assertEquals(listOf("id1", "id2"), loaded.map { it.id })
    }

    @Test
    fun deviceNamesWithNewlinesAndQuotesSurvivePersistence() {
        val file = File(tmp.root, "e.jsonl")
        val store = EventFileStore(file)
        val nasty = "Buds \"Pro\"\n2 \u00DC\uD83D\uDE00"
        store.append(event(1, nasty))
        store.append(event(2))
        assertEquals("one line per event", 2, lines(file).size)
        assertEquals(nasty, EventFileStore(file).load()[0].deviceName)
    }

    @Test
    fun clearRemovesTheFileAndAppendWorksAgain() {
        val file = File(tmp.root, "e.jsonl")
        val store = EventFileStore(file)
        store.append(event(1))
        store.clear()
        assertFalse(file.exists())
        assertTrue(store.load().isEmpty())
        store.append(event(2))
        assertEquals(listOf("id2"), store.load().map { it.id })
    }

    @Test
    fun ioFailuresNeverThrow() {
        // The "directory" is a regular file, so the log file can neither be created nor read.
        val blocker = tmp.newFile("blocker")
        val file = File(blocker, "sub/events.jsonl")
        val store = EventFileStore(file)
        store.append(event(1))
        assertTrue(store.load().isEmpty())
        store.clear()
    }
}
