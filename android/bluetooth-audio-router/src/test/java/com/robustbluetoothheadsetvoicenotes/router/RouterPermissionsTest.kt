package com.robustbluetoothheadsetvoicenotes.router

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

public class RouterPermissionsTest {
    @Test
    public fun onlyBluetoothKindsNeedNearbyDevicesPermission() {
        assertTrue(RouterPermissions.requiresBluetoothPermission("BLUETOOTH_SCO:AA"))
        assertTrue(RouterPermissions.requiresBluetoothPermission("BLE_HEADSET:AA"))
        assertFalse(RouterPermissions.requiresBluetoothPermission(null))
        assertFalse(RouterPermissions.requiresBluetoothPermission("WIRED_HEADSET:wired"))
        assertFalse(RouterPermissions.requiresBluetoothPermission("USB_HEADSET:usb"))
    }
}
