# Native implementation

Updated: 2026-10-19.

## Project

Robust-Bluetooth-Headset-VoiceNotes: pinned bare React Native 0.76.5 / React 18.3.1, Android-only, minSdk 31, compile/target 35. Reusable routing is under `android/bluetooth-audio-router/src/main/java/com/robustbluetoothheadsetvoicenotes/router/`; recorder and RN integration remain under `android/app/src/main/java/com/robustbluetoothheadsetvoicenotes/`. Decompiled evidence remains untouched under `sources/`, `smali/`, and `resources/`.

Dependencies/caches are local and ignored: `.npmrc` points at `.cache/npm`; Gradle must run with `GRADLE_USER_HOME=$PWD/.cache/gradle`; `node_modules`, `.cache`, and Android outputs are ignored.

## Correctness path

1. JS explicitly requests microphone permission; Nearby Devices is requested only when enabling/selecting SCO or BLE input. No permission prompt occurs at launch.
2. `AudioDeviceRegistry` separately enumerates input, output, and available communication devices. A2DP is visible only as output and cannot be selected.
3. The exact stable identity selected in the UI is resolved from the communication registry.
4. `CommunicationRouteController` sets the selected audio mode, calls `setCommunicationDevice`, and waits for a matching callback/current snapshot. The Boolean return is never confirmation.
5. The chosen engine receives the matching input as `setPreferredDevice`, starts, and the coordinator waits up to 3 seconds for `getRoutedDevice` to report the target.
6. Bluetooth enters RECORDING only when requested, communication, and recorder identities match. Explicit phone-mic capture clears communication selection and requires actual recorder type `TYPE_BUILTIN_MIC`.
7. Communication, recorder-routing, and device callbacks share a 1.5-second debounce timer. Confirmed loss pauses capture. Resume requires the exact stable identity plus both route layers again.
8. Stop/failure removes listeners, finalizes/releases the engine, clears communication routing, restores prior mode, and deletes failed partial files.

## Engines

- `MediaRecorderEngine`: MPEG-4/AAC M4A; selectable public audio source, rate, channels, bitrate; preferred input and actual routing listener.
- `AudioRecordEngine`: PCM16 -> MediaCodec AAC-LC -> MediaMuxer MPEG-4; real NoiseSuppressor/AEC/AGC when available. Pause stops `AudioRecord` to prevent a capture backlog; resume restarts capture while maintaining encoded timeline. EOS and muxer drain are bounded.

## Lifecycle and files

`RecorderSessionOwner` holds one process-authoritative coordinator shared by `RobustBluetoothHeadsetVoiceNotesModule` and `RecorderForegroundService`. The service notification exposes Pause and Stop & save, reflects route-loss pause, and cleans up if destroyed unexpectedly. M4A files are app-private; the bridge lists and plays only canonical `.m4a` files beneath that directory.

## Validation

- Kotlin AST parsing succeeded for coordinator, route controller, engines, service, models, and RN module.
- Manifest/resources parse as XML; JSON configs parse.
- Production scan finds no hidden/reflection/Samsung APIs, legacy SCO toggles, or BLUETOOTH_SCAN declaration.
- JVM tests are written for route status, state transitions, and route loss but cannot run here because no JDK/Android SDK exists.
- Physical Galaxy S25/Pixel microphone proof remains required.
