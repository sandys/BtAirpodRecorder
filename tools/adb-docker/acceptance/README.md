# On-device acceptance harness

Verifies OUR app on the real phone with the same method used to study Samsung Voice Recorder:
`adb` + `dumpsys` (audio, media.audio_flinger, bluetooth_manager) + logcat assertions.
Python 3 stdlib only. Results go to `tools/adb-docker/logs/acceptance-<ts>/` (gitignored, MACs masked).

Status: the Python side is proven offline by replaying the Samsung captures and by synthetic S4/S8/S9 tests (`python3 -m unittest discover -s tools/adb-docker/acceptance`).
The Kotlin hook (`android/app/src/debug/**`) is **UNCOMPILED** (no JDK/SDK here) and the live runner has **never run against a phone**.

## Prerequisites
1. Debug APK built and installed: `com.robustbluetoothheadsetvoicenotes` (applicationId = namespace; no debug suffix).
   The hook lives only in the `debug` variant (`android/app/src/debug`). Release builds do not contain it.
2. adb-in-Docker up (`tools/adb-docker/setup.sh`, `verify.py`): container `adb-usb`, serial `RZCY30KJ5HR`.
3. Earbuds paired and connected (soundcore Liberty 5 Pro). Phone screen on and unlocked for the whole run.
4. The runner grants `RECORD_AUDIO`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS` with `pm grant`.

## Hook contract (debug build only)
Component: `com.robustbluetoothheadsetvoicenotes/com.robustbluetoothheadsetvoicenotes.debug.AcceptanceActivity`,
`exported=true` + `android:permission="android.permission.DUMP"`.

Why: `adb shell` is uid 2000 and cannot start `exported=false` components. DUMP is signature|privileged|development, held by
shell, grantable to no ordinary app, so only adb/system can launch it. An Activity (not a background broadcast) is used because
Android 12+/14+ blocks starting a microphone foreground service from the background; `am start` is exempt from background
activity start limits and the app is visible while the FGS starts and the recorder opens. The Activity finishes itself when the
command finished. Needs screen on + unlocked.

```
P=com.robustbluetoothheadsetvoicenotes
A=$P/com.robustbluetoothheadsetvoicenotes.debug.AcceptanceActivity
adb shell am start -W -n $A --es cmd devices --es cid c1
adb shell am start -W -n $A --es cmd start --es cid c2 --es stable_id 'BLUETOOTH_SCO:<addr>' \
        --es engine MEDIA_RECORDER --es audio_mode NORMAL --ei sample_rate 48000     # stable_id none = built-in mic
adb shell am start -W -n $A --es cmd pause  --es cid c3
adb shell am start -W -n $A --es cmd resume --es cid c4
adb shell am start -W -n $A --es cmd switch --es cid c7 --es stable_id 'BLUETOOTH_SCO:<addr>'   # none = built-in mic
adb shell am start -W -n $A --es cmd stop   --es cid c5
adb shell am start -W -n $A --es cmd state  --es cid c6
```
Optional start extras: `--es source MIC|VOICE_RECOGNITION|VOICE_COMMUNICATION|UNPROCESSED`, `--ei channels`, `--ei bitrate`.
`switch` calls `RecorderCoordinator.switchInput(stable_id)` (mid-recording re-route into the same file). A missing `stable_id` extra gives
`RESULT ok=false err=MISSING_STABLE_ID`; a returned state with a non-null `errorCode` (e.g. `SWITCH_ROUTE_FAILED`) gives `ok=false err=<code>`.
`start` checks `RECORD_AUDIO` first and reports `RESULT ok=false err=PERMISSION_DENIED` instead of starting the microphone foreground
service (which would crash without it). The runner `pm grant`s the permissions, so this only triggers if that grant failed.
It uses only `RecorderSessionOwner.get`, `RecorderCoordinator.start/pause/resume/switchInput/stop/addListener/state`,
`RecorderForegroundService.start/stop` (same order as the RN bridge) and a separate passive `BluetoothAudioRouter` for device snapshots.

Log tag `BtRecAcceptance`, lines `KIND key=value ...` (values have no spaces; `none` = absent):
`STATE seq phase requested comm recorder verified awaiting engine elapsed_ms err up_ms comm_dev mode`,
`CMD cid cmd ...`, `RESULT cid cmd ok phase err up_ms`, `DEVICE list=comm|input|output stable kind product android_id rates`,
`COMM kind`, `ROUTER comm_n input_n output_n`. `STATE` is dispatched via the coordinator's main-looper post, so its timestamp
is publish time + main-thread latency (usually ms).

## Commands
```
# live (needs phone + APK; prompts the operator for physical steps)
python3 tools/adb-docker/acceptance/run_acceptance.py live --scenarios S1,S2,S3,S4,S5,S6,S7,S8,S9 \
        [--max-bt-ms 3000] [--max-pause-ms 500] [--max-silence-ms 500] [--max-wrong-ms 500] [--max-resume-ms 15000] \
        [--s8-from bt|mic] [--manual-resume] [--engine AUDIO_RECORD] [--duration 10]
