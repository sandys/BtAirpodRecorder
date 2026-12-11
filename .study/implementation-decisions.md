# Implementation decisions

Decided: 2026-10-19, after inspecting the supplied comparison archive.

1. **Minimum API 31, target/compile current installed SDK where possible.** Android 12 is the required floor and provides communication-device routing.
2. **Strict public APIs.** No Samsung `sem*`, hidden methods, reflection, private audio parameters, or privileged permissions.
3. **No Bluetooth scan permission.** The app routes already-connected audio devices and does not discover/pair arbitrary devices. Requesting SCAN as Bluetooth Voice Recorder 1.0 does would be unnecessary.
4. **Permission degradation.** `RECORD_AUDIO` is required to capture. `BLUETOOTH_CONNECT` is requested only for Bluetooth details/routing; denial leaves built-in-mic recording available.
5. **Three-stage route truth.** Track requested device, `AudioManager.communicationDevice`, and recorder `routedDevice`. Bluetooth-active UI requires matching communication and recorder routes.
6. **A2DP is never an input.** It may appear in output diagnostics but cannot be selected as a recording source.
7. **Route before recorder.** Request and confirm communication routing before preparing/starting either engine. The comparison app’s immediate start is explicitly rejected.
8. **Preferred is not actual.** `setPreferredDevice` success is advisory; only `getRoutedDevice` proves capture routing.
9. **No silent fallback.** Confirmed loss while recording causes a debounced pause. Resume is allowed only after the same stable device identity returns and both routing layers reconfirm it.
10. **Two engines, one coordinator.** MediaRecorder provides a direct AAC/M4A path. AudioRecord uses PCM -> MediaCodec AAC -> MediaMuxer M4A and supports real public audio effects.
11. **Honest controls.** The console exposes Android device type/capabilities, audio mode/source, requested format, effects availability, and route evidence. It never claims codec, ANC, “AI,” gain, or quality changes that cannot be measured.
12. **Foreground service ownership.** Kotlin service state outlives the React view, supports notification stop/pause, and owns route cleanup.
13. **App-private output first.** Avoid storage permissions; recordings live under app external files. Sharing/export can use FileProvider later.
14. **Hardware validation remains mandatory.** Automated tests can prove state-machine and API use, but Galaxy S25/Pixel tests are required to prove physical microphone choice and headset-specific behavior.
15. **Displayed/selected device is not proof.** The second comparison app identifies the correct product name but loses the selected address before routing. The exact stable identity must flow from UI selection through communication request, preferred-device request, recorder verification, metadata, and reconnection.
16. **Route-request Boolean is not confirmation.** `setCommunicationDevice(true)` enters a waiting state; only a matching communication callback/snapshot advances to recorder preparation.
17. **Audio source is not physical routing.** `VOICE_COMMUNICATION` may affect processing but cannot substitute for selected-device and routed-device checks.

---

## Independent audit (2026-10-19, `audit_fix` stage)

An independent audit inspected every created file against the plan. Findings and
fixes:

### Verified correct
- **Public-API discipline (API 31–36).** The communication route uses
  `AudioManager.setCommunicationDevice` / `getCommunicationDevice` /
  `clearCommunicationDevice` / `getAvailableCommunicationDevices` /
  `addOnCommunicationDeviceChangedListener` (all API 31+, consistent with
  `minSdk 31`). `AudioDeviceInfo.getAddress()` (API 28+) is guarded by minSdk.
  No `sem*`, hidden, reflection, or private APIs appear in our source
  (`android/app/src/main`, `src/`, `App.tsx`). `BLUETOOTH_SCAN` appears only in
  the decompiled Samsung APK under `resources/` and in our comments stating we
  do **not** request it.
- **React Native registration.** `RobustBluetoothHeadsetVoiceNotesPackage` is added to
  `MainApplication.getPackages()`; module name `RobustBluetoothHeadsetVoiceNotes` matches the JS
  `NativeModules.RobustBluetoothHeadsetVoiceNotes`; component `RobustBluetoothHeadsetVoiceNotes` matches
  `app.json`, `AppRegistry.registerComponent`, `MainActivity.getMainComponentName`,
  and `settings.gradle` `rootProject.name`. `addListener`/`removeListeners`
  no-ops are present for `NativeEventEmitter`.
