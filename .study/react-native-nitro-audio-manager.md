# react-native-nitro-audio-manager evaluation

Evaluated: 2026-10-19. Repository: https://github.com/ChristopherGabba/react-native-nitro-audio-manager. Package metadata inspected from `main`; published metadata reports version `0.3.5`. The README marks it alpha.

## What it can replace

The package can provide some generic diagnostics and session plumbing:

- current inferred input route (`getCurrentInputRoutes`);
- current inferred output route (`getCurrentOutputRoutes`);
- output-device add/remove events exposed as `routeChange`;
- audio focus activation/deactivation and configuration;
- audio mode/status observation, latency and volume.

These could replace a small amount of our diagnostics/focus code.

## Required primitives it does not expose

Its actual `AudioManager.nitro.ts` interface has no methods for:

- `AudioManager.getAvailableCommunicationDevices()`;
- selecting an exact `AudioDeviceInfo`;
- `AudioManager.setCommunicationDevice()` or `clearCommunicationDevice()`;
- `OnCommunicationDeviceChangedListener` confirmation;
- creating or controlling `MediaRecorder`/`AudioRecord`;
- recorder `setPreferredDevice()`;
- recorder `getRoutedDevice()` or routing callbacks;
- M4A recording, foreground microphone-service ownership, or route-loss pause.

Therefore TypeScript cannot build the required `requested == communication == recorder-routed` proof using this package.

## Android implementation concerns

Source inspected: `android/src/main/java/com/margelo/nitro/audiomanager/AudioManager.kt`.

- `getCurrentInputRoutes()` infers one active input from deprecated `isWiredHeadsetOn` and `isBluetoothScoOn`, otherwise chooses built-in mic. It does not inspect the active recorder or communication-device callback.
- `addRouteChangeListener()` registers `AudioDeviceCallback`, but `dispatchRouteChange()` enumerates `GET_DEVICES_OUTPUTS`; its documented route-change event is output-oriented.
- `PortDescription.uid` is `AudioDeviceInfo.id.toString()`, a runtime ID rather than our address-backed stable identity required for same-device reconnection.
- It maps device types, including A2DP/HFP/BLE, but mapping/presence is not route selection or capture proof.
- Android `configureAudioManager()` configures audio-focus attributes, not the AudioManager mode or communication device.

## Build/reuse cost

Adopting it does not avoid native compilation. It adds:

- peer dependency `react-native-nitro-modules` exactly `0.36.1`;
- generated Kotlin/C++ bindings;
- external CMake build and ABI outputs;
- `System.loadLibrary("audiomanager")`;
- a native `audiomanager` library.

Its development metadata currently uses React Native `0.86.0`; our application is pinned to `0.76.5`, so compatibility with NitroModules 0.36.1 would require a separate build test. A reported repository issue also concerns native module/C++ integration. These are integration risks, not proof the package is unusable generally.

## Decision

Do not add the package as-is. It would replace only low-value diagnostics while adding C++/Nitro build complexity and still leave all correctness-critical routing and recorder primitives custom.

A viable reuse strategy would be to contribute/fork a cohesive extension that owns both routing and recording and exposes exact stable identity, asynchronous communication confirmation, preferred recorder input, and actual recorder route. That fork would still contain native Kotlin and C++ glue and would be more maintenance than the current app-local Kotlin adapter unless it becomes an upstream-supported feature.

Primary files/URLs inspected:

- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/src/AudioManager.nitro.ts
- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/src/functions.tsx
- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/src/types.ts
- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/android/src/main/java/com/margelo/nitro/audiomanager/AudioManager.kt
- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/android/build.gradle
- https://raw.githubusercontent.com/ChristopherGabba/react-native-nitro-audio-manager/main/package.json
