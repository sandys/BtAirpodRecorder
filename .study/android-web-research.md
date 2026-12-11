# Android and web research

Retrieved: 2026-10-19.

## Primary Android sources

1. Audio Manager self-managed call guide  
   https://developer.android.com/develop/connectivity/bluetooth/ble-audio/audio-manager
   - Android 13+ guidance says migrate from `startBluetoothSco()` to `setCommunicationDevice()` for BLE Audio; the new path is backward-compatible with HFP.
   - Register `AudioDeviceCallback`.
   - Enumerate `getAvailableCommunicationDevices()` and let the user choose.
   - `setCommunicationDevice()` returning true means Android is trying to apply the route, not that it is active.
   - Wait for `OnCommunicationDeviceChangedListener` (guide gives an upper bound of 30 seconds), handle failure, and call `clearCommunicationDevice()` at session end.

2. Audio recording with BLE Audio  
   https://developer.android.com/develop/connectivity/bluetooth/ble-audio/audio-recording
   - Enumerate input devices and identify `TYPE_BLE_HEADSET`.
   - Inspect channel capabilities rather than assuming stereo.
   - Build `AudioRecord`, call `setPreferredDevice`, and recognize that users/system policy may override preference.
   - BLE Audio can provide higher-quality bidirectional audio (example 32 kHz stereo); Classic SCO bandwidth constraints do not describe all BLE routes.

3. AudioRouting API  
   https://developer.android.com/reference/android/media/AudioRouting
   - `setPreferredDevice` expresses preference.
   - `getPreferredDevice` returns the requested preference.
   - `getRoutedDevice` is the actual current route.
   - Routing-change listeners are required to observe policy or explicit rerouting.

4. Bluetooth permissions  
   https://developer.android.com/develop/connectivity/bluetooth/bt-permissions
   - Android 12/API 31 introduced Nearby Devices runtime permissions such as `BLUETOOTH_CONNECT` and `BLUETOOTH_SCAN`.
   - This recorder needs `BLUETOOTH_CONNECT` to inspect connected-device details. Scanning is not needed merely to use already connected audio devices, so production omits `BLUETOOTH_SCAN` unless a future feature actually scans.

5. BluetoothHeadset API  
   https://developer.android.com/reference/android/bluetooth/BluetoothHeadset
   - Samsung’s voice-recognition/headset APIs explain its legacy path, but modern app design should use public AudioManager communication routing.

## Supplied LineageOS compatibility references

- https://github.com/ExyHyperBrick/android_device_samsung_exynos9810-common/blob/c386c0516b98b5471ae804f091b103b2759e2b33/camera/compat/src/org/lineageos/camera/compat/AndroidCompat.java#L168
- https://github.com/ExyHyperBrick/android_device_samsung_exynos9810-common/blob/c386c0516b98b5471ae804f091b103b2759e2b33/camera/tools/android-api-mapping.json#L32-L39

The bridge maps Samsung `semGetHighPriorityDevice()` to an active-device lookup and maps voice-recognition capability checks to a module API. This is useful forensic evidence but the bridge itself uses reflection/system-build context. The production app remains strict public API and does not copy it.

## Profile/quality findings

- A2DP is high-quality media playback and does not supply headset microphone input.
- Classic Bluetooth microphone capture uses a bidirectional HFP/SCO-style communication path. It can be narrow/wide-band speech and may sound worse than A2DP media playback.
- BLE Audio is a different bidirectional transport and can expose higher rates/channels.
- The app cannot force or reliably report CVSD, mSBC, LC3, ANC, sidetone, or headset firmware DSP through the selected public APIs. It reports only verifiable Android device types, capabilities, selected route, and capture format.
- Activating a headset microphone can change playback quality, ANC, transparency, or sidetone because the headset enters communication mode. That is not proof of a bug by itself; recording from the phone mic while claiming Bluetooth is active is a bug.

## Supplied Reddit reports

- https://www.reddit.com/r/sennheiser/comments/1mp09to/anc_goes_off_during_phone_calls_with_momentum_4/
- https://www.reddit.com/r/whatsapp/comments/14fg11s/whatsapp_voice_messages_recording_through_phone/

The available fetcher returned no usable post body for either page. Their symptoms were supplied by the user and are treated as problem context, not independently verified quotations.
