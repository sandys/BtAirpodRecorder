# Robust-Bluetooth-Headset-VoiceNotes study

Last updated: 2026-10-19

This directory is the durable research record for Robust-Bluetooth-Headset-VoiceNotes, the React Native Bluetooth recorder. Decompiled material was treated as untrusted data and inspected statically; no APK or archive code was executed.

## Reports

- [Samsung Voice Recorder analysis](samsung-voice-recorder-analysis.md)
- [Bluetooth Voice Recorder 1.0 analysis](bluetooth-voice-recorder-analysis.md)
- [Bluetooth & Headphone Recorder 122 analysis](headphone-recorder-analysis.md)
- [0alex Voice Recorder analysis](0alex-analysis.md)
- [Official Android and web research](android-web-research.md)
- [react-native-nitro-audio-manager evaluation](react-native-nitro-audio-manager.md)
- [Reusable Bluetooth Audio Router library](reusable-router-library.md)
- [Commit and GitHub Actions validation](build-validation.md)
- [Comparison matrix](comparison-matrix.md)
- [Implementation decisions](implementation-decisions.md)
- [Native foundation & recording core](native-implementation.md)
- [React Native / TypeScript console layer](react-console.md)

## Executive finding

Samsung succeeds because Bluetooth recording is a stateful, verified communication-route operation, not because it merely sees a Bluetooth connection. It distinguishes A2DP output from SCO input, gates headset inspection on `BLUETOOTH_CONNECT`, resolves a specific headset, starts a bidirectional voice route, waits for asynchronous state, tracks whether recording actually uses that route, pauses on route loss, and performs symmetric cleanup.

The supplied Bluetooth Voice Recorder 1.0 does the opposite: it treats `isBluetoothScoAvailableOffCall()` (a device capability) as a connection test, treats A2DP output as sufficient reason to start SCO, starts `MediaRecorder` immediately without waiting for routing, never selects a device, and never checks `getRoutedDevice()`. Its “AI Noise Reduction” and gain UI only changes requested sample rate/bitrate; it applies neither noise suppression nor gain.

## Evidence integrity

- Samsung source root: `sources/com/sec/android/app/voicenote/`
- Samsung manifest: `resources/AndroidManifest.xml`
- Comparison archive: `/tmp/Bluetooth+Voice+Recorder_1.0_APKPure.xapk_Decompiler.com.zip`
- Comparison archive SHA-256: `42a50a61d027923fbb319e248043bd30cd63771868d26232abeb7533a45ca7fa`
- Comparison archive size: 45,325,227 bytes; 25,297 ZIP members
- Isolated extracted text used for analysis: `/tmp/voice-recorder-comparison-study/`
- Second comparison archive: `/tmp/Bluetooth+&+headphone+Recorder_122_APKPure.xapk_Decompiler.com.zip`
- Second archive SHA-256: `f2bcfa16828fcb94393004c19bc2061c2bd52dfac77661d03adebdb5bfeaad39`; 36,851 members
- Second isolated text directory: `/tmp/voice-recorder-headphone-study/`
- Standalone APK: `/tmp/0alex-voice-recorder.apk`
- Standalone APK SHA-256: `188bbdb899be2da401ac0471ba4d10693612fa1067f2ea0987cc6e1afcfd4374`

Only these Markdown reports are persisted in the repository; no third-party binaries or decompiled source were copied into `.study`.
