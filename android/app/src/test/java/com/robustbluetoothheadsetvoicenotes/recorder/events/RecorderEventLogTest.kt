package com.robustbluetoothheadsetvoicenotes.recorder.events

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Ring buffer: bound, order, ids, listeners, history merge, thread-safety smoke. */
class RecorderEventLogTest {

    private fun event(n: Int, id: String = "") = RecorderEvent(
        id = id,
        timeMs = 1_000L + n,
        uptimeMs = n.toLong(),
        type = EventType.STATE,
        severity = EventSeverity.INFO,
        reason = "R$n",
        message = "m$n",
    )

    @Test
    fun boundedToCapacityDroppingOldest() {
        val log = RecorderEventLog(capacity = 5, idPrefix = "t")
        for (i in 1..12) log.add(event(i))
        assertEquals(5, log.size)
        assertEquals(listOf("R8", "R9", "R10", "R11", "R12"), log.all().map { it.reason })
    }

    @Test
    fun latestIsNewestFirstAndHonoursLimit() {
        val log = RecorderEventLog(capacity = 10, idPrefix = "t")
        for (i in 1..4) log.add(event(i))
        assertEquals(listOf("R4", "R3", "R2", "R1"), log.latest(100).map { it.reason })
        assertEquals(listOf("R4", "R3"), log.latest(2).map { it.reason })
        assertTrue(log.latest(0).isEmpty())
        assertTrue(log.latest(-3).isEmpty())
    }

    @Test
    fun assignsUniqueIdsButKeepsExistingOnes() {
        val log = RecorderEventLog(capacity = 10, idPrefix = "p")
        val a = log.add(event(1))
        val b = log.add(event(2))
        val c = log.add(event(3, id = "keep-me"))
        assertEquals("p-1", a.id)
        assertEquals("p-2", b.id)
        assertEquals("keep-me", c.id)
    }

    @Test
    fun clearEmptiesTheBuffer() {
        val log = RecorderEventLog(capacity = 3, idPrefix = "t")
        log.add(event(1))
        log.clear()
        assertEquals(0, log.size)
        assertTrue(log.latest(10).isEmpty())
    }

    @Test
    fun listenersSeeEachStoredEventAndFailuresAreIsolated() {
        val log = RecorderEventLog(capacity = 3, idPrefix = "t")
        val seen = ArrayList<String>()
        log.addListener { throw IllegalStateException("faulty observer") }
        log.addListener { seen.add(it.id) }
        log.add(event(1))
        log.add(event(2))
        assertEquals(listOf("t-1", "t-2"), seen)
        assertEquals(2, log.size)
    }

    @Test
    fun removedListenerIsNotCalled() {
        val log = RecorderEventLog(capacity = 3, idPrefix = "t")
        var calls = 0
        val listener: (RecorderEvent) -> Unit = { calls++ }
        log.addListener(listener)
        log.add(event(1))
        log.removeListener(listener)
        log.add(event(2))
        assertEquals(1, calls)
    }

    @Test
    fun prependHistoryPutsLoadedEventsBeforeLiveOnesAndDedupes() {
        val log = RecorderEventLog(capacity = 5, idPrefix = "t")
        val live = log.add(event(10))
        log.prependHistory(listOf(event(1, "h1"), event(2, "h2"), live, event(3, "h3")))
        assertEquals(listOf("h1", "h2", "h3", live.id), log.all().map { it.id })
    }

    @Test
    fun prependHistoryKeepsOnlyTheNewestWithinCapacity() {
        val log = RecorderEventLog(capacity = 4, idPrefix = "t")
        log.add(event(10))
        log.add(event(11))
        log.prependHistory((1..6).map { event(it, "h$it") })
        val ids = log.all().map { it.id }
        assertEquals(4, ids.size)
        assertEquals(listOf("h5", "h6"), ids.take(2))
        assertEquals(listOf("t-1", "t-2"), ids.drop(2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveCapacity() {
        RecorderEventLog(capacity = 0)
    }

    @Test
    fun concurrentAddersNeverExceedCapacityAndGetUniqueIds() {
        val capacity = 100
        val threads = 8
        val perThread = 1_000
        val log = RecorderEventLog(capacity = capacity, idPrefix = "c")
        val ids = ConcurrentHashMap.newKeySet<String>()
        val listenerCalls = AtomicInteger()
        log.addListener { listenerCalls.incrementAndGet() }
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                try {
                    start.await()
                    for (i in 0 until perThread) {
                        ids.add(log.add(event(t * perThread + i)).id)
                        if (i % 50 == 0) {
                            log.latest(10) // concurrent readers must not fail
                            log.all()
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue("workers finished", done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(capacity, log.size)
        assertEquals(threads * perThread, ids.size)
        assertEquals(threads * perThread, listenerCalls.get())
        assertEquals(capacity, log.all().map { it.id }.toSet().size)
    }
}
