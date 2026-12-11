package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Mockito-backed [AudioDeviceInfo]; every field read by [AudioDeviceIdentity.from] is stubbed. */
internal fun fakeDevice(
    type: Int,
    address: String?,
    productName: String? = "Test Device",
    isSource: Boolean = true,
    isSink: Boolean = false,
    id: Int = 1,
): AudioDeviceInfo {
    val info = mock<AudioDeviceInfo>()
    whenever(info.type).thenReturn(type)
    whenever(info.address).thenReturn(address)
    whenever(info.productName).thenReturn(productName)
    whenever(info.isSource).thenReturn(isSource)
    whenever(info.isSink).thenReturn(isSink)
    whenever(info.id).thenReturn(id)
    whenever(info.sampleRates).thenReturn(intArrayOf(16_000))
    whenever(info.channelCounts).thenReturn(intArrayOf(1))
    return info
}
