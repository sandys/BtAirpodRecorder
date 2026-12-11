package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo

/** Public device categories relevant to Android communication capture. */
public enum class AudioDeviceKind {
    BUILTIN_MIC,
    WIRED_HEADSET,
    WIRED_HEADPHONES,
    USB_HEADSET,
    USB_DEVICE,
    BLUETOOTH_SCO,
    BLUETOOTH_A2DP,
    BLE_HEADSET,
    TELEPHONY,
    UNKNOWN;

    public companion object {
        public fun fromAndroidType(type: Int): AudioDeviceKind = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> BUILTIN_MIC
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> WIRED_HEADSET
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> WIRED_HEADPHONES
            AudioDeviceInfo.TYPE_USB_HEADSET -> USB_HEADSET
            AudioDeviceInfo.TYPE_USB_DEVICE -> USB_DEVICE
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> BLUETOOTH_SCO
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> BLUETOOTH_A2DP
            AudioDeviceInfo.TYPE_BLE_HEADSET -> BLE_HEADSET
            AudioDeviceInfo.TYPE_TELEPHONY -> TELEPHONY
            else -> UNKNOWN
        }
    }
}

/** AudioManager mode used while requesting a communication route. */
public enum class CaptureAudioMode {
    NORMAL,
    IN_COMMUNICATION,
}

/**
 * Address-backed identity carried from UI selection through route verification.
 * [androidDeviceId] is diagnostic only and may change after reconnection.
 */
public data class AudioDeviceIdentity(
    public val stableId: String,
    public val androidDeviceId: Int,
    public val productName: String,
    public val kind: AudioDeviceKind,
    public val isSource: Boolean,
    public val isSink: Boolean,
    public val address: String?,
    public val sampleRates: List<Int>,
    public val channelCounts: List<Int>,
    public val isCommunicationCapable: Boolean,
) {
    public companion object {
        public fun from(
            info: AudioDeviceInfo,
            forceCommunicationCapable: Boolean = false,
        ): AudioDeviceIdentity {
            val kind = AudioDeviceKind.fromAndroidType(info.type)
            val address = runCatching { info.address }
                .getOrNull()
                ?.takeIf(String::isNotEmpty)
            val productName = info.productName?.toString()?.trim().orEmpty()
                .ifEmpty { kind.name }
            val supportedCommunicationKind = when (kind) {
                AudioDeviceKind.BLUETOOTH_SCO,
                AudioDeviceKind.BLE_HEADSET,
                AudioDeviceKind.USB_HEADSET,
                AudioDeviceKind.WIRED_HEADSET,
                AudioDeviceKind.BUILTIN_MIC,
                -> true
                else -> false
            }
            return AudioDeviceIdentity(
                stableId = "${kind.name}:${address ?: "$productName#${info.type}"}",
                androidDeviceId = info.id,
                productName = productName,
                kind = kind,
                isSource = info.isSource,
                isSink = info.isSink,
                address = address,
                sampleRates = info.sampleRates.toList(),
                channelCounts = info.channelCounts.toList(),
                isCommunicationCapable = supportedCommunicationKind &&
                    (info.isSource || forceCommunicationCapable),
            )
        }
    }
}

/** Independent requested, communication, and recorder-route truth. */
public data class RouteStatus(
    public val requestedStableId: String? = null,
    public val communicationStableId: String? = null,
    public val recorderRoutedStableId: String? = null,
    public val awaitingCommunicationConfirmation: Boolean = false,
) {
    public val verifiedOnRequestedDevice: Boolean
        get() = if (requestedStableId == null) {
            recorderRoutedStableId?.startsWith("BUILTIN_MIC:") == true
        } else {
            requestedStableId == communicationStableId &&
                requestedStableId == recorderRoutedStableId
        }
}
