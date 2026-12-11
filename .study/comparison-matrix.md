# Comparison matrix

| Behavior | Samsung Voice Recorder | Bluetooth Voice Recorder 1.0 | Bluetooth & Headphone Recorder 122 | 0alex APK | Production decision |
|---|---|---|---|---|---|
| Bluetooth permission | Optional feature-scoped `BLUETOOTH_CONNECT` | Requests CONNECT + SCAN with microphone | Requests CONNECT; also carries SCAN/storage | RECORD_AUDIO confirmed; Bluetooth details unresolved | CONNECT only when Bluetooth used; no SCAN |
| A2DP vs input | Explicit type 8 vs type 7 tracking | Treats A2DP-on as reason to start SCO | UI accepts 7/8/26 as Bluetooth; route helper accepts 7/26 | Unknown | Separate output/input/communication lists; A2DP never selectable input |
| Device detection | HEADSET proxy + active priority device + callbacks | `A2DP on || SCO available off call` | Finds and displays product name | Unknown | Normalize stable device identities |
| UI selection reaches route | Vendor active device | No selection | Preferred address is stored, but route helper chooses first 7/26 | Unknown | Carry exact selected identity end-to-end |
| Route request | Voice-recognition SCO, fallback legacy SCO | Legacy `startBluetoothSco` | `setCommunicationDevice` on API 31+ | Unknown | `setCommunicationDevice` |
| Wait for route | Yes, profile/audio callbacks and delay/retry | No | No; trusts Boolean return | Unknown | Await matching communication callback with timeout |
| Recorder preference | OEM orchestration | None | None | Unknown | `setPreferredDevice` |
| Actual route proof | Multiple vendor checks | None | None | Unknown | Mandatory recorder `getRoutedDevice` match |
| Bluetooth truth source | Separate connected/record-by-SCO/address states | Adapter/capability Boolean | Device availability; even preserved after route failure | Unknown | Availability, requested, communication, actual are separate |
| Route loss | Debounced pause/auto-resume | UI label only | Callback exists but active Boolean can suppress removal; no proven pause | Unknown | Debounced pause; same-device verified resume |
| Output | AAC/M4A, mono Bluetooth, nominal 48 kHz | Extensions/config mismatched | MediaRecorder formats with compatibility fallbacks | Unknown | AAC/M4A only |
| Cleanup | Stops exact route and unregisters | Partial | Clears communication device/restores mode | Unknown | Symmetric idempotent cleanup on every exit |

`Unknown` means evidence was insufficient, not that the behavior is absent.
