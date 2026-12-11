package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

public class AudioDeviceIdentityTest {
    @Test
    public fun addressPresentBuildsKindColonAddress() {
        val identity = AudioDeviceIdentity.from(
            fakeDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "AA:BB:CC:DD:EE:FF", "Buds"),
        )
        assertEquals("BLUETOOTH_SCO:AA:BB:CC:DD:EE:FF", identity.stableId)
        assertEquals(AudioDeviceKind.BLUETOOTH_SCO, identity.kind)
        assertEquals("AA:BB:CC:DD:EE:FF", identity.address)
        assertEquals("Buds", identity.productName)
        assertTrue(identity.isCommunicationCapable)
    }

    @Test
    public fun emptyAddressFallsBackToProductNameAndType() {
        val identity = AudioDeviceIdentity.from(
            fakeDevice(AudioDeviceInfo.TYPE_WIRED_HEADSET, "", "Wired Mic"),
        )
        assertEquals("WIRED_HEADSET:Wired Mic#${AudioDeviceInfo.TYPE_WIRED_HEADSET}", identity.stableId)
        assertNull(identity.address)
    }

    @Test
    public fun nullAddressFallsBackToProductNameAndType() {
        val identity = AudioDeviceIdentity.from(
            fakeDevice(AudioDeviceInfo.TYPE_USB_HEADSET, null, "USB Mic"),
        )
        assertEquals("USB_HEADSET:USB Mic#${AudioDeviceInfo.TYPE_USB_HEADSET}", identity.stableId)
        assertNull(identity.address)
    }

    @Test
    public fun blankProductNameFallsBackToKindName() {
        val identity = AudioDeviceIdentity.from(
            fakeDevice(AudioDeviceInfo.TYPE_BUILTIN_MIC, null, "   "),
        )
        assertEquals("BUILTIN_MIC", identity.productName)
        assertEquals("BUILTIN_MIC:BUILTIN_MIC#${AudioDeviceInfo.TYPE_BUILTIN_MIC}", identity.stableId)
    }

    @Test
    public fun builtInMicIsCommunicationCapableSource() {
        val identity = AudioDeviceIdentity.from(
            fakeDevice(AudioDeviceInfo.TYPE_BUILTIN_MIC, "", "Phone mic"),
        )
        assertEquals(AudioDeviceKind.BUILTIN_MIC, identity.kind)
        assertTrue(identity.isSource)
        assertTrue(identity.isCommunicationCapable)
    }

    @Test
    public fun a2dpIsNeverCommunicationCapableEvenWhenForced() {
        val a2dp = fakeDevice(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            "11:22:33:44:55:66",
            "Speaker",
            isSource = false,
            isSink = true,
        )
        assertFalse(AudioDeviceIdentity.from(a2dp).isCommunicationCapable)
        assertFalse(AudioDeviceIdentity.from(a2dp, forceCommunicationCapable = true).isCommunicationCapable)
    }

    @Test
    public fun sinkOnlyScoNeedsForceToBeCommunicationCapable() {
        val sink = fakeDevice(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            "AA",
            "Buds",
            isSource = false,
            isSink = true,
        )
        assertFalse(AudioDeviceIdentity.from(sink).isCommunicationCapable)
        assertTrue(AudioDeviceIdentity.from(sink, forceCommunicationCapable = true).isCommunicationCapable)
    }
}
