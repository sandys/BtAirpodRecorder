package com.robustbluetoothheadsetvoicenotes.router

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** Permission-tolerant live registry of Android audio devices. */
public class AudioDeviceRegistry public constructor(
    private val audioManager: AudioManager,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    public fun interface Listener {
        public fun onDevicesChanged(snapshot: Snapshot): Unit
    }

    public data class Snapshot(
        public val inputs: List<AudioDeviceIdentity>,
        public val outputs: List<AudioDeviceIdentity>,
        public val communication: List<AudioDeviceIdentity>,
    )

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val registrationLock = Any()
    private var registered: Boolean = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            notifyChanged()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            notifyChanged()
        }
    }

    public fun register(listener: Listener): Unit {
        synchronized(registrationLock) {
            listeners.addIfAbsent(listener)
            if (!registered) {
                audioManager.registerAudioDeviceCallback(callback, handler)
                registered = true
            }
        }
        listener.onDevicesChanged(snapshot())
    }

    public fun unregister(listener: Listener): Unit {
        synchronized(registrationLock) {
            listeners.remove(listener)
            if (listeners.isEmpty()) unregisterPlatformCallback()
        }
    }

    public fun inputDevices(): List<AudioDeviceIdentity> = identities(
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }
            .getOrDefault(emptyList()),
        false,
    )

    /** Includes A2DP for diagnostics; output devices are never input candidates. */
    public fun outputDevices(): List<AudioDeviceIdentity> = identities(
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
            .getOrDefault(emptyList()),
        false,
    )

    public fun communicationDevices(): List<AudioDeviceIdentity> = identities(
        rawCommunicationDevices(),
        true,
    ).filter(AudioDeviceIdentity::isCommunicationCapable)

    public fun resolveInput(stableId: String): AudioDeviceInfo? =
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) }
            .getOrNull()
            ?.firstOrNull { safeIdentity(it, false)?.stableId == stableId }

    public fun resolveBuiltInMic(): AudioDeviceInfo? =
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) }
            .getOrNull()
            ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC && it.isSource }

    public fun resolveCommunication(stableId: String): AudioDeviceInfo? =
        rawCommunicationDevices()
            .firstOrNull { safeIdentity(it, true)?.stableId == stableId }

    public fun snapshot(): Snapshot = Snapshot(
        inputDevices(),
        outputDevices(),
        communicationDevices(),
    )

    override fun close() {
        synchronized(registrationLock) {
            listeners.clear()
            unregisterPlatformCallback()
        }
    }

    private fun rawCommunicationDevices(): List<AudioDeviceInfo> =
        runCatching { audioManager.availableCommunicationDevices.toList() }
            .getOrDefault(emptyList())

    private fun identities(
        devices: List<AudioDeviceInfo>,
        forceCommunication: Boolean,
    ): List<AudioDeviceIdentity> = devices.mapNotNull {
        safeIdentity(it, forceCommunication)
    }.distinctBy(AudioDeviceIdentity::stableId)

    private fun safeIdentity(
        info: AudioDeviceInfo,
        forceCommunication: Boolean,
    ): AudioDeviceIdentity? = runCatching {
        AudioDeviceIdentity.from(info, forceCommunication)
    }.getOrNull()

    private fun notifyChanged() {
        val current = snapshot()
        listeners.forEach { it.onDevicesChanged(current) }
    }

    /** Caller must hold [registrationLock]. */
    private fun unregisterPlatformCallback() {
        if (registered) {
            registered = false
            runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
        }
    }

    public companion object {
        public fun create(context: Context): AudioDeviceRegistry = AudioDeviceRegistry(
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
        )
    }
}
