package com.robustbluetoothheadsetvoicenotes.router

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

public class RouteStatusTest {
    @Test
    public fun bluetoothRequiresAllThreeLayers() {
        val id = "BLUETOOTH_SCO:AA:BB"
        assertTrue(RouteStatus(id, id, id).verifiedOnRequestedDevice)
        assertFalse(RouteStatus(id, id, "BUILTIN_MIC:phone#15").verifiedOnRequestedDevice)
        assertFalse(RouteStatus(id, null, id).verifiedOnRequestedDevice)
    }

    @Test
    public fun builtInRequiresActualBuiltInRecorderRoute() {
        assertTrue(
            RouteStatus(
                requestedStableId = null,
                communicationStableId = "BUILTIN_SPEAKER:phone#2",
                recorderRoutedStableId = "BUILTIN_MIC:phone#15",
            ).verifiedOnRequestedDevice,
        )
        assertFalse(
            RouteStatus(
                requestedStableId = null,
                recorderRoutedStableId = "WIRED_HEADSET:wired#3",
            ).verifiedOnRequestedDevice,
        )
    }
}
