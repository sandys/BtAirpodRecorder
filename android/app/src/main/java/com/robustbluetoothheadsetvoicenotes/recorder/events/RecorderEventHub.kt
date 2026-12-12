package com.robustbluetoothheadsetvoicenotes.recorder.events

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Process-wide Android wiring of the event log: owns the in-memory ring
 * ([RecorderEventLog]), the [RecorderEvents] recorder and the app-private JSONL file
 * (`filesDir/recorder-events.jsonl`).
 *
 * All disk I/O (history load, appends, clear) runs on one daemon background thread, in
 * submission order, so nothing blocks the main thread and appends never precede the
 * initial load. Failures are swallowed by [EventFileStore].
 */
internal object RecorderEventHub {
    private const val FILE_NAME = "recorder-events.jsonl"

    class Instance(
        val events: RecorderEvents,
        private val store: EventFileStore,
        private val executor: ExecutorService,
        private val loaded: CountDownLatch,
    ) {
        val log: RecorderEventLog get() = events.log

        /** Waits (bounded) for the on-disk history to be merged; call from a non-main thread. */
        fun awaitLoaded(timeoutMs: Long): Boolean = try {
            loaded.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        fun clear() {
            log.clear()
            try {
                executor.execute { store.clear() }
            } catch (e: RuntimeException) {
                // executor rejected: nothing to persist
            }
        }
    }

    @Volatile private var instance: Instance? = null

    fun get(context: Context): Instance = instance ?: synchronized(this) {
        instance ?: build(context.applicationContext).also { instance = it }
    }

    private fun build(app: Context): Instance {
        val log = RecorderEventLog()
        val store = EventFileStore(File(app.filesDir, FILE_NAME))
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "recorder-event-io").apply { isDaemon = true }
        }
        val loaded = CountDownLatch(1)
        executor.execute {
            try {
                log.prependHistory(store.load())
            } finally {
                loaded.countDown()
            }
        }
        log.addListener { event ->
            try {
                executor.execute { store.append(event) }
            } catch (e: RuntimeException) {
                // executor rejected: skip persistence, keep the in-memory log
            }
        }
        val events = RecorderEvents(
            log,
            wallClock = { System.currentTimeMillis() },
            uptimeClock = { SystemClock.elapsedRealtime() },
        )
        return Instance(events, store, executor, loaded)
    }
}
