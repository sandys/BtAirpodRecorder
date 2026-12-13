package com.robustbluetoothheadsetvoicenotes.debug

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioMode
import com.robustbluetoothheadsetvoicenotes.recorder.model.CaptureAudioSource
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderConfig
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderEngine
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderState
import com.robustbluetoothheadsetvoicenotes.recorder.model.RecorderStatePhase
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderForegroundService
import com.robustbluetoothheadsetvoicenotes.recorder.service.RecorderSessionOwner
import com.robustbluetoothheadsetvoicenotes.recorder.state.RecorderCoordinator
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceIdentity
import com.robustbluetoothheadsetvoicenotes.router.AudioDeviceKind
import com.robustbluetoothheadsetvoicenotes.router.BluetoothAudioRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Debug-only command executor for the on-device acceptance harness.
 *
 * Depends ONLY on: RecorderSessionOwner.get(), RecorderCoordinator.start/pause/resume/switchInput/stop/
 * addListener/state, RecorderForegroundService.start/stop (same order as the RN bridge), and a
 * *separate, passive* BluetoothAudioRouter instance for device snapshots (it never calls select()).
 *
 * `switch` takes `--es stable_id <id|none>` (none = built-in microphone); a missing extra is rejected
 * with err=MISSING_STABLE_ID, and a non-null errorCode on the returned state is reported as ok=false.
 * `start` checks RECORD_AUDIO first and reports err=PERMISSION_DENIED instead of crashing.
 *
 * Emitted lines (tag BtRecAcceptance):
 *   STATE   seq phase requested comm recorder verified awaiting engine elapsed_ms err up_ms
 *           comm_dev(AudioManager.communicationDevice kind) mode(AudioManager.mode)
 *   CMD     cid cmd ...params          (command accepted)
 *   RESULT  cid cmd ok phase err up_ms (command finished)
 *   DEVICE  list(comm|input|output) stable kind product android_id rates up_ms
 *   COMM    kind up_ms                 (AudioManager communication device changed)
 *   ROUTER  comm_n input_n output_n up_ms (passive router saw a device add/remove)
 * up_ms = SystemClock.elapsedRealtime() at emission. STATE lines are dispatched through the
 * coordinator's main-looper post, so their time is publish time + main-thread latency.
 */
