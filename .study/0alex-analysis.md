# 0alex Voice Recorder APK analysis

Studied: 2026-10-19. File `/tmp/0alex-voice-recorder.apk`; SHA-256 `188bbdb899be2da401ac0471ba4d10693612fa1067f2ea0987cc6e1afcfd4374`; size 20,072,145 bytes; 4,089 ZIP members (`classes.dex`, `classes2.dex`, `classes3.dex`, binary manifest/resources).

## Confirmed evidence

No local `aapt`, `apkanalyzer`, `jadx`, `apktool`, `androguard`, or apkutils parser was available. The APK was not installed or executed. A bounded printable-string scan found:

- `android.permission.RECORD_AUDIO`
- `android.media.AudioManager`
- Bluetooth-related strings
- `USAGE_VOICE_COMMUNICATION`

It did **not** find printable symbols for `setCommunicationDevice`, `setPreferredDevice`, `getRoutedDevice`, `startBluetoothSco`, `MediaRecorder`, or `AudioRecord`. Absence in a DEX string scan is not proof of absence because names can be referenced indirectly, optimized, or encoded differently.

## Status

The implementation cannot be characterized reliably from current evidence. Any claim that it confuses A2DP/SCO or fails route verification remains a hypothesis pending proper decompilation or instrumented behavior tests. This report intentionally does not overstate the weak evidence.

## Follow-up

When an approved local APK parser is available, extract the binary manifest, call graph, permissions, audio sources, routing APIs, callbacks, and recorder setup. Do not execute the APK merely to fill this gap.
