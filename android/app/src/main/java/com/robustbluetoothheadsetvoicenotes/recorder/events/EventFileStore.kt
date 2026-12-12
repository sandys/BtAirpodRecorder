package com.robustbluetoothheadsetvoicenotes.recorder.events

import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque

/**
 * Append-only JSONL persistence for the event log (one [RecorderEventJson] line per
 * event). Uses `java.io` only, so it runs on the JVM unit-test classpath.
 *
 * Bounded: when the file exceeds [maxLines] (plus a slack, so compaction is
 * amortised) or [maxBytes], it is rewritten with the newest lines that fit both
 * limits. Corrupt lines are skipped on load. Every public method swallows I/O
 * failures (observability must never crash recording); callers invoke it off the
 * main thread (see [RecorderEventHub]).
 */
internal class EventFileStore(
    private val file: File,
    private val maxLines: Int = DEFAULT_MAX_LINES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val lock = Any()

    /** Lines currently in the file; -1 = not yet known. */
    private var lineCount = -1

    /** Loads the newest events (oldest first) and compacts an over-limit file. */
    fun load(): List<RecorderEvent> = synchronized(lock) {
        try {
            if (!file.isFile) {
                lineCount = 0
                return@synchronized emptyList<RecorderEvent>()
            }
            val kept = readKeptLines()
            if (kept.size != countLinesLocked() || file.length() > maxBytes) rewrite(kept)
            lineCount = kept.size
            kept.mapNotNull { RecorderEventJson.decode(it) }
        } catch (e: Exception) {
            emptyList<RecorderEvent>()
        }
    }

    fun append(event: RecorderEvent) {
        synchronized(lock) {
            try {
                file.parentFile?.mkdirs()
                val bytes = (RecorderEventJson.encode(event) + "\n").toByteArray(Charsets.UTF_8)
                FileOutputStream(file, true).use { it.write(bytes) }
                if (lineCount < 0) lineCount = countLinesLocked() else lineCount += 1
                if (lineCount > maxLines + slack() || file.length() > maxBytes) {
                    rewrite(readKeptLines())
                    lineCount = countLinesLocked()
                }
            } catch (e: Exception) {
                // Never crash on I/O errors.
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            try {
                if (file.exists()) file.delete()
                lineCount = 0
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun slack(): Int = (maxLines / 4).coerceAtLeast(1)

    private fun countLinesLocked(): Int {
        if (!file.isFile) return 0
        var n = 0
        file.bufferedReader(Charsets.UTF_8).useLines { lines -> lines.forEach { if (it.isNotBlank()) n++ } }
        return n
    }

    /** Newest lines (oldest first) that fit [maxLines] and [maxBytes]; blank lines dropped. */
    private fun readKeptLines(): List<String> {
        val tail = ArrayDeque<String>()
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                tail.addLast(line)
                if (tail.size > maxLines) tail.removeFirst()
            }
        }
        var total = 0L
        val out = ArrayList<String>(tail.size)
        val it = tail.descendingIterator()
        while (it.hasNext()) {
            val line = it.next()
            total += line.length + 1L
            if (total > maxBytes && out.isNotEmpty()) break
            out.add(line)
        }
        out.reverse()
        return out
    }

    private fun rewrite(lines: List<String>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { w ->
            for (line in lines) {
                w.write(line)
                w.write("\n")
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    companion object {
        const val DEFAULT_MAX_LINES: Int = 2000
        const val DEFAULT_MAX_BYTES: Long = 1_000_000L
    }
}