object AcceptanceController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val seq = AtomicLong()
    private val lock = Any()
    private var installed = false
    private var router: BluetoothAudioRouter? = null
    private lateinit var audioManager: AudioManager

    private val stateListener = RecorderCoordinator.StateListener { state -> logState(state) }

    private fun up() = SystemClock.elapsedRealtime()

    private fun install(context: Context) = synchronized(lock) {
        if (installed) return@synchronized
        installed = true
        val app = context.applicationContext
        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        RecorderSessionOwner.get(app).addListener(stateListener)
        audioManager.addOnCommunicationDeviceChangedListener(
            ContextCompat.getMainExecutor(app),
        ) { device ->
            AcceptanceLog.line(
                "COMM",
                "kind" to device?.let { AudioDeviceKind.fromAndroidType(it.type) },
                "up_ms" to up(),
            )
        }
        router = BluetoothAudioRouter(app).also { r ->
            r.start(
                BluetoothAudioRouter.Listener { snap ->
                    AcceptanceLog.line(
                        "ROUTER",
                        "comm_n" to snap.devices.communication.size,
                        "input_n" to snap.devices.inputs.size,
                        "output_n" to snap.devices.outputs.size,
                        "up_ms" to up(),
                    )
                },
            )
        }
    }

    private fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "NORMAL"
        AudioManager.MODE_RINGTONE -> "RINGTONE"
        AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
        else -> "OTHER_$mode"
    }

    private fun logState(state: RecorderState) {
        val route = state.route
        val commKind = audioManager.communicationDevice
            ?.let { AudioDeviceKind.fromAndroidType(it.type) }
        AcceptanceLog.line(
            "STATE",
            "seq" to seq.incrementAndGet(),
            "phase" to state.phase,
            "requested" to route.requestedStableId,
            "comm" to route.communicationStableId,
            "recorder" to route.recorderRoutedStableId,
            "verified" to route.verifiedOnRequestedDevice,
            "awaiting" to route.awaitingCommunicationConfirmation,
            "engine" to state.engine,
            "elapsed_ms" to state.elapsedMs,
            "err" to state.errorCode,
            "up_ms" to up(),
            "comm_dev" to commKind,
            "mode" to modeName(audioManager.mode),
            // Output file name (no directory): lets S8 prove a switch kept one file.
            "file" to state.outputFilePath?.substringAfterLast('/'),
        )
    }

    private fun logDevices() {
        val snap = router?.snapshot() ?: return
        fun emit(list: String, devices: List<AudioDeviceIdentity>) = devices.forEach { d ->
            AcceptanceLog.line(
                "DEVICE",
                "list" to list,
                "stable" to d.stableId,
                "kind" to d.kind,
                "product" to d.productName,
                "android_id" to d.androidDeviceId,
                "rates" to d.sampleRates.joinToString(","),
                "up_ms" to up(),
            )
        }
        emit("comm", snap.devices.communication)
        emit("input", snap.devices.inputs)
        emit("output", snap.devices.outputs)
    }

    @Suppress("DEPRECATION")
    private fun Bundle.intOrNull(key: String): Int? = when (val v = get(key)) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    private inline fun <reified E : Enum<E>> Bundle.enumOr(key: String, fallback: E): E =
        getString(key)?.let { name -> enumValues<E>().firstOrNull { it.name == name.uppercase() } }
            ?: fallback

    fun handle(context: Context, extras: Bundle?, done: () -> Unit) {
        install(context)
        val app = context.applicationContext
        val cid = extras?.getString("cid") ?: "none"
        val cmd = extras?.getString("cmd")?.lowercase() ?: "none"
        AcceptanceLog.line("CMD", "cid" to cid, "cmd" to cmd, "up_ms" to up())
        scope.launch {
            val coordinator = RecorderSessionOwner.get(app)
            var ok = true
            var err: String? = null
            try {
                when (cmd) {
                    "start" -> {
                        val e = extras ?: Bundle()
                        val stable = e.getString("stable_id")
                            ?.takeUnless { it.isEmpty() || it.equals("none", true) }
                        val defaults = RecorderConfig(RecorderEngine.MEDIA_RECORDER, null)
                        val config = RecorderConfig(
                            engine = e.enumOr("engine", RecorderEngine.MEDIA_RECORDER),
                            selectedStableId = stable,
                            bitRate = e.intOrNull("bitrate") ?: defaults.bitRate,
                            sampleRate = e.intOrNull("sample_rate") ?: defaults.sampleRate,
                            channelCount = e.intOrNull("channels") ?: defaults.channelCount,
                            audioSource = e.enumOr("source", CaptureAudioSource.MIC),
                            audioMode = e.enumOr("audio_mode", CaptureAudioMode.IN_COMMUNICATION),
                        )
                        AcceptanceLog.line(
                            "CMD",
                            "cid" to cid,
                            "cmd" to "start_config",
                            "engine" to config.engine,
                            "stable" to config.selectedStableId,
                            "audio_mode" to config.audioMode,
                            "source" to config.audioSource,
                            "sample_rate" to config.sampleRate,
                            "channels" to config.channelCount,
                        )
                        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            // A microphone foreground service without RECORD_AUDIO would crash the app.
                            ok = false
                            err = "PERMISSION_DENIED"
                        } else {
                            // Same order as the RN bridge: foreground service first (app is visible now).
                            RecorderForegroundService.start(app)
                            val result = coordinator.start(config)
                            if (result.phase == RecorderStatePhase.ERROR) {
                                ok = false
                                err = result.errorCode
                                runCatching { RecorderForegroundService.stop(app) }
                            }
                        }
                    }
                    "switch" -> {
                        val raw = extras?.getString("stable_id")
                        if (raw == null) {
                            ok = false
                            err = "MISSING_STABLE_ID"
                        } else {
                            val target = raw.takeUnless { it.isEmpty() || it.equals("none", true) }
                            AcceptanceLog.line(
                                "CMD",
                                "cid" to cid,
                                "cmd" to "switch_target",
                                "stable" to target,
                                "up_ms" to up(),
                            )
                            val result = coordinator.switchInput(target)
                            if (result.errorCode != null) {
                                ok = false
                                err = result.errorCode
                            }
                        }
                    }
                    "pause" -> coordinator.pause()
                    "resume" -> coordinator.resume()
                    "stop" -> {
                        coordinator.stop()
                        runCatching { RecorderForegroundService.stop(app) }
                    }
                    "devices" -> logDevices()
                    "state" -> logState(coordinator.state)
                    "instruct" -> {
                        // Show the operator step in the app's persistent status notification
                        // (single notification for the tester). text=none clears it.
                        val raw = extras?.getString("text").orEmpty()
                        val text = raw.takeUnless { it.isEmpty() || it.equals("none", true) }
                        val shown = RecorderForegroundService.setOperatorInstruction(text)
                        if (text != null && !shown) {
                            ok = false
                            err = "NO_STATUS_NOTIFICATION"
                        }
                    }
                    "exit" -> Unit
                    else -> {
                        ok = false
                        err = "UNKNOWN_CMD"
                    }
                }
            } catch (t: Throwable) {
                ok = false
                err = t.javaClass.simpleName
            } finally {
                AcceptanceLog.line(
                    "RESULT",
                    "cid" to cid,
                    "cmd" to cmd,
                    "ok" to ok,
                    "phase" to coordinator.state.phase,
                    "err" to err,
                    "up_ms" to up(),
                )
                done()
            }
        }
    }
}
