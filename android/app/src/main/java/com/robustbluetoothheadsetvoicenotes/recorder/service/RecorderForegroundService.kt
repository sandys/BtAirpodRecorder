package com.robustbluetoothheadsetvoicenotes.recorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.robustbluetoothheadsetvoicenotes.R
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Foreground microphone service and notification owner for the native session. */
class RecorderForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var coordinator: RecorderCoordinator
    private var explicitStop = false

    private val stateListener = RecorderCoordinator.StateListener { state ->
        when (state.phase) {
            RecorderStatePhase.RECORDING -> notifyState(getString(R.string.rec_notif_title))
            RecorderStatePhase.PAUSED_ROUTE_LOST ->
                notifyState(getString(R.string.rec_notif_route_lost))
            RecorderStatePhase.PAUSED -> notifyState(getString(R.string.rec_notif_paused))
            else -> Unit
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        coordinator = RecorderSessionOwner.get(this)
        coordinator.addListener(stateListener)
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
        startForeground(
            NOTIF_ID,
            buildNotification(getString(R.string.rec_notif_title)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun notifyState(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, buildNotification(text))
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, RecorderForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.rec_notif_pause), serviceAction(ACTION_PAUSE, 2))
            .addAction(0, getString(R.string.rec_notif_stop), serviceAction(ACTION_STOP, 3))
            .build()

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
        coordinator.removeListener(stateListener)
        if (!explicitStop) {
            runBlocking(Dispatchers.IO) { coordinator.stop() }
        }
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "recorder_channel"
        const val NOTIF_ID = 1001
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
    }
}
