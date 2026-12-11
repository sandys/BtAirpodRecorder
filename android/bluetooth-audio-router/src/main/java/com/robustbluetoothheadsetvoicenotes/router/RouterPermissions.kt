package com.robustbluetoothheadsetvoicenotes.router

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Permission policy for already-connected Android communication devices. */
public object RouterPermissions {
    public const val BLUETOOTH_CONNECT: String = Manifest.permission.BLUETOOTH_CONNECT
    public const val MODIFY_AUDIO_SETTINGS: String = Manifest.permission.MODIFY_AUDIO_SETTINGS

    public fun hasBluetoothConnect(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    public fun requiresBluetoothPermission(stableId: String?): Boolean =
        stableId?.let {
            it.startsWith("BLUETOOTH_SCO:") || it.startsWith("BLE_HEADSET:")
        } == true

    /** Runtime permissions needed specifically for a selected router device. */
    public fun runtimePermissionsFor(stableId: String?): List<String> =
        if (requiresBluetoothPermission(stableId)) listOf(BLUETOOTH_CONNECT) else emptyList()
}
