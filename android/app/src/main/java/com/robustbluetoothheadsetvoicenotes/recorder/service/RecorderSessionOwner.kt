package com.robustbluetoothheadsetvoicenotes.recorder.service

import android.content.Context
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator

/**
 * Process-authoritative session owner. The service and RN bridge resolve the
 * same coordinator; React activity/view recreation cannot replace the active
 * recorder or lose its route cleanup responsibility.
 */
object RecorderSessionOwner {
    @Volatile private var coordinator: RecorderCoordinator? = null

    fun get(context: Context): RecorderCoordinator = coordinator ?: synchronized(this) {
        coordinator ?: RecorderCoordinator.create(context.applicationContext).also {
            it.startRegistry()
            coordinator = it
        }
    }

    suspend fun stop(context: Context) {
        get(context).stop()
    }
}
