package com.robustbluetoothheadsetvoicenotes.recorder.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.robustbluetoothheadsetvoicenotes.router.RouterPermissions

/** App permissions; Bluetooth-specific policy is delegated to the router library. */
object ScopedPermissions {
    fun hasRecordAudio(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasBluetoothConnect(context: Context): Boolean =
        RouterPermissions.hasBluetoothConnect(context)

    fun hasPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun requiredRuntimePermissions(includeBluetooth: Boolean): Array<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (includeBluetooth) add(RouterPermissions.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()
}
