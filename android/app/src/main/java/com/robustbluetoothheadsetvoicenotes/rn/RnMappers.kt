package com.robustbluetoothheadsetvoicenotes.rn

import com.robustbluetoothheadsetvoicenotes.recorder.diagnostics.DiagnosticsProvider
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvent
import com.robustbluetoothheadsetvoicenotes.recorder.model.AudioDeviceIdentity
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import java.util.Locale

/** Pure mapping between domain models and React Native bridge values. */
object RnMappers {
    fun deviceToMap(d: AudioDeviceIdentity): WritableMap = Arguments.createMap().apply {
        putString("stableId", d.stableId)
        putInt("androidDeviceId", d.androidDeviceId)
        putString("productName", d.productName)
        putString("kind", d.kind.name)
        putBoolean("isSource", d.isSource)
        putBoolean("isSink", d.isSink)
        putBoolean("isCommunicationCapable", d.isCommunicationCapable)
        putString("address", d.address)
        putArray("sampleRates", intArray(d.sampleRates))
        putArray("channelCounts", intArray(d.channelCounts))
    }

    private fun intArray(values: List<Int>): WritableArray = Arguments.createArray().apply {
        values.forEach { value -> pushInt(value) }
    }

    fun devicesToArray(list: List<AudioDeviceIdentity>): WritableArray =
        Arguments.createArray().apply { list.forEach { pushMap(deviceToMap(it)) } }

    fun stateToMap(s: RecorderState): WritableMap = Arguments.createMap().apply {
        putString("phase", s.phase.name)
        putString("engine", s.engine?.name)
        putMap("route", Arguments.createMap().apply {
            putString("requestedStableId", s.route.requestedStableId)
            putString("communicationStableId", s.route.communicationStableId)
            putString("recorderRoutedStableId", s.route.recorderRoutedStableId)
            putBoolean("verifiedOnRequestedDevice", s.route.verifiedOnRequestedDevice)
            putBoolean(
                "awaitingCommunicationConfirmation",
                s.route.awaitingCommunicationConfirmation,
            )
        })
        putString("outputFilePath", s.outputFilePath)
        putDouble("elapsedMs", s.elapsedMs.toDouble())
        putString("errorCode", s.errorCode)
        putString("errorMessage", s.errorMessage)
    }

    fun eventToMap(e: RecorderEvent): WritableMap = Arguments.createMap().apply {
        putString("id", e.id)
        putDouble("timeMs", e.timeMs.toDouble())
        putDouble("uptimeMs", e.uptimeMs.toDouble())
        putString("type", e.type.name)
        putString("severity", e.severity.name.lowercase(Locale.ROOT))
        putString("reason", e.reason)
        putString("message", e.message)
        putString("sessionId", e.sessionId)
        putString("phaseBefore", e.phaseBefore)
        putString("phaseAfter", e.phaseAfter)
        putString("requestedStableId", e.requestedStableId)
        putString("requestedName", e.requestedName)
        putString("communicationStableId", e.communicationStableId)
        putString("recorderRoutedStableId", e.recorderRoutedStableId)
        putString("deviceStableId", e.deviceStableId)
        putString("deviceName", e.deviceName)
        putString("deviceKind", e.deviceKind)
        putMap("extra", Arguments.createMap().apply {
            e.extra.forEach { (key, value) -> putString(key, value) }
        })
    }

    fun eventsToArray(events: List<RecorderEvent>): WritableArray =
        Arguments.createArray().apply { events.forEach { pushMap(eventToMap(it)) } }

    fun diagnosticsToMap(d: DiagnosticsProvider.Diagnostics): WritableMap =
        Arguments.createMap().apply {
            putString("audioMode", d.audioMode)
            putInt("activeRecordingConfigCount", d.activeRecordingConfigCount)
            putArray(
                "availableCommunicationDeviceIds",
                Arguments.createArray().apply {
                    d.availableCommunicationDeviceIds.forEach { id -> pushString(id) }
                },
            )
            putMap("effects", Arguments.createMap().apply {
                putBoolean("noiseSuppressorAvailable", d.effects.noiseSuppressorAvailable)
                putBoolean("acousticEchoCancelerAvailable", d.effects.acousticEchoCancelerAvailable)
                putBoolean("automaticGainControlAvailable", d.effects.automaticGainControlAvailable)
                putBoolean("noiseSuppressorEnabled", d.effects.noiseSuppressorEnabled)
                putBoolean("acousticEchoCancelerEnabled", d.effects.acousticEchoCancelerEnabled)
                putBoolean("automaticGainControlEnabled", d.effects.automaticGainControlEnabled)
            })
            putBoolean("bluetoothConnectPermissionGranted", d.bluetoothConnectPermissionGranted)
            putBoolean("recordAudioPermissionGranted", d.recordAudioPermissionGranted)
        }

    fun configFromMap(map: ReadableMap): ParsedConfig = ParsedConfig(
        engine = map.stringOr("engine", "MEDIA_RECORDER"),
        selectedStableId = if (map.hasKey("selectedStableId") && !map.isNull("selectedStableId")) {
            map.getString("selectedStableId")
        } else null,
        bitRate = map.intOr("bitRate", 128_000),
        sampleRate = map.intOr("sampleRate", 48_000),
        channelCount = map.intOr("channelCount", 1),
        audioSource = map.stringOr("audioSource", "MIC"),
        audioMode = map.stringOr("audioMode", "IN_COMMUNICATION"),
        enableNoiseSuppressor = map.boolOr("enableNoiseSuppressor", false),
        enableAcousticEchoCanceler = map.boolOr("enableAcousticEchoCanceler", false),
        enableAutomaticGainControl = map.boolOr("enableAutomaticGainControl", false),
        allowSameDeviceResume = map.boolOr("allowSameDeviceResume", true),
    )

    private fun ReadableMap.stringOr(key: String, fallback: String): String =
        if (hasKey(key) && !isNull(key)) getString(key) ?: fallback else fallback

    private fun ReadableMap.intOr(key: String, fallback: Int): Int =
        if (hasKey(key) && !isNull(key)) getInt(key) else fallback

    private fun ReadableMap.boolOr(key: String, fallback: Boolean): Boolean =
        if (hasKey(key) && !isNull(key)) getBoolean(key) else fallback

    data class ParsedConfig(
        val engine: String,
        val selectedStableId: String?,
        val bitRate: Int,
        val sampleRate: Int,
        val channelCount: Int,
        val audioSource: String,
        val audioMode: String,
        val enableNoiseSuppressor: Boolean,
        val enableAcousticEchoCanceler: Boolean,
        val enableAutomaticGainControl: Boolean,
        val allowSameDeviceResume: Boolean,
    )
}
