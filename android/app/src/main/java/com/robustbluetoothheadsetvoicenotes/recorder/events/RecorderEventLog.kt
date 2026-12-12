package com.robustbluetoothheadsetvoicenotes.recorder.events

import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thread-safe bounded ring buffer of [RecorderEvent]s (oldest evicted first).
 *
 * Pure JVM: persistence ([EventFileStore]) and the Android wiring
 * ([RecorderEventHub]) are layered on top via [addListener].
 * Listeners run on the adding thread, outside the buffer lock, and must not block;
 * an exception thrown by a listener is swallowed.
 */
class RecorderEventLog(
    val capacity: Int = DEFAULT_CAPACITY,
    private val idPrefix: String = System.currentTimeMillis().toString(36),
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val lock = Any()
    private val buffer = ArrayDeque<RecorderEvent>()
    private var counter = 0L
    private val listeners = CopyOnWriteArrayList<(RecorderEvent) -> Unit>()

    val size: Int get() = synchronized(lock) { buffer.size }

    /** Stores [event] (assigning an id when blank), evicting the oldest beyond [capacity]. */
    fun add(event: RecorderEvent): RecorderEvent {
        val stored = synchronized(lock) {
            val withId = if (event.id.isEmpty()) {
                counter += 1
                event.copy(id = "$idPrefix-$counter")
            } else {
                event
            }
            buffer.addLast(withId)
            while (buffer.size > capacity) buffer.removeFirst()
            withId
        }
        for (listener in listeners) {
            try {
                listener(stored)
            } catch (t: Throwable) {
                // A faulty observer must never break recording.
            }
        }
        return stored
    }

    /** Newest-first copy, at most [limit] entries (non-positive limit = none). */
    fun latest(limit: Int): List<RecorderEvent> {
        if (limit <= 0) return emptyList()
        synchronized(lock) {
            val out = ArrayList<RecorderEvent>(minOf(limit, buffer.size))
            val it = buffer.descendingIterator()
            while (it.hasNext() && out.size < limit) out.add(it.next())
            return out
        }
    }

    /** Oldest-first copy of everything held. */
    fun all(): List<RecorderEvent> = synchronized(lock) { ArrayList(buffer) }

    fun clear() {
        synchronized(lock) { buffer.clear() }
    }

    /**
     * Inserts events loaded from disk (oldest first) BEFORE the ones already held,
     * skipping ids that are already present and keeping only the newest [capacity].
     */
    fun prependHistory(history: List<RecorderEvent>) {
        synchronized(lock) {
            val known = HashSet<String>()
            buffer.forEach { if (it.id.isNotEmpty()) known.add(it.id) }
            val merged = ArrayList<RecorderEvent>(history.size + buffer.size)
            for (e in history) {
                if (e.id.isEmpty() || known.add(e.id)) merged.add(e)
            }
            merged.addAll(buffer)
            buffer.clear()
            val from = (merged.size - capacity).coerceAtLeast(0)
            for (i in from until merged.size) buffer.addLast(merged[i])
        }
    }

    fun addListener(listener: (RecorderEvent) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (RecorderEvent) -> Unit) {
        listeners.remove(listener)
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 500
    }
}
