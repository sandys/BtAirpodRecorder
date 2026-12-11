# Bluetooth & Headphone Recorder 122 analysis

Studied: 2026-10-19. Archive `/tmp/Bluetooth+&+headphone+Recorder_122_APKPure.xapk_Decompiler.com.zip`; SHA-256 `f2bcfa16828fcb94393004c19bc2061c2bd52dfac77661d03adebdb5bfeaad39`; size 68,790,075 bytes; 36,851 ZIP members. Package `com.hamidsoft.airpodvoicerecorder`, versionName 122/versionCode 127, target API 36, min API 24.

The archive was treated as untrusted ZIP data. Only manifest and decompiled text were extracted to `/tmp/voice-recorder-headphone-study`; nothing was executed.

## What it gets right

- Manifest includes `RECORD_AUDIO`, `BLUETOOTH_CONNECT`, foreground service and foreground microphone permissions; recording is owned by `AudioRecordingService` (`AndroidManifest.xml:13-33,104-111`).
- UI enumerates `AudioManager.getDevices(GET_DEVICES_ALL)` and displays product name for types 7 (Bluetooth SCO), 8 (A2DP), or 26 (BLE headset) (`ui/recorder/RecorderFragment.java:315-350`). This explains why it visibly identifies the user’s correct headphones.
- Route helper properly searches `getAvailableCommunicationDevices()` first for type 7/26 and falls back to input enumeration (`sources/i9/C5800g.java:40-96`).
- On API 31+, it sets `MODE_IN_COMMUNICATION`, calls `setCommunicationDevice`, and restores mode/clears the communication device during cleanup (`C5800g.java:98-148,197-207`).
- It registers `AudioDeviceCallback` in the service (`AudioRecordingService.java:263-274`).

## Why detection/UI selection still does not produce headset capture

1. **The visible device is not the routed input.** UI searches all devices (`GET_DEVICES_ALL`) and accepts type 8 A2DP as “Bluetooth.” A2DP product-name display proves playback presence, not microphone capability (`RecorderFragment.java:319-340`).
2. **User selection is not wired into routing.** Preferences store preferred device address/name, but `C5800g.a()` ignores that identity and chooses the first type 7/26 communication/input device (`C5800g.java:49-91`).
3. **It trusts request acceptance as route success.** `setCommunicationDevice()` return value is assigned directly to `f30504c`; there is no `OnCommunicationDeviceChangedListener`, no wait, and no comparison against `getCommunicationDevice()` (`C5800g.java:98-131`). Android documentation says the return only means a route attempt was accepted.
4. **Recorder starts immediately after the request.** `Z8.d` calls route helper `a()` and then proceeds directly into recorder creation (`sources/Z8/d.java:61-78`). No asynchronous route confirmation barrier exists.
5. **Bluetooth state is based on availability, not successful routing.** `z2` is computed as preference enabled + Bluetooth device exists. If route activation returns false, the app logs “using phone mic” but still copies `useBluetooth=z2` into recording settings (`Z8/d.java:61-75`). Thus metadata/UI can say Bluetooth even when routing failed.
6. **No recorder device preference.** `AudioRecordingService` configures `MediaRecorder` source/format/rate/bitrate/channels but never calls `MediaRecorder.setPreferredDevice()` (`AudioRecordingService.java:139-200`).
7. **No actual-route verification.** Neither service nor route helper calls `MediaRecorder.getRoutedDevice()` or registers a recorder routing listener. It therefore cannot prove the headphone supplied samples.
8. **VOICE_COMMUNICATION is not device selection.** If Bluetooth is merely available, attempt construction chooses audio source 7 (`VOICE_COMMUNICATION`); otherwise/noise reduction chooses source 1 (`MIC`) (`sources/Z8/f.java:72-101`). An audio source changes processing policy, not the physical route.
9. **Fallback can silently use phone mic.** Recorder attempts eventually fall back to “mono @44.1kHz via MIC” and “device defaults” (`Z8/f.java:87-93`). That improves format compatibility but defeats a strict Bluetooth-input promise.
10. **Removal callback is unsafe while marked active.** `C5799f.onAudioDevicesRemoved` suppresses the disconnected callback when `f30504c` is true, even though that flag only records the earlier Boolean route request (`sources/i9/C5799f.java:37-48`). No Samsung-style confirmed loss pause is visible.

## Central lesson

Correct device naming and even a `setCommunicationDevice()` call are insufficient. The implementation needs one stable selected identity carried from UI to route controller, an asynchronous communication-device confirmation, recorder-level preferred-device request, recorder-level routed-device confirmation, and route-loss handling. Device availability, route-request acceptance, and actual capture are three distinct states.
