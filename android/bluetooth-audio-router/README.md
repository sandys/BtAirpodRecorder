# Bluetooth Audio Router

Reusable Android Kotlin library for selecting and verifying communication audio routes on Android 12+ (API 31+). It uses public Android APIs only.

## What it provides

- Separate input, output, and communication-device registries.
- Stable address-backed device identities and advertised rate/channel capabilities.
- Explicit A2DP exclusion from input selection.
- `AudioManager.setCommunicationDevice()` requests with asynchronous `OnCommunicationDeviceChangedListener` confirmation and timeout.
- Audio-mode restoration and communication-route cleanup.
- Feature-scoped `BLUETOOTH_CONNECT` policy; no Bluetooth scanning.
- Three-stage `RouteStatus` verification for requested, communication, and recorder-routed identities.
- Pure route-loss (immediate on wrong device / lost communication route, debounced only when unproven) and exact-same-device resume policy.
- High-level `BluetoothAudioRouter` facade plus lower-level registry/controller APIs.

The library deliberately does **not** own a recorder. The consuming recorder must call its own `getRoutedDevice()` and pass that stable ID to `routeStatus()`. A communication-route request alone is not capture proof.

## Gradle dependency

Published coordinates default to:

```kotlin
dependencies {
    implementation("com.robustbluetoothheadsetvoicenotes:bluetooth-audio-router:0.1.0")
}
```

Override coordinates while publishing with Gradle properties:

```properties
ROUTER_GROUP=io.github.yourname
ROUTER_VERSION=1.0.0
```

For this source tree, the app uses:

```groovy
implementation(project(":bluetooth-audio-router"))
```

## Permissions

The AAR manifest contributes:

```xml
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
```

The host requests `BLUETOOTH_CONNECT` at runtime only when
`RouterPermissions.requiresBluetoothPermission(stableId)` is true. The library never requests `BLUETOOTH_SCAN` and never discovers or pairs devices.

Microphone and foreground-service permissions belong to the recorder application, not this routing library.

## High-level usage

```kotlin
val router = BluetoothAudioRouter(context)

val listener = BluetoothAudioRouter.Listener { snapshot ->
    snapshot.devices.communication.forEach { device ->
        println("${device.productName}: ${device.stableId}")
    }
}
router.start(listener)

val selectedId = router.snapshot().devices.communication
    .firstOrNull { it.kind == AudioDeviceKind.BLUETOOTH_SCO }
    ?.stableId

when (val result = router.select(selectedId, CaptureAudioMode.IN_COMMUNICATION)) {
    is BluetoothAudioRouter.SelectionResult.Confirmed -> {
        val preferredInput = router.resolvePreferredInput(selectedId)
        recorder.setPreferredDevice(preferredInput)
        recorder.start()

        val actualId = recorder.routedDevice?.let { AudioDeviceIdentity.from(it).stableId }
        val status = router.routeStatus(selectedId, actualId)
        check(status.verifiedOnRequestedDevice) { "Recorder did not use selected input" }
    }
    BluetoothAudioRouter.SelectionResult.BuiltInMic -> Unit
    else -> error("Route was not confirmed: $result")
}

// Session end or every failure path:
router.clear()
router.close()
```

For explicit phone-mic capture, call `select(null)`, prefer the built-in input returned by `resolvePreferredInput(null)` (`resolvePreferredInput` returns the built-in mic only for a null id; a non-null id that is not a current input returns null, so fail fast instead of recording from the phone mic), and require the recorder-routed identity to start with `BUILTIN_MIC:`.

## Route loss

`RouteLossDetector.evaluate(nowMs, requestedStableId, communicationConfirmedOnRequested, recorderRoutedStableId)` returns an explicit `RouteLossDecision`; call it on **every** device, communication, and recorder routing callback, for selected-device **and** built-in-mic (`requestedStableId == null`) sessions.

| Situation | Decision |
| --- | --- |
| Recorder routed to a known identity that is not the expected route (selected: the requested stable id; built-in session: any `BUILTIN_MIC:` id) | `PauseNow` — no debounce; wrong-device audio is already being captured (e.g. SCO dropped and AudioFlinger re-patched the live input to the phone mic within ~250 ms) |
| Selected session whose communication route is not confirmed on the requested device (recorder route matches or is unknown) | `PauseNow` — no debounce; the SCO/communication state drops ~250 ms before the recorder is re-patched, so this is the earliest reliable evidence |
| Recorder route unknown (`null`) and no wrong-device evidence (selected session with communication confirmed, or built-in session) | `Pending(untilMs)` for `DEFAULT_DEBOUNCE_MS` (1500 ms), then `PauseNow` |
| Both good | `KeepRecording`; pending window is reset |

```kotlin
when (val d = detector.evaluate(SystemClock.elapsedRealtime(), requested, commOk, recorderId)) {
    RouteLossDecision.KeepRecording -> Unit
    RouteLossDecision.PauseNow -> recorder.pause()
    is RouteLossDecision.Pending -> recheckAt(d.untilMs) // re-call evaluate() then
}
```

Also call `evaluate` once right after recording starts or resumes, since callbacks that arrived earlier were likely ignored. Resume only when `canResumeSameDevice` returns true (unchanged semantics: device available, communication confirmed, recorder routed to the same id). Recorders whose routed device is unobservable while paused (a stopped `AudioRecord`) should instead confirm communication, resume, and verify the recorder route after resuming, pausing again on failure. `shouldPauseOnLoss` remains as a Boolean wrapper (`evaluate(...) == PauseNow`); note it now also evaluates built-in sessions (`requestedStableId == null`), which it previously ignored.

Residual window: the platform routing callback is delivered after the re-patch, so some wrong-device audio can be captured before `PauseNow` is acted on. Recorders that expose raw PCM (e.g. `AudioRecord`) can drop samples from the callback until the route is re-verified; `MediaRecorder` cannot.

## Publishing

From `android/`, with JDK 17 and Android SDK 35 available:

```sh
export GRADLE_USER_HOME="$PWD/../.cache/gradle"
./gradlew :bluetooth-audio-router:testDebugUnitTest
./gradlew :bluetooth-audio-router:assembleRelease
./gradlew :bluetooth-audio-router:publishReleasePublicationToLocalProjectRepository
```

The Maven repository is written under `bluetooth-audio-router/build/repo`. A source JAR is included. `publishToMavenLocal` is also available if explicitly desired, but this project uses the project-local repository to avoid writing under `$HOME`.

## Limitations

- Android chooses the actual Bluetooth codec and headset DSP/ANC behavior.
- Device addresses may be unavailable if permission/OEM policy hides them; the fallback identity uses product name and type and is less collision-resistant.
- Physical recorder route verification remains mandatory; this library refuses to equate route-request acceptance with capture success.
- Hardware validation should cover OEM route timing and disconnect/reconnect behavior.

License: MIT. See [LICENSE](LICENSE).
