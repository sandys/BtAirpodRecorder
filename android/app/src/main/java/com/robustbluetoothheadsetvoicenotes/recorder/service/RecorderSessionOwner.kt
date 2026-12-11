package com.robustbluetoothheadsetvoicenotes.recorder.service

import android.annotation.SuppressLint
import android.content.Context
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator

/**
 * Process-authoritative session owner. The service and RN bridge resolve the
 * same coordinator; React activity/view recreation cannot replace the active
 * recorder or lose its route cleanup responsibility.
 *
 * The coordinator's coroutine scope is process-level (this object is never
 * torn down), so work that must outlive a service or RN module instance, such
 * as a non-blocking stop from `Service.onDestroy`, is run on it.
 */
object RecorderSessionOwner {
    // False positive: the coordinator is only ever created from
    // `context.applicationContext` (see get/RecorderCoordinator.create), so this
    // static reference cannot leak an Activity or Service.
    @SuppressLint("StaticFieldLeak")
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
