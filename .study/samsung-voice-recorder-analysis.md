# Samsung Voice Recorder 21.5.91.30

Studied: 2026-10-19. Package `com.sec.android.app.voicenote`; decompiled manifest reports version `21.5.91.30`, compile/target API 37 and min API 35 (`resources/AndroidManifest.xml:1-10`).

## Confirmed behavior

### Permission policy

- Manifest declares `RECORD_AUDIO`, public `MODIFY_AUDIO_SETTINGS`, legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` capped at API 30, and `BLUETOOTH_CONNECT` (`resources/AndroidManifest.xml:94-129`). It also contains privileged Samsung/system permissions that a normal application must not copy.
- `PermissionProvider.checkBluetoothPermission` checks only `BLUETOOTH_CONNECT`, records denial state, requests it with request code 9, and redirects to app settings after prior denial (`sources/.../ui/dialog/PermissionProvider.java:26-55`).
- Startup checks Bluetooth permission without prompting and disables `KEY_REC_BLUETOOTH` if absent (`sources/.../main/VNMainPermissionController.java:448-458`). Enabling the feature is therefore optional rather than blocking phone recording.
- User-facing rationale: Nearby Devices is “Used to get Bluetooth headset information to authorize the Bluetooth mic recording function” (`resources/res/values/strings.xml:1036`).

### Discovery and device identity

- `AudioDeviceReceiver` registers `AudioDeviceCallback`, enumerates devices, identifies SCO by type 7 and A2DP by type 8, and tracks them independently (`sources/.../receiver/AudioDeviceReceiver.java:308-355,453-520`).
- It waits for the Bluetooth HEADSET profile proxy and retries while setup is incomplete (`AudioDeviceReceiver.java:239-270`).
- `BluetoothHelper.updatePriorityBT()` checks `BLUETOOTH_CONNECT`, obtains connected HEADSET devices, then calls Samsung `semGetHighPriorityDevice()` (`sources/.../engine/BluetoothHelper.java:352-377`).
- The supplied LineageOS compatibility mapping translates `semGetHighPriorityDevice()` conceptually to `BluetoothHeadset.getActiveDevice()` through a compatibility bridge. This explains active-device intent but is not a public SDK contract for a normal app.

### Route activation

- Preconditions: Bluetooth preference enabled, SCO device known, no wired headset, and off-call SCO supported (`RecorderHelper.java:102-105`).
- Preferred Samsung path: if voice recognition is supported, call `BluetoothHeadset.startVoiceRecognition(priorityDevice)` (`BluetoothHelper.java:255-269,326-339`).
- Fallback path: call `AudioManager.startBluetoothSco()` then `setBluetoothScoOn(true)` (`RecorderHelper.java:645-651`).
- Activation is not inferred from A2DP. `BluetoothHelper.isAudioSCOConnected()` checks `BluetoothHeadset.isAudioConnected(priorityDevice)` (`BluetoothHelper.java:193-207`).
- The app separately stores “SCO connected,” “record by Bluetooth SCO,” and selected device address. An active-device address change clears record-by-SCO state (`AudioDeviceReceiver.java:105-127`).

### Recorder settings

- Standard/Bluetooth mode uses source `MIC` (numeric 1), mono when Bluetooth is selected, and only enables phone stereo when Bluetooth is not selected (`sources/.../engine/Recorder.java:289-331`).
- M4A settings are MPEG-4 output (1), AAC encoder (3), 64/128/256 kbps, and usually 48 kHz (`sources/.../helper/AudioFormatHelper.java:118-153`).
- Samsung sets vendor parameter `g_record_sec_voice_recorder_enable=true` and later false (`Recorder.java:43-46,327`). It also calls `semSetDurationInterval`, `semSetAuthor`, and `semSetRecordingMode` (`Recorder.java:333-357`). These are OEM behavior, not portable public APIs.

### Disconnect and cleanup

- A SCO audio-state receiver listens for `android.bluetooth.headset.profile.action.AUDIO_STATE_CHANGED`. If state becomes disconnected while actively recording by SCO, it delays and pauses (`BluetoothHelper.java:139-166`).
- Pause marks `pauseByBluetoothMode=true` and `autoResumeRecording=true` (`BluetoothHelper.java:108-127`). A separate profile disconnect message displays “Bluetooth connection lost. Recording paused.” (`VoiceNoteIntentReceiver.java:190-204`).
- Stop mirrors the activated route: stop voice recognition if that path started, otherwise stop voice-call SCO; clear record-by-SCO state (`RecorderHelper.java:130-141,684-708`).
- Helper destruction closes the HEADSET profile proxy and unregisters the SCO receiver (`BluetoothHelper.java:271-285`).

## What is portable

The state machine, permission scoping, A2DP/SCO distinction, asynchronous waiting, selected-device identity, route-loss pause, same-device resume rule, and symmetric cleanup are portable concepts.

## What is not portable

`semGetHighPriorityDevice`, Samsung recorder parameters, `semGetInputSource`, privileged audio permissions, and Samsung feature flags cannot be required. The production replacement uses public communication-device enumeration, `setCommunicationDevice`, communication callbacks, recorder `setPreferredDevice`, and recorder `getRoutedDevice` verification.