# offline replay of the Samsung captures (uid 10338)
python3 tools/adb-docker/acceptance/run_acceptance.py replay --target-uid 10338 --package com.sec.android.app.voicenote
# self-tests
python3 -m unittest discover -s tools/adb-docker/acceptance
```
Exit code of `live` is 1 if any scenario FAILs. Pollers sample `dumpsys media.audio_flinger` and `dumpsys audio` every
`--poll-interval` s (default 1.0; the real gap depends on dump latency over docker/adb and is not asserted), logcat is streamed
(`logcat -b all -T 1`, nothing cleared), `bluetooth_manager`/`audio_policy` are dumped before/after only.

## Scenarios and pass criteria
| ID | Drives | PASS when |
|----|--------|-----------|
| S1 | start BT session | AudioFlinger input patch for our track is `IN_BLUETOOTH_SCO_HEADSET`/`IN_BLE_HEADSET` within `--max-bt-ms` of track creation; snapshot input device for our uid is BT; every `STATE phase=RECORDING` has `verified=true` (and at least one); SCO codec/rates recorded (INFO) |
| S2 | same run | no `IN_BUILTIN_MIC` patch before the BT patch; leading digital silence (<= -85 dB in the 50 ms signal-power history after the BT patch) <= `--max-silence-ms`; start-to-SCO ms reported |
| S3 | earbuds into case | SCO->`BUILTIN_MIC` re-patch found, app logs `PAUSED_ROUTE_LOST`, wrong-device window (patch -> pause log) <= `--max-pause-ms` |
| S4 | earbuds out of case | resume refused while gone; the harness does NOT call `resume` after reconnect (auto-resume; `--manual-resume` restores the legacy retry loop and skips that check); after reconnect every `RECORDING` has `verified=true` and comm==recorder==requested; one stableId |
| S5 | built-in start, BT connects | starts on built-in mic; if input switches to BT the app leaves RECORDING within `--max-pause-ms`; no silent switch |
| S6 | stop (BT and built-in) | no live `RouteClient` for our uid, `mBtScoOnByApp` not newly true, audio mode and communication device equal to pre-run, no active record client, last state IDLE |
| S7 | NORMAL vs IN_COMMUNICATION | both reach BT input; table of device/source/flags/rate/effect chains/audio mode/mode owner/comm device/setMode events/telecom call-state change; advisory only |
| S8 | start on BT (`--s8-from bt`, default) or phone mic, hook `switch` to the other | after the `switch` CMD the app logs `PAUSED` then `RECORDING`; that `RECORDING` has `verified=true`, `requested` = the target (`none` = mic) and, for a BT target, `recorder` = target; `RESULT cmd=switch ok=true`; the AudioFlinger input patch for our uid (any track of the uid) moves to the target class (BT SCO/BLE or `IN_BUILTIN_MIC`); wrong-device window <= `--max-wrong-ms` (default 500); exactly ONE new `rec_*.m4a` after the run. Reported: `leave_to_patch_ms` (PAUSED log -> patch), `patch_to_resume_ms` (patch -> RECORDING log), `leave_to_resume_ms`, patch sequence |
| S9 | BT recording, earbuds into case then out, NO harness `resume` | `PAUSED_ROUTE_LOST` reached; zero harness `resume` CMDs after it; a `RECORDING` verified on the SAME stableId (comm==recorder==requested) within `--max-resume-ms` (default 15000) of the operator's "out of case" Enter press (0 if the app resumed before the press); NO `RECORDING` state at any time after the loss is unverified, on `BUILTIN_MIC:*`, or on another id |

## What is not automatable / known limits
- Physical steps (earbuds in/out of case, speaking) are operator prompts; their time is the Enter press (marks), not the physical event. AudioFlinger/logcat times are the authority for latencies.
- Digital silence at -90 dB can also be a user who has not started speaking; the operator confirms. Audio content/quality is not judged.
- Attributing AudioFlinger patches to our uid uses the thread's `AT::add` row for our uid until the next RELEASE patch on that thread; concurrent recorders on the same thread would blur this.
- `dumpsys media.audio_flinger` local logs are ring buffers: events older than a few minutes disappear; the poller unions snapshots.
- Route-loss policy (decision 26): a recorder routed to the wrong device pauses immediately (no debounce); only unproven loss is debounced 1.5 s. The S3/S5 default limit is therefore 500 ms (wrong-device window = re-patch -> pause log). Samsung measured 0.748 s, which FAILS this target by design.
- S5 relies on the coordinator watching built-in sessions (decision 26); it will FAIL if that regresses.
- Auto-resume exists (decision 27, D1b): only in `PAUSED_ROUTE_LOST`, only with `allowSameDeviceResume` (the hook's default `RecorderConfig` has it on), only for the session's own non-null stableId. S4/S9 therefore do not call `resume`; S4 `--manual-resume` is kept for comparison.
- S8 wrong-device window = (input patch moved to the new device BEFORE the PAUSED log) + (RECORDING logged BEFORE the patch reached the new device). STATE timestamps are publish time + main-thread latency, and patch timestamps are AudioFlinger's; both are on the device clock but jitter of tens of ms is expected. It is a bound on log ordering, not a measurement of captured audio.
- S8 "same file" is proven only by `rec_*.m4a` count (`ls /sdcard/Android/data/<pkg>/files` before/after; INCONCLUSIVE if the shell cannot list it). It does not prove gapless audio or that the one file contains both segments.
- S9: the time limit is measured from the operator's Enter press, which is later than the physical reconnect; the real reconnect->resume latency is therefore under-reported by the operator delay.
- The new scenarios and the `switch` hook have never run against a phone; only the synthetic tests (`test_switch_scenarios.py`) exercise the scenario logic.
- Telecom/call state uses `dumpsys telephony.registry` `mCallState=` values only.
- Screen must be on/unlocked; a secure lock cannot be dismissed by adb.
