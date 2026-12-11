package com.robustbluetoothheadsetvoicenotes.router

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * High-level reusable facade for device discovery and verified communication
 * route requests. Recorder integrations supply their actual routed-device ID
 * to [routeStatus] because only the recorder can prove its capture route.
 */
public class BluetoothAudioRouter public constructor(
    context: Context,
    handler: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    public fun interface Listener {
        public fun onRouterChanged(snapshot: Snapshot): Unit
    }

    public data class Snapshot(
        public val devices: AudioDeviceRegistry.Snapshot,
        public val communicationDevice: AudioDeviceIdentity?,
    )

    public sealed interface SelectionResult {
        public data class Confirmed(public val device: AudioDeviceIdentity) : SelectionResult
        public data object BuiltInMic : SelectionResult
        public data object PermissionDenied : SelectionResult
        public data object DeviceUnavailable : SelectionResult
        public data object RequestRejected : SelectionResult
        public data object Timeout : SelectionResult
    }

    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val registry: AudioDeviceRegistry = AudioDeviceRegistry(audioManager, handler)
    private val routeController: CommunicationRouteController =
        CommunicationRouteController(audioManager, handler)
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val lifecycleLock = Any()
    @Volatile private var started: Boolean = false

    private val deviceListener = AudioDeviceRegistry.Listener { publish() }

    init {
        routeController.onRouteChanged = { publish() }
    }

    public fun start(listener: Listener? = null): Unit {
        listener?.let(listeners::addIfAbsent)
        val firstStart = synchronized(lifecycleLock) {
            val first = !started
            started = true
            first
        }
        if (firstStart) {
            registry.register(deviceListener)
        } else {
            listener?.onRouterChanged(snapshot())
        }
    }

    public fun addListener(listener: Listener): Unit {
        listeners.addIfAbsent(listener)
        listener.onRouterChanged(snapshot())
    }

    public fun removeListener(listener: Listener): Unit {
        listeners.remove(listener)
    }

    public fun snapshot(): Snapshot = Snapshot(
        registry.snapshot(),
        routeController.confirmedCommunicationDevice,
    )

    public suspend fun select(
        stableId: String?,
        audioMode: CaptureAudioMode = CaptureAudioMode.IN_COMMUNICATION,
        timeoutMs: Long = CommunicationRouteController.DEFAULT_TIMEOUT_MS,
    ): SelectionResult {
        if (RouterPermissions.requiresBluetoothPermission(stableId) &&
            !RouterPermissions.hasBluetoothConnect(appContext)
        ) return SelectionResult.PermissionDenied

        val target = stableId?.let(registry::resolveCommunication)
        if (stableId != null && target == null) return SelectionResult.DeviceUnavailable
        return when (val result = routeController.requestRoute(target, audioMode, timeoutMs)) {
            is CommunicationRouteController.Result.Confirmed ->
                SelectionResult.Confirmed(result.device)
            CommunicationRouteController.Result.BuiltInMic -> SelectionResult.BuiltInMic
            CommunicationRouteController.Result.DeviceUnavailable -> SelectionResult.DeviceUnavailable
            CommunicationRouteController.Result.RequestRejected -> SelectionResult.RequestRejected
            CommunicationRouteController.Result.Timeout -> SelectionResult.Timeout
        }
    }

    /**
     * Preferred capture device for [stableId]. The built-in mic is returned only
     * for a null id (explicit phone-mic session); a non-null id that is not
     * currently an input yields null and callers must fail fast instead of
     * silently preferring the phone mic.
     */
    public fun resolvePreferredInput(stableId: String?): AudioDeviceInfo? =
        if (stableId == null) registry.resolveBuiltInMic() else registry.resolveInput(stableId)

    public fun isCommunicationConfirmedOn(stableId: String?): Boolean =
        routeController.isConfirmedOn(stableId)

    public fun routeStatus(
        requestedStableId: String?,
        recorderRoutedStableId: String?,
        awaitingCommunicationConfirmation: Boolean = false,
    ): RouteStatus = RouteStatus(
        requestedStableId,
        routeController.confirmedCommunicationDevice?.stableId,
        recorderRoutedStableId,
        awaitingCommunicationConfirmation,
    )

    public fun clear(): Unit {
        routeController.clear()
        routeController.onRouteChanged = { publish() }
        publish()
    }

    override fun close() {
        synchronized(lifecycleLock) { started = false }
        listeners.clear()
        registry.close()
        routeController.close()
    }

    private fun publish() {
        val current = snapshot()
        listeners.forEach { it.onRouterChanged(current) }
    }
}
