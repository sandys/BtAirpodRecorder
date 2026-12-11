# React Native expert console

Updated: 2026-10-19.

The TypeScript layer is a strict wrapper and diagnostic UI; Kotlin remains authoritative.

## Exposed controls and facts

- Separate communication, input, and output registries; A2DP is labeled output-only.
- Exact selected stable identity plus device-advertised sample rates/channel counts.
- MediaRecorder or AudioRecord engine.
- Public source: MIC, VOICE_RECOGNITION, VOICE_COMMUNICATION, UNPROCESSED. The UI states that source is processing policy, not physical routing.
- Audio mode: NORMAL or IN_COMMUNICATION.
- Sample rate, channels, AAC bitrate, AudioRecord NS/AEC/AGC, and same-device resume.
- Explicit microphone-only and Enable Bluetooth inputs permission actions. Per-permission results include granted, denied, and never_ask_again; app-settings deep link is present.
- Requested, communication, and recorder-routed identities with a verified verdict.
- Active recording configuration count, mode, effect availability/enabled state, timestamped logs, and JSON sharing.
- App-private M4A list with safe native playback/stop. Canonical path validation prevents playing arbitrary files.

No permission prompt occurs at launch. Record requests only Nearby Devices for SCO/BLE selections; phone/wired paths remain available without it.

## Events

Native emits only `RobustBluetoothHeadsetVoiceNotes:stateChanged`. The UI refreshes state, routes, device lists, diagnostics, and recordings from the typed bridge.

## Validation

Strict TypeScript (`noUncheckedIndexedAccess`) passes. Jest has 22 passing tests covering selection, A2DP rejection, SCO mono, source/mode propagation, effects, route verdicts, logs/export, bridge surface, and missing-native behavior. ESLint passes with zero warnings.

Android rendering and physical capture remain hardware-only validation items.
