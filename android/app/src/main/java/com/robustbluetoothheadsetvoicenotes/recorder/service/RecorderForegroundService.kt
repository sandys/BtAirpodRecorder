package com.robustbluetoothheadsetvoicenotes.recorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.robustbluetoothheadsetvoicenotes.R
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground microphone service and notification owner for the native session. */
class RecorderForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var coordinator: RecorderCoordinator
    private var explicitStop = false
    private var selfStopped = false

    /** True while addListener replays the current state: that replay must not stop the service. */
    private var replayingInitialState = false

    private val stateListener = RecorderCoordinator.StateListener { state ->
        if (!replayingInitialState) {
            when (state.phase) {
                RecorderStatePhase.RECORDING -> notifyState(getString(R.string.rec_notif_title))
                RecorderStatePhase.PAUSED_ROUTE_LOST ->
                    notifyState(getString(R.string.rec_notif_route_lost))
                RecorderStatePhase.PAUSED -> notifyState(getString(R.string.rec_notif_paused))
                RecorderStatePhase.ERROR -> {
                    notifyError(state.errorMessage ?: state.errorCode)
                    finishIfStill(RecorderStatePhase.ERROR)
                }
                RecorderStatePhase.IDLE -> finishIfStill(RecorderStatePhase.IDLE)
                else -> Unit
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = this
        createChannel()
        coordinator = RecorderSessionOwner.get(this)
        replayingInitialState = true
        try {
            coordinator.addListener(stateListener)
        } finally {
            replayingInitialState = false
        }
    }

    /**
     * The session ended (IDLE) or failed (ERROR): the service has no reason to stay
     * in the foreground. Re-checked against the live phase because the listener
     * callback is posted and a new session may already have started.
     */
    private fun finishIfStill(phase: RecorderStatePhase) {
        if (coordinator.state.phase != phase || selfStopped) return
        selfStopped = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                explicitStop = true
                scope.launch {
                    coordinator.stop()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE -> scope.launch { coordinator.pause() }
            else -> startInForeground()
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val failure: Exception? = try {
            startForeground(
                NOTIF_ID,
                buildNotification(initialStatusText().also { lastStateText = it }),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            null
        } catch (e: ForegroundServiceStartNotAllowedException) {
            e
        } catch (e: SecurityException) {
            e
        }
        if (failure != null) {
            val message = "Could not start the foreground recording service: " +
                (failure.message ?: failure.javaClass.simpleName)
            Log.e(TAG, message, failure)
            selfStopped = true
            // Active session -> terminated safely; idle -> published as ERROR.
            coordinator.reportFailure("FOREGROUND_SERVICE_FAILED", message)
            stopSelf()
        }
    }

    /** Status line matching the live phase (the service may be started only to show a test step). */
    private fun initialStatusText(): String = when (coordinator.state.phase) {
        RecorderStatePhase.IDLE, RecorderStatePhase.ERROR -> "Not recording"
        RecorderStatePhase.PAUSED -> getString(R.string.rec_notif_paused)
        RecorderStatePhase.PAUSED_ROUTE_LOST -> getString(R.string.rec_notif_route_lost)
        else -> getString(R.string.rec_notif_title)
    }

    /** Persistent, non-ongoing notification so a failed session is not silently dropped. */
    private fun notifyError(text: String?) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text ?: getString(R.string.rec_notif_error))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setAutoCancel(true)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(ERROR_NOTIF_ID, notification)
    }

    private fun notifyState(text: String) {
        lastStateText = text
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, buildNotification(text))
    }

    /** Re-post the status notification (e.g. the operator instruction changed). */
    private fun refreshNotification() {
        notifyState(lastStateText ?: getString(R.string.rec_notif_title))
    }

    @Volatile private var lastStateText: String? = null

    private fun serviceAction(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, RecorderForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildNotification(text: String): Notification {
        val instruction = operatorInstruction
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.rec_notif_pause), serviceAction(ACTION_PAUSE, 2))
            .addAction(0, getString(R.string.rec_notif_stop), serviceAction(ACTION_STOP, 3))
        if (instruction != null) {
            // Test runs: the single persistent notification carries the operator step, status second.
            builder.setContentTitle("Test step: $instruction")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$instruction\n\nStatus: $text"))
        } else {
            builder.setContentTitle(getString(R.string.app_name)).setContentText(text)
        }
        return builder.build()
    }

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.rec_notif_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = getString(R.string.rec_notif_channel_description) },
        )
    }

    override fun onDestroy() {
        if (running === this) running = null
        coordinator.removeListener(stateListener)
        val phase = coordinator.state.phase
        val sessionActive = phase != RecorderStatePhase.IDLE && phase != RecorderStatePhase.ERROR
        if (!explicitStop && sessionActive) {
            // Never block the main thread (start() may hold the coordinator mutex
            // for seconds): stop on the coordinator's process-level scope.
            coordinator.requestStop()
        }
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "recorder_channel"
        const val NOTIF_ID = 1001
        const val ERROR_NOTIF_ID = 1002
        private const val TAG = "RecorderService"
        const val ACTION_STOP = "com.robustbluetoothheadsetvoicenotes.action.STOP"
        const val ACTION_PAUSE = "com.robustbluetoothheadsetvoicenotes.action.PAUSE"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RecorderForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, RecorderForegroundService::class.java).setAction(ACTION_STOP),
            )
        }

        /**
         * Operator instruction shown in the persistent status notification (used by the debug
         * acceptance hook so a tester sees a single notification). null = normal status only.
         */
        @Volatile var operatorInstruction: String? = null
            private set

        @Volatile private var running: RecorderForegroundService? = null

        /**
         * Sets/clears the instruction in the ONE status notification. With no recording running,
         * the service is started so the instruction still lives in the status notification; when
         * cleared while idle, that notification is removed again.
         */
        fun setOperatorInstruction(context: Context, text: String?) {
            operatorInstruction = text?.takeIf { it.isNotBlank() }
            val service = running
            val idle = RecorderSessionOwner.get(context).state.phase == RecorderStatePhase.IDLE
            when {
                operatorInstruction != null && service == null -> start(context)
                operatorInstruction == null && service != null && idle -> stop(context)
                service != null -> Handler(Looper.getMainLooper()).post { service.refreshNotification() }
            }
        }
    }
}
