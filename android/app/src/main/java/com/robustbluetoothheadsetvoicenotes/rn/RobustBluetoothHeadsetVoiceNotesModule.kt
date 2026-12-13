package com.robustbluetoothheadsetvoicenotes.rn

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceRegistry
import com.robustbluetoothheadsetvoicenotes.recorder.diagnostics.DiagnosticsProvider
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvent
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEventHub
import com.robustbluetoothheadsetvoicenotes.recorder.events.RecorderEvents
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioMode
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioSource
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderConfig
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.permission.ScopedPermissions
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderForegroundService
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderSessionOwner
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Thin RN bridge; the service-shared Kotlin coordinator is authoritative. */
class RobustBluetoothHeadsetVoiceNotesModule(
    private val reactContext: ReactApplicationContext,
) : ReactContextBaseJavaModule(reactContext) {
    private val audioManager = reactContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val registry = AudioDeviceRegistry(audioManager)
    private val coordinator = RecorderSessionOwner.get(reactContext)

    /** Kept in a field so [invalidate] can remove it (the coordinator outlives this module). */
    private val stateListener = RecorderCoordinator.StateListener { state ->
        emit("RobustBluetoothHeadsetVoiceNotes:stateChanged", RnMappers.stateToMap(state))
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: MediaPlayer? = null
    private var playingPath: String? = null
    /** Duration per "path|mtime|size" (-1 = unknown) so refreshes do not re-open every file. */
    private val durationCache = ConcurrentHashMap<String, Long>()
    private val eventHub = RecorderEventHub.get(reactContext)
    private val eventListener: (RecorderEvent) -> Unit = { event ->
        emit(EVENT_LOGGED, RnMappers.eventToMap(event))
    }
    private val devicesListener = AudioDeviceRegistry.Listener { snapshot ->
        emit(
            "RobustBluetoothHeadsetVoiceNotes:devicesChanged",
            RnMappers.devicesToArray(snapshot.communication),
        )
    }

    init {
        coordinator.addListener(stateListener)
        eventHub.log.addListener(eventListener)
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

    /** Newest-first recorder event log (decision 29). Runs on the native-modules thread, never main. */
    @ReactMethod fun getEventLog(limit: Int, promise: Promise) {
        runCatching {
            eventHub.awaitLoaded(HISTORY_WAIT_MS)
            RnMappers.eventsToArray(eventHub.log.latest(limit))
        }.onSuccess(promise::resolve)
            .onFailure { promise.reject("EVENT_LOG_FAILED", it) }
    }

    @ReactMethod fun clearEventLog(promise: Promise) {
        runCatching { eventHub.clear() }
            .onSuccess { promise.resolve(null) }
            .onFailure { promise.reject("EVENT_LOG_FAILED", it) }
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
        // A malformed map must settle the promise, not escape the bridge thread.
        val config = runCatching { buildConfig(configMap) }.getOrElse {
            promise.reject("INVALID_CONFIG", it)
            return
        }
        val canStartForeground = ScopedPermissions.hasRecordAudio(reactContext)
        if (canStartForeground) {
            runCatching { RecorderForegroundService.start(reactContext) }
                .onFailure {
                    coordinator.events.error(
                        "FOREGROUND_SERVICE_FAILED",
                        it.message ?: it.javaClass.simpleName,
                        RecorderEvents.EventContext(),
                        endsSession = true,
                    )
                    promise.reject("FOREGROUND_SERVICE_FAILED", it)
                    return
                }
        }
        scope.launch {
            try {
                val state = coordinator.start(config)
                if (state.phase == RecorderStatePhase.ERROR) {
                    runCatching { RecorderForegroundService.stop(reactContext) }
                }
                promise.resolve(RnMappers.stateToMap(state))
            } catch (e: CancellationException) {
                // Module invalidated: the coordinator finishes the start on its own
                // scope and the service stays; do not stop the service here.
                throw e
            } catch (t: Throwable) {
                runCatching { RecorderForegroundService.stop(reactContext) }
                coordinator.events.error(
                    "START_FAILED",
                    t.message ?: t.javaClass.simpleName,
                    RecorderEvents.EventContext(),
                    endsSession = true,
                )
                promise.reject("START_FAILED", t)
            }
        }
    }

    private fun buildConfig(configMap: ReadableMap): RecorderConfig {
        val parsed = RnMappers.configFromMap(configMap)
        return RecorderConfig(
            engine = enumStrict<RecorderEngine>(parsed.engine, "engine"),
            selectedStableId = parsed.selectedStableId,
            bitRate = parsed.bitRate,
            sampleRate = parsed.sampleRate,
            channelCount = parsed.channelCount,
            audioSource = enumStrict<CaptureAudioSource>(parsed.audioSource, "audioSource"),
            audioMode = enumStrict<CaptureAudioMode>(parsed.audioMode, "audioMode"),
            enableNoiseSuppressor = parsed.enableNoiseSuppressor,
            enableAcousticEchoCanceler = parsed.enableAcousticEchoCanceler,
            enableAutomaticGainControl = parsed.enableAutomaticGainControl,
            allowSameDeviceResume = parsed.allowSameDeviceResume,
        )
    }

    @ReactMethod fun pauseRecording(promise: Promise) = launchState(promise, "PAUSE_FAILED") {
        coordinator.pause()
    }

    @ReactMethod fun resumeRecording(promise: Promise) = launchState(promise, "RESUME_FAILED") {
        coordinator.resume()
    }

    /** D1: re-route a live session to [stableId] (null = phone mic); see RecorderRoutePolicy. */
    @ReactMethod fun switchInput(stableId: String?, origin: String?, promise: Promise) =
        launchState(promise, "SWITCH_FAILED") {
            coordinator.switchInput(stableId, origin ?: RecorderCoordinator.ORIGIN_UNKNOWN)
        }

    @ReactMethod fun stopRecording(promise: Promise) {
        scope.launch {
            try {
                val state = coordinator.stop()
                runCatching { RecorderForegroundService.stop(reactContext) }
                promise.resolve(RnMappers.stateToMap(state))
            } catch (e: CancellationException) {
                throw e // coordinator.stop() still runs to completion on its own scope
            } catch (t: Throwable) {
                promise.reject("STOP_FAILED", t)
            }
        }
    }

    @ReactMethod fun listRecordings(promise: Promise) {
        runCatching {
            val outputDir = reactContext.getExternalFilesDir(null) ?: reactContext.filesDir
            val files = outputDir.listFiles { file ->
                file.isFile && file.extension.equals("m4a", ignoreCase = true)
            }.orEmpty().sortedByDescending { it.lastModified() }
            val live = coordinator.state
            val writingPath = live.outputFilePath.takeIf {
                live.phase != RecorderStatePhase.IDLE && live.phase != RecorderStatePhase.ERROR
            }
            Arguments.createArray().apply {
                files.forEach { file ->
                    val durationMs = if (file.absolutePath == writingPath) null else durationMs(file)
                    pushMap(Arguments.createMap().apply {
                        putString("name", file.name)
                        putString("path", file.absolutePath)
                        putDouble("sizeBytes", file.length().toDouble())
                        putDouble("modifiedAtMs", file.lastModified().toDouble())
                        if (durationMs != null) {
                            putDouble("durationMs", durationMs.toDouble())
                        }
                    })
                }
            }
        }.onSuccess(promise::resolve)
            .onFailure { promise.reject("LIST_RECORDINGS_FAILED", it) }
    }

    /** Cheap duration lookup; null when the file cannot be read (e.g. still being written). */
    private fun durationMs(file: File): Long? {
        if (durationCache.size > MAX_DURATION_CACHE) {
            durationCache.clear()
        }
        val key = "${file.absolutePath}|${file.lastModified()}|${file.length()}"
        val cached = durationCache.getOrPut(key) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull() ?: -1L
        }
        return if (cached > 0L) cached else null
    }

    @ReactMethod fun playRecording(path: String, promise: Promise) {
        runCatching {
            val file = validatedRecording(path)
            stopPlayer()
            val mediaPlayer = MediaPlayer()
            // Assigned before prepare(): any failure below releases it via stopPlayer().
            player = mediaPlayer
            try {
                mediaPlayer.setDataSource(file.absolutePath)
                mediaPlayer.setOnCompletionListener {
                    stopPlayer()
                    emit(PLAYBACK_ENDED, null)
                }
                mediaPlayer.prepare()
                mediaPlayer.start()
                playingPath = file.absolutePath
            } catch (t: Throwable) {
                stopPlayer()
                throw t
            }
        }.onSuccess { promise.resolve(null) }
            .onFailure { promise.reject("PLAYBACK_FAILED", it) }
    }

    @ReactMethod fun stopPlayback(promise: Promise) {
        stopPlayer()
        promise.resolve(null)
    }

    /** Deletes one finished recording; refuses the file the active session is writing. */
    @ReactMethod fun deleteRecording(path: String, promise: Promise) {
        runCatching {
            val file = validatedRecording(path)
            val live = coordinator.state
            val sessionActive = live.phase != RecorderStatePhase.IDLE && live.phase != RecorderStatePhase.ERROR
            val writing = live.outputFilePath?.let { File(it).canonicalFile }
            require(!(sessionActive && writing == file)) { "Recording is still in progress" }
            if (playingPath == file.absolutePath) {
                stopPlayer()
            }
            check(file.delete()) { "Could not delete the recording" }
        }.onSuccess { promise.resolve(null) }
            .onFailure { promise.reject("DELETE_FAILED", it) }
    }

    /** The app settings as one JSON string (SharedPreferences), or null when never saved. */
    @ReactMethod fun getSettings(promise: Promise) {
        runCatching { settingsPrefs().getString(SETTINGS_KEY, null) }
            .onSuccess { promise.resolve(it) }
            .onFailure { promise.reject("SETTINGS_FAILED", it) }
    }

    /** Stores the settings JSON string; malformed JSON is rejected so it cannot replace good settings. */
    @ReactMethod fun setSettings(json: String, promise: Promise) {
        runCatching {
            JSONObject(json)
            check(settingsPrefs().edit().putString(SETTINGS_KEY, json).commit()) { "Could not write settings" }
        }.onSuccess { promise.resolve(null) }
            .onFailure { promise.reject("SETTINGS_FAILED", it) }
    }

    private fun settingsPrefs() = reactContext.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)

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
        playingPath = null
    }

    private fun launchState(
        promise: Promise,
        code: String,
        block: suspend () -> com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState,
    ) {
        scope.launch {
            try {
                promise.resolve(RnMappers.stateToMap(block()))
            } catch (e: CancellationException) {
                throw e // the coordinator operation itself keeps running
            } catch (t: Throwable) {
                promise.reject(code, t)
            }
        }
    }

    /** Missing keys already get defaults in RnMappers; an unknown value is a caller bug -> INVALID_CONFIG. */
    private inline fun <reified T : Enum<T>> enumStrict(value: String, field: String): T =
        enumValues<T>().firstOrNull { it.name == value }
            ?: throw IllegalArgumentException(
                "Unknown $field '$value'; expected one of ${enumValues<T>().joinToString { it.name }}",
            )

    override fun invalidate() {
        coordinator.removeListener(stateListener)
        eventHub.log.removeListener(eventListener)
        registry.close() // drops our listener and unregisters the platform callback
        stopPlayer()
        scope.cancel()
        super.invalidate()
    }

    companion object {
        const val NAME = "RobustBluetoothHeadsetVoiceNotes"
        const val EVENT_LOGGED = "RobustBluetoothHeadsetVoiceNotes:eventLogged"
        const val PLAYBACK_ENDED = "RobustBluetoothHeadsetVoiceNotes:playbackEnded"
        private const val HISTORY_WAIT_MS = 1_500L
        private const val SETTINGS_PREFS = "voice_notes_settings"
        private const val SETTINGS_KEY = "settings_json"
        private const val MAX_DURATION_CACHE = 500
    }
}
