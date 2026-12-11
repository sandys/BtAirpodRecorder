# Robust-Bluetooth-Headset-VoiceNotes

Android-only bare React Native Bluetooth voice recorder with **verified**
communication-route capture. The app never claims a route, codec, effect, or
quality it cannot prove from Android public-API evidence.

> Platform: Android 12–16 (API 31–36). There is no iOS target.

## What it does

- Lets the user pick an exact communication-capable input device from a live
  registry (A2DP is never selectable as an input).
- Requests a communication route (`AudioManager.setCommunicationDevice`) and
  waits for the asynchronous `OnCommunicationDeviceChangedListener` callback —
  the request Boolean is **not** treated as confirmation.
- Verifies the recorder’s actual capture route via
  `MediaRecorder`/`AudioRecord` `getRoutedDevice()` and only enters RECORDING
  when `requested == communication == recorder-routed`; for explicit phone-mic
  capture it requires the recorder route to be `TYPE_BUILTIN_MIC` after clearing
  any communication selection. Otherwise it errors — **no silent fallback to
  the phone mic**.
- Records AAC into an M4A container through two engines: `MediaRecorder`
  (direct) and `AudioRecord → MediaCodec AAC → MediaMuxer` (supports real public
  `AudioEffect`s on the capture session).
- Pauses on debounced route loss (Samsung-style) and optionally resumes only
  when the exact same device identity returns and both routing layers reconfirm.
- Owns the session in a foreground microphone service so routing cleanup runs
  even if the React view goes away.
- Lists finalized app-private M4A files and provides path-validated playback.
- Surfaces an expert diagnostics console (audio mode, active recording configs,
  effect availability/enabled, permissions, three-stage route truth,
  timestamped log, JSON export).

## Architecture

| Layer | Location |
| --- | --- |
| Reusable Bluetooth routing library (devices, communication route, verification, route loss) | `android/bluetooth-audio-router/` |
| Kotlin recorder app core (engines, state machine, service, diagnostics) | `android/app/src/main/java/com/robustbluetoothheadsetvoicenotes/` |
| RN bridge module + mappers | `android/app/src/main/java/com/robustbluetoothheadsetvoicenotes/rn/` |
| Typed JS wrapper + pure UI reducer + types | `src/` |
| Expert console UI | `App.tsx` |
| App JVM tests (recorder state machine) | `android/app/src/test/` |
| Router library JVM tests (route loss, route truth, permissions) | `android/bluetooth-audio-router/src/test/` |
| JS unit tests (reducer, bridge) | `__tests__/` |
| Research + decision record | `.study/` |

The native side emits a single `RobustBluetoothHeadsetVoiceNotes:stateChanged` event; device/route
changes are folded into a fresh `RecorderState` and re-emitted there.

## Implementation status

| Area | Status |
| --- | --- |
| Reusable `bluetooth-audio-router` module + Maven publication | Implemented |
| Kotlin recorder core, RN bridge, foreground service | Implemented |
| Expert console + pure reducer | Implemented |
| TypeScript typecheck (`strict` + `noUncheckedIndexedAccess`) | Passing (`tsc --noEmit` exit 0) |
| JS unit tests | 22/22 passing (`jest`) |
| Lint | 0 errors (`eslint`) |
| JVM unit tests (pure logic) | 12/12 passing (`testDebugUnitTest`, router + app) |
| Android lint + build (`compileSdk 35`, `minSdk 31`, `target 35`) | Passing: lint 0 errors, router AAR + Maven publication, debug APK (`npm run validate`) |
| Physical validation on Galaxy S25 / Pixel | **Outstanding — hardware-only** |

An independent audit (2026-10-19) inspected every file for public-API
correctness, RN registration, manifest/foreground-service permissions,
route-confirmation invariants, no-silent-fallback, M4A lifecycle, same-device
resume, concurrency, and cleanup. One focused fix was applied (the
communication-route controller now honours a caller-supplied timeout). Full
findings are in [`.study/implementation-decisions.md`](.study/implementation-decisions.md).

## Hardware validation limitations

The following **cannot** be proven in a CI/sandbox environment and require the
physical target devices (Galaxy S25 and Pixel), which were not connected:

- That the selected Bluetooth headset microphone — not the phone mic — actually
  supplies samples (the `getRoutedDevice` verification only has meaning against
  real hardware).
- SCO negotiation latency and the real timeout behaviour of the communication
  route callback.
- Headset-specific route-loss / reconnection timing and the same-device resume
  path.
- `AudioRecord` pause/resume continuity with the real headset (pause now stops
  hardware capture to avoid a post-resume backlog, but live validation remains required).
- End-to-end M4A file integrity from a live capture.

Decision 14 (hardware validation mandatory) therefore remains open.

## Build & run (requires Android SDK + JDK 17)

```bash
# Keep all caches project-local (nothing under $HOME).
export GRADLE_USER_HOME="$PWD/.cache/gradle"

npm install            # if node_modules is absent
npm run typecheck      # tsc --noEmit
npm test               # jest
npm run lint           # eslint

npm run android        # build + install on a connected device/emulator
```

See [`android/BUILD.md`](android/BUILD.md) for native build notes.

## Cache & dependency hygiene

All generated caches are project-local and git-ignored: `.cache/` (npm +
gradle), `.gradle/`, `node_modules/`, and Android build outputs. The project is
expected to run with `GRADLE_USER_HOME=$PWD/.cache/gradle` so Gradle writes
nothing under `$HOME`.

## Commit and CI validation

Run the complete local contract with `npm run validate`. It uses project-local
npm/Gradle caches and fails if JDK 17 or Android SDK 35 is unavailable rather
than silently skipping native checks.

A versioned pre-commit hook is provided in `.githooks/pre-commit`. Activate it
once after initializing or cloning the Git repository:

```bash
npm run hooks:install
```

GitHub Actions runs the same JS checks plus router/app JVM tests, Android lint,
router AAR and project-local Maven publication, and app debug APK assembly on
every push and pull request. See `.github/workflows/validate.yml` and
[`.study/build-validation.md`](.study/build-validation.md).
