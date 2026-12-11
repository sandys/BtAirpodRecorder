# Bluetooth Voice Recorder 1.0 archive analysis

Studied: 2026-10-19. Source archive: `/tmp/Bluetooth+Voice+Recorder_1.0_APKPure.xapk_Decompiler.com.zip`; SHA-256 `42a50a61d027923fbb319e248043bd30cd63771868d26232abeb7533a45ca7fa`; size 45,325,227 bytes; 25,297 members.

The archive was parsed as ZIP data. Only manifest, app-specific Java/smali, and strings were extracted to `/tmp/voice-recorder-comparison-study`; nothing was executed.

Package: `com.bluetoothvoicerecorder.bluetoothvoicerecorder`, version 1.0, target API 36, min API 24 (`resources/com.bluetoothvoicerecorder.bluetoothvoicerecorder.apk/AndroidManifest.xml:1-12`).

## Confirmed implementation

Primary code: `sources/com/bluetoothvoicerecorder/bluetoothvoicerecorder/MainActivity.java` in the archive (isolated copy under `/tmp/voice-recorder-comparison-study/`).

- Requests `RECORD_AUDIO`, `BLUETOOTH_CONNECT`, and `BLUETOOTH_SCAN` together on activity startup and whenever Record is pressed (`MainActivity.java:97-102,141-147,404-422`). Bluetooth permission is not feature-scoped and blocks even phone-mic recording.
- Declares both modern Bluetooth permissions; `BLUETOOTH_SCAN` uses `neverForLocation`. Legacy permissions are correctly capped at API 30 (`AndroidManifest.xml:13-27`).
- Calls deprecated `BluetoothAdapter.getDefaultAdapter()` (`MainActivity.java:95-96`).
- Reports Bluetooth “connected” when either `audioManager.isBluetoothA2dpOn()` **or** `audioManager.isBluetoothScoAvailableOffCall()` is true (`MainActivity.java:337-350`). The second condition is capability, not connection state; this can show connected with no headset.
- On Record, if the same disjunction is true, immediately calls `startBluetoothSco()` and `setBluetoothScoOn(true)` (`MainActivity.java:229-234`). A2DP is playback-only and is not evidence that a microphone-capable communication device is selected.
- Creates and starts `MediaRecorder` immediately after requesting SCO; it does not wait for SCO/communication-route confirmation (`MainActivity.java:235-268`).
- Uses source `MIC`, but never calls `setPreferredDevice`, `setCommunicationDevice`, `getCommunicationDevice`, or `getRoutedDevice`. It cannot prove whether the headset or phone microphone supplied audio.
- No `AudioDeviceCallback`, `OnCommunicationDeviceChangedListener`, or recorder routing listener exists. ACL connect/disconnect broadcasts only update UI (`MainActivity.java:425-462`).
- No mid-recording route-loss pause exists. An ACL disconnect changes the status label but recording can continue silently on another route.
- Teardown stops SCO only if `isBluetoothScoOn()` reports true (`MainActivity.java:283-287`), but activity destruction does not stop/release an active recorder or SCO route (`MainActivity.java:470-483`).
- Output options are mislabeled: numeric output format 0/encoder 0 with `.wav` is MediaRecorder default format/default encoder, not a guaranteed WAV writer; MPEG-4/AAC is saved with `.mp3`, which is a container/extension mismatch (`MainActivity.java:149-170`).
- “AI Noise Reduction” only toggles a Boolean and changes sample rate/bitrate; no `NoiseSuppressor` is created (`MainActivity.java:172-182,248-252`).
- “Gain” only changes `audioGainMultiplier` text and the same sample-rate/bitrate branch; it never scales PCM or controls hardware gain (`MainActivity.java:201-217,248-252`).
- Only `IOException` is handled during prepare/start; route failures and most `RuntimeException` cases are not modeled (`MainActivity.java:253-273`).

## Why it behaves incorrectly

The central error is treating Bluetooth presence and route activation as synchronous Booleans. It confuses A2DP output, SCO capability, and an active headset input. It requests SCO but starts recording before Android confirms a communication route, then never observes the recorder’s actual route. This exactly permits both reported failure modes: phone-mic capture despite headphones, or a low-bandwidth/default SCO path without transparent diagnostics.

## Production lesson

Never claim Bluetooth recording from permission grant, adapter state, A2DP state, `isBluetoothScoAvailableOffCall`, or the Boolean result of a route request. Require selected-device identity + confirmed communication device + actual recorder-routed device.