- **Manifest / foreground service.** `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `RECORD_AUDIO`,
  `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH_CONNECT` are declared; the `<service>` has
  `foregroundServiceType="microphone"` and `startForeground` passes
  `FOREGROUND_SERVICE_TYPE_MICROPHONE`. No `BLUETOOTH_SCAN`.
- **Route-confirmation invariants.** `RouteStatus.verifiedOnRequestedDevice`
  requires `requested == communication == recorderRouted` for a selected device.
  For explicit phone-mic capture it requires the recorder-routed type to be
  `TYPE_BUILTIN_MIC` after communication selection is cleared.
- **No silent fallback.** Verification failure tears down the engine and clears
  the route, producing `ERROR` (`ROUTE_VERIFICATION_FAILED` /
  `ROUTE_REQUEST_FAILED` / `DEVICE_UNAVAILABLE`). Proven by
  `RecorderStateMachineTest` and `RouteStatusTest`.
- **Same-device resume.** `RouteLossDetector.canResumeSameDevice` only resumes
  when the exact stable id returns and both layers reconfirm; rejects a
  different device or an un-routed recorder. Debounced loss pause covered by
  `RouteLossDetectorTest`.
- **Concurrency / cleanup.** All coordinator transitions run under a
  `kotlinx.coroutines.sync.Mutex`; route-loss re-checks phase under the same
  lock before pausing. Engines expose idempotent `release()`; the controller’s
  `clear()` is symmetric (listener removed, communication device cleared, audio
  mode restored).
- **TypeScript correctness.** `tsc --noEmit` exits 0 with `strict` **and**
  `noUncheckedIndexedAccess`. `jest` 22/22. `eslint` 0 errors and 0 warnings.

### Fixes applied
- **`CommunicationRouteController.requestRoute(timeoutMs)` ignored its own
  timeout.** The caller-supplied `timeoutMs` was not forwarded to
  `suspendOnConfirmation`, so the 8 s default was always used. Fixed to forward
  the parameter positionally.

### Known limitations (hardware-only; cannot be closed in this environment)
- **AudioRecord pause continuity.** Pause now stops hardware capture before the
  pump waits, preventing an internal-buffer backlog; resume restarts capture
  while preserving encoded timestamps. Live Galaxy S25 / Pixel continuity still
  requires microphone testing.
- **No Android SDK / JDK / emulator here.** The Kotlin module was audited
  statically (reading source + AST), not compiled. Gradle/AGP are configured
  (`compileSdk 35`, `minSdk 31`, `target 35`) but a real build and the Galaxy
  S25 / Pixel physical tests (decision 14) remain mandatory and were not
  possible (devices not connected).

### Dependency / cache hygiene (verified)
- No `npm install` run during the audit; validations ran the local
  `node_modules/.bin` binaries directly.
- `$HOME/.gradle` does not exist (Gradle cache is project-local under
  `.cache/gradle`, which is git-ignored).
- `$HOME/.npm/_cacache` mtime is 2025-11-19 (untouched). The only recent
  `$HOME/.npm/_logs` entries belong to an unrelated project (argv shows
  `vitest run src` and `e2e/*.spec.ts`), not this jest-based project.
- `.gitignore` ignores `.cache/`, `.gradle/`, `node_modules/`, and Android build
  outputs.
18. **Built-in route proof is recorder-level.** After clearing explicit communication selection, Android may still report a policy-selected communication output in communication mode. Phone-mic success therefore requires actual `getRoutedDevice().type == TYPE_BUILTIN_MIC`; it does not require the unrelated communication output snapshot to be null.
19. **Recorder routing is asynchronous too.** After starting either engine, the coordinator waits up to 3 seconds for matching `getRoutedDevice`; communication confirmation alone cannot enter RECORDING.
20. **One route-loss signal is sufficient.** Device, communication, and recorder callbacks start a cancellable 1.5-second timer that rechecks both route layers before pausing; a second platform callback is not required.
21. **Permissions are action-scoped.** Launch does not prompt. Microphone-only and Enable Bluetooth inputs are separate actions; `never_ask_again` is surfaced and app settings is available.
22. **Native session and files outlive the React view.** Service and bridge share `RecorderSessionOwner`; notification actions control it, and app-private `.m4a` listing/playback canonicalizes paths.
23. **Routing is a publishable Android library.** `android/bluetooth-audio-router` owns device discovery, exact identities, communication-route confirmation, Bluetooth permission policy, route truth, and route-loss policy. It has no React Native or recorder dependency; consumers provide their recorder's actual routed-device ID.
24. **The app consumes, never duplicates, routing logic.** App model aliases and coordinator/diagnostics imports point to `com.robustbluetoothheadsetvoicenotes.router`; duplicate registry/controller/detector implementations were removed.
25. **Commit and CI validation are fail-closed.** The versioned pre-commit hook and GitHub workflow run JS checks plus library/app JVM tests, lint, AAR/local-publication smoke test, and APK assembly. The local hook fails when JDK 17/SDK 35 are absent; GitHub Actions provisions them. Caches remain project-local, and the ignored wrapper JAR is reconstructed from the pinned React Native Gradle plugin.
26. **Wrong-device capture pauses immediately; only unproven loss is debounced (refines 9 and 20).** Live Galaxy S25+ evidence (Samsung Voice Recorder, soundcore Liberty 5 Pro, HFP/SCO mSBC 16 kHz): when SCO drops mid-recording AudioFlinger re-patches the same live input stream to `AUDIO_DEVICE_IN_BUILTIN_MIC` within ~250 ms and audio keeps flowing, so a 1.5 s debounce would write ~1.5 s of phone-mic audio into a "Bluetooth" file. `RouteLossDetector.evaluate` now returns `RouteLossDecision` (`KeepRecording` / `PauseNow` / `Pending(untilMs)`): a known recorder-routed identity that is not the expected route (requested stable id; any `BUILTIN_MIC:` id for a null request) is `PauseNow` with no debounce; communication-only loss or an unknown (`null`) recorder route is `Pending` for 1500 ms then `PauseNow`; both good is `KeepRecording` and resets pending. Built-in-mic sessions are now watched (a Bluetooth device connecting mid-recording can move the input). `RecorderCoordinator.onRouteSignal` evaluates for both session kinds, pauses under the mutex on `PauseNow` (re-evaluated inside the lock), and re-checks right after start/resume. `AudioRecordEngine` additionally drops PCM from the routing callback until the coordinator calls `confirmRoute()` or pauses (PTS not advanced, so the span is absent, not silent). **Residual window:** the callback arrives after the re-patch, so PCM read between the re-patch and callback delivery (typically tens to a few hundred ms) can still be written; AudioRecord gating cannot reach it and `MediaRecorder` cannot be gated at all. Mid-recording user device switching was initially left unchanged here and is implemented by decision 27. Covered by `RouteLossDetectorTest`; the code was first written without a JDK/SDK, then compiled and exercised by CI (GitHub Actions run 48827946667 compiled everything and ran 47 JVM tests), but the behavior still needs Galaxy S25+ hardware validation (decision 14).

27. **Live device switching, early pause, auto-resume, flicker debounce (refines 9, 20, 26).** Defaults adopted by the orchestrator; each rule lives in one named place. **D1 mid-recording switch** (`RecorderCoordinator.switchInput`, rules in `RecorderRoutePolicy.planSwitch`): RECORDING pauses at once, requests the route (`router.select`), sets the engine's preferred input, confirms communication on the new device, resumes into the SAME file and then verifies the recorder-routed device; PAUSED (user pause) only re-routes and stays paused (recorder proof is taken at the next resume); PAUSED_ROUTE_LOST allows an explicit switch that resumes on the new device; same device is a no-op; unavailable device / missing BLUETOOTH_CONNECT / stereo-to-SCO are rejected before pausing. Failure or timeout leaves the session PAUSED (never resumes elsewhere) with `SWITCH_ROUTE_FAILED` and a truthful `RouteStatus`; the session's requested device changes only after verification. All under the coordinator mutex. A paused engine is no longer required to report a routed device before resuming (a stopped `AudioRecord` reports none): communication + availability are required, then the recorder route is proven after resume and the engine pauses again with `RESUME_ROUTE_NOT_VERIFIED` if it fails. **D1b auto-resume** (`RecorderRoutePolicy.shouldAutoResume`): only in PAUSED_ROUTE_LOST, only with `allowSameDeviceResume`, only for the session's own non-null stable id on an unavailable-to-available edge; the coordinator re-requests the route and resumes only after both layers confirm. Never onto a fallback device, never after a user pause, never for the phone-mic session; a JS fallback to the phone mic never triggers a switch. **D5 early pause:** for selected sessions, communication not confirmed on the requested device is `RouteLossDecision.PauseNow` with no debounce; `Pending` remains only for an unknown (null) recorder route with no wrong-device evidence. `canResumeSameDevice` is unchanged. `resolvePreferredInput` returns the built-in mic only for a null id (non-null unresolved id now fails fast with `DEVICE_UNAVAILABLE`). **D2 flicker debounce** (`src/deviceSelection.ts`, `REAPPEAR_DEBOUNCE_MS = 1000`): a stableId absent for less than 1000 ms is not a new connection (keeps connection order, does not override a manual pick; a flicker of the selected device restores it); absent >= 1000 ms it is new again and re-selects. The reducer is pure (`nowMs` in `DEVICES_UPDATED`) and reports `lastChange` (`new-connection` / `user` / `fallback` / `restore`) plus `changeSeq`; `src/switchDecision.ts` re-routes a live session only for `user` and `new-connection`. Tests: `RouteLossDetectorTest`, `RecorderRoutePolicyTest`, `deviceSelection.test.ts`, `switchDecision.test.ts`. CI run 48827946667 compiled this Kotlin and ran the JVM tests; the paused-recorder behavior (especially `MediaRecorder` after `setPreferredDevice` while paused) needs Galaxy S25+ validation.

28. **Hardening semantics (cancellation, stop-cancels-start, engine failure, service lifecycle, auto-resume retry).** Static review only: written without a JDK/SDK; CI must compile and run it, and hardware validation (decision 14) is still owed.
    - **Cancellation.** Every public `RecorderCoordinator` operation runs as an `async` in the coordinator's own process-level scope (the coordinator is a singleton in `RecorderSessionOwner`) under the mutex. Cancelling the *caller* (RN module scope in `invalidate()`, service scope) cancels only the wait: start/pause/resume/switch/stop run to completion, so audio mode, communication route, engine, file and phase cannot be left stuck. The `CancellationException` is rethrown to that caller (the RN module rethrows it and does not stop the service). Teardown (`teardownSession`) runs under `NonCancellable`; any other throwable inside an operation ends the session with `terminateWithError` (engine finalized-or-discarded, route cleared, phase ERROR). `CommunicationRouteController.requestRoute` restores the audio mode, clears the pending communication device and removes its listener on Timeout/RequestRejected/DeviceUnavailable and on cancellation; requests are serialized by their own mutex, completion is one atomic `CompletableDeferred`, and the mode is still saved once per session and restored by `clear()`.
    - **stop() cancels start.** `stop()` first cancels any in-flight start/switch/resume and the auto-resume loop (it does not queue behind `router.select`'s 8 s or the 3 s recorder verification), then performs the cleanup under the mutex. A cancelled start tears down its engine, route and partial file itself and returns ERROR `START_CANCELLED` to its caller; stop then ends in IDLE. A resume cancelled after the engine resumed but before the route was proven re-pauses the engine first.
    - **Engine failure.** `RecordingEngine.setFailureListener` (default no-op). `AudioRecordEngine`'s pump never lets an exception escape; it stores it, stops, and reports once. `MediaRecorderEngine` reports `OnErrorListener`. The coordinator answers with ERROR `ENGINE_FAILED`: the engine is finalized and the file kept only if finalization succeeded, otherwise deleted. `AudioRecordEngine.stop()` joins the worker for at most 6 s and never frees the codec/muxer while the worker may use it (a wedged worker releases them itself when it exits). `stop()` throws when the file is not valid (muxer never started: recording too short; muxer failed to finalize); the coordinator deletes the file and returns IDLE with `STOP_FAILED`. A failed `pause()` is unrecoverable (the engine may still be capturing): the engine is stopped and finalized, phase ERROR `PAUSE_FAILED`. Failed `resume()` is ERROR `RESUME_FAILED` by the same rule. Partial `prepare()` failures release every resource that was created.
    - **Service lifecycle.** `onDestroy` no longer blocks the main thread: it asks the coordinator for a non-blocking `requestStop()` (only when a session is active). The service wraps `startForeground` (SecurityException, `ForegroundServiceStartNotAllowedException`), logs, reports `FOREGROUND_SERVICE_FAILED` through the coordinator and stops itself. It stops itself (stopForeground + stopSelf) when the live phase is IDLE or ERROR (ignoring the state replayed at registration), and posts a non-ongoing error notification for ERROR. Explicit stop is unchanged.
    - **Auto-resume retry (G4, refines 27 D1b).** The unavailable-to-available edge triggers one verified resume attempt. If route confirmation fails while the session is still PAUSED_ROUTE_LOST and its device is still listed, `RecorderRoutePolicy.autoResumeRetryDelayMs` schedules up to 3 retries after 1 s, 2 s, 4 s. Any user pause/resume/switch, stop, device removal, or a newer edge ends or replaces the loop. A successful user pause/resume/switch/stop, or a no-op switch, clears a stale `errorCode`/`errorMessage` (G6).
    - **Tests.** Library: `AudioDeviceIdentityTest`, `CommunicationRouteControllerTest` (mocked `AudioManager`, injected `Executor`). App: retry/G6 cases in `RecorderRoutePolicyTest`. The coordinator, engines and service need an Android runtime and are not unit tested.
