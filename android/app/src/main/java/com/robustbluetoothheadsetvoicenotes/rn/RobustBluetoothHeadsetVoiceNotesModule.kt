package com.robustbluetoothheadsetvoicenotes.rn

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceRegistry
import com.robustbluetoothheadsetvoicenotes.recorder.diagnostics.DiagnosticsProvider
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioMode
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioSource
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderConfig
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.permission.ScopedPermissions
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderForegroundService
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderSessionOwner
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/** Thin RN bridge; the service-shared Kotlin coordinator is authoritative. */
class RobustBluetoothHeadsetVoiceNotesModule(
    private val reactContext: ReactApplicationContext,
) : ReactContextBaseJavaModule(reactContext) {
    private val audioManager = reactContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val registry = AudioDeviceRegistry(audioManager)
    private val coordinator = RecorderSessionOwner.get(reactContext).also { owner ->
        owner.addListener { state -> emit("RobustBluetoothHeadsetVoiceNotes:stateChanged", RnMappers.stateToMap(state)) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: MediaPlayer? = null
    private val devicesListener = AudioDeviceRegistry.Listener { snapshot ->
        emit(
            "RobustBluetoothHeadsetVoiceNotes:devicesChanged",
            RnMappers.devicesToArray(snapshot.communication),
        )
    }

    init {
        registry.register(devicesListener)
    }

    override fun getName(): String = NAME

    private fun emit(event: String, payload: Any?) {
        if (reactContext.hasActiveReactInstance()) {
            reactContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(event, payload)
        }
    }

    @ReactMethod fun addListener(eventName: String) = Unit
    @ReactMethod fun removeListeners(count: Int) = Unit

    /** PermissionsAndroid performs the actual explicit prompt on the JS side. */
    @ReactMethod fun requestPermissions(includeBluetooth: Boolean, promise: Promise) =
        getDiagnostics(promise)

    @ReactMethod fun getDiagnostics(promise: Promise) {
        runCatching {
            val enabled = coordinator.activeEffectFlags()
            val effectState = DiagnosticsProvider.EffectDiagnostics(
                false,
                false,
                false,
                enabled.first,
                enabled.second,
                enabled.third,
            )
            RnMappers.diagnosticsToMap(
                DiagnosticsProvider.snapshot(reactContext, audioManager, registry, effectState),
            )
        }.onSuccess(promise::resolve)
            .onFailure { promise.reject("DIAGNOSTICS_FAILED", it) }
    }

    @ReactMethod fun listInputDevices(promise: Promise) = resolveDevices(promise) {
        registry.inputDevices()
    }

    @ReactMethod fun listOutputDevices(promise: Promise) = resolveDevices(promise) {
        registry.outputDevices()
    }

    @ReactMethod fun listCommunicationDevices(promise: Promise) = resolveDevices(promise) {
        registry.communicationDevices()
    }

    private fun resolveDevices(
        promise: Promise,
        block: () -> List<com.robustbluetoothheadsetvoicenotes.recorder.model.AudioDeviceIdentity>,
    ) {
        runCatching { RnMappers.devicesToArray(block()) }
            .onSuccess(promise::resolve)
            .onFailure { promise.reject("LIST_DEVICES_FAILED", it) }
    }

    @ReactMethod fun getState(promise: Promise) {
        promise.resolve(RnMappers.stateToMap(coordinator.state))
    }

    @ReactMethod fun startRecording(configMap: ReadableMap, promise: Promise) {
        val parsed = RnMappers.configFromMap(configMap)
        val config = RecorderConfig(
            engine = enumOr(parsed.engine, RecorderEngine.MEDIA_RECORDER),
            selectedStableId = parsed.selectedStableId,
            bitRate = parsed.bitRate,
            sampleRate = parsed.sampleRate,
            channelCount = parsed.channelCount,
            audioSource = enumOr(parsed.audioSource, CaptureAudioSource.MIC),
            audioMode = enumOr(parsed.audioMode, CaptureAudioMode.IN_COMMUNICATION),
            enableNoiseSuppressor = parsed.enableNoiseSuppressor,
            enableAcousticEchoCanceler = parsed.enableAcousticEchoCanceler,
            enableAutomaticGainControl = parsed.enableAutomaticGainControl,
            allowSameDeviceResume = parsed.allowSameDeviceResume,
        )
        val canStartForeground = ScopedPermissions.hasRecordAudio(reactContext)
        if (canStartForeground) {
            runCatching { RecorderForegroundService.start(reactContext) }
                .onFailure {
                    promise.reject("FOREGROUND_SERVICE_FAILED", it)
                    return
                }
        }
        scope.launch {
            runCatching { coordinator.start(config) }
                .onSuccess { state ->
                    if (state.phase == RecorderStatePhase.ERROR) {
                        runCatching { RecorderForegroundService.stop(reactContext) }
                    }
                    promise.resolve(RnMappers.stateToMap(state))
                }
                .onFailure {
                    runCatching { RecorderForegroundService.stop(reactContext) }
                    promise.reject("START_FAILED", it)
                }
        }
    }

    @ReactMethod fun pauseRecording(promise: Promise) = launchState(promise, "PAUSE_FAILED") {
        coordinator.pause()
    }

    @ReactMethod fun resumeRecording(promise: Promise) = launchState(promise, "RESUME_FAILED") {
        coordinator.resume()
    }

    /** D1: re-route a live session to [stableId] (null = phone mic); see RecorderRoutePolicy. */
    @ReactMethod fun switchInput(stableId: String?, promise: Promise) =
        launchState(promise, "SWITCH_FAILED") { coordinator.switchInput(stableId) }

    @ReactMethod fun stopRecording(promise: Promise) {
        scope.launch {
            runCatching { coordinator.stop() }
                .onSuccess {
                    runCatching { RecorderForegroundService.stop(reactContext) }
                    promise.resolve(RnMappers.stateToMap(it))
                }
                .onFailure { promise.reject("STOP_FAILED", it) }
        }
    }

    @ReactMethod fun listRecordings(promise: Promise) {
        runCatching {
            val outputDir = reactContext.getExternalFilesDir(null) ?: reactContext.filesDir
            val files = outputDir.listFiles { file ->
                file.isFile && file.extension.equals("m4a", ignoreCase = true)
            }.orEmpty().sortedByDescending { it.lastModified() }
            Arguments.createArray().apply {
                files.forEach { file ->
                    pushMap(Arguments.createMap().apply {
                        putString("name", file.name)
                        putString("path", file.absolutePath)
                        putDouble("sizeBytes", file.length().toDouble())
                        putDouble("modifiedAtMs", file.lastModified().toDouble())
                    })
                }
            }
        }.onSuccess(promise::resolve)
            .onFailure { promise.reject("LIST_RECORDINGS_FAILED", it) }
    }

    @ReactMethod fun playRecording(path: String, promise: Promise) {
        runCatching {
            val file = validatedRecording(path)
            stopPlayer()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPlayer() }
                prepare()
                start()
            }
        }.onSuccess { promise.resolve(null) }
            .onFailure { promise.reject("PLAYBACK_FAILED", it) }
    }

    @ReactMethod fun stopPlayback(promise: Promise) {
        stopPlayer()
        promise.resolve(null)
    }

    private fun validatedRecording(path: String): File {
        val root = (reactContext.getExternalFilesDir(null) ?: reactContext.filesDir).canonicalFile
        val file = File(path).canonicalFile
        require(file.path.startsWith(root.path + File.separator)) { "Recording path is outside app storage" }
        require(file.isFile && file.extension.equals("m4a", true)) { "Recording does not exist" }
        return file
    }

    private fun stopPlayer() {
        player?.let { mediaPlayer ->
            runCatching { mediaPlayer.stop() }
            runCatching { mediaPlayer.release() }
        }
        player = null
    }

    private fun launchState(
        promise: Promise,
        code: String,
        block: suspend () -> com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState,
    ) {
        scope.launch {
            runCatching { block() }
                .onSuccess { promise.resolve(RnMappers.stateToMap(it)) }
                .onFailure { promise.reject(code, it) }
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(value: String, fallback: T): T =
        runCatching { enumValueOf<T>(value) }.getOrDefault(fallback)

    override fun invalidate() {
        registry.unregister(devicesListener)
        stopPlayer()
        scope.cancel()
        super.invalidate()
    }

    companion object { const val NAME = "RobustBluetoothHeadsetVoiceNotes" }
}
