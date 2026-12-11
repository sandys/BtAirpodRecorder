# Reusable Bluetooth Audio Router library

Extracted: 2026-10-19.

## Boundary

`android/bluetooth-audio-router` is a React-Native-independent Android library with package `com.robustbluetoothheadsetvoicenotes.router`. It owns all reusable communication-routing concerns:

- device type/identity/capability models;
- input/output/communication enumeration and `AudioDeviceCallback` lifecycle;
- scoped Bluetooth permission policy;
- `setCommunicationDevice` request and callback confirmation;
- communication route snapshots, timeout, clear, and prior-mode restoration;
- requested/communication/recorder route verification;
- debounced route-loss and exact-device resume decisions;
- `BluetoothAudioRouter` high-level facade.

The app retains recorder engines, M4A storage/playback, foreground microphone service, RN bridge, permissions unrelated to routing, and UI.

## Why the recorder is not inside this library

A routing library can verify the communication layer but cannot prove capture without evidence from the recorder instance. The API therefore requires consumers to read `MediaRecorder.routedDevice` or `AudioRecord.routedDevice`, normalize it with `AudioDeviceIdentity.from`, and supply the ID to `BluetoothAudioRouter.routeStatus`. This keeps the package reusable with any recorder while preserving the no-false-success invariant.

## Publication

Gradle applies `com.android.library`, Kotlin Android, and `maven-publish`; default coordinates are `com.robustbluetoothheadsetvoicenotes:bluetooth-audio-router:0.1.0`, overridable with `ROUTER_GROUP` and `ROUTER_VERSION`. Release publication includes an AAR and source JAR, MIT POM metadata, consumer rules, and a project-local Maven repository under the module build directory.

## Application migration

The app has a Gradle project dependency. `RecorderCoordinator` uses `BluetoothAudioRouter`; `ScopedPermissions` delegates Bluetooth policy; diagnostics and the RN module use the library registry; app model names are typealiases to library models. Duplicate app-local registry/controller/loss-detector files were removed.

## Validation limitation

The module's pure tests can run as JVM tests, but this environment has no JDK or Android SDK. AST/static checks and JS checks are run here; AAR assembly, publication, and Galaxy S25/Pixel behavior remain external validation requirements.
