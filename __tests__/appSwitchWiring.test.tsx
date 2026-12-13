/**
 * Component-level test of the live-input-switch wiring in App.tsx.
 * The native bridge module is mocked; App itself, the selection reducer and the
 * switch hook are real. Events are delivered like the native emitter would.
 */
import React from 'react';
import {act, create} from 'react-test-renderer';
import type {ReactTestRenderer} from 'react-test-renderer';
import App from '../App';
import * as Bridge from '../src/RobustBluetoothHeadsetVoiceNotes';
import {AudioDeviceKind, RecorderStatePhase as Phase} from '../src/types';
import type {AudioDeviceIdentity, RecorderEvent, RecorderState} from '../src/types';

type Listener = (payload: unknown) => void;
// Created inside the (hoisted) jest.mock factory and read back through the mocked module.
interface Control {
  listeners: Record<string, Set<Listener>>;
  api: Record<string, jest.Mock>;
  devices: AudioDeviceIdentity[];
  state: RecorderState;
  events: RecorderEvent[];
}
const ctl = (): Control => (Bridge as unknown as {__ctl: Control}).__ctl;

jest.mock('../src/RobustBluetoothHeadsetVoiceNotes', () => {
  const {RECORDER_EVENT} = jest.requireActual('../src/types');
  const diagnostics = {
    audioMode: 'MODE_NORMAL',
    activeRecordingConfigCount: 0,
    availableCommunicationDeviceIds: [],
    effects: {
      noiseSuppressorAvailable: false,
      acousticEchoCancelerAvailable: false,
      automaticGainControlAvailable: false,
      noiseSuppressorEnabled: false,
      acousticEchoCancelerEnabled: false,
      automaticGainControlEnabled: false,
    },
    bluetoothConnectPermissionGranted: true,
    recordAudioPermissionGranted: true,
  };
  const control = {listeners: {}, api: {}, devices: [], state: null, events: []} as unknown as Control;
  const fn = (name: string, impl: () => unknown) => {
    control.api[name] = jest.fn(impl);
    return control.api[name];
  };
  return {
    __ctl: control,
    RECORDER_EVENT,
    RobustBluetoothHeadsetVoiceNotes: {
      listCommunicationDevices: fn('listCommunicationDevices', async () => control.devices),
      listInputDevices: fn('listInputDevices', async () => control.devices),
      listOutputDevices: fn('listOutputDevices', async () => []),
      getDiagnostics: fn('getDiagnostics', async () => diagnostics),
      getState: fn('getState', async () => control.state),
      listRecordings: fn('listRecordings', async () => []),
      switchInput: fn('switchInput', async () => control.state),
      requestPermissions: fn('requestPermissions', async () => diagnostics),
      startRecording: fn('startRecording', async () => control.state),
      pauseRecording: fn('pauseRecording', async () => control.state),
      resumeRecording: fn('resumeRecording', async () => control.state),
      stopRecording: fn('stopRecording', async () => control.state),
      playRecording: fn('playRecording', async () => undefined),
      stopPlayback: fn('stopPlayback', async () => undefined),
      deleteRecording: fn('deleteRecording', async () => undefined),
      getSettings: fn('getSettings', async () => null),
      setSettings: fn('setSettings', async () => undefined),
      getEventLog: fn('getEventLog', async () => control.events),
      clearEventLog: fn('clearEventLog', async () => {
        control.events = [];
      }),
    },
    RobustBluetoothHeadsetVoiceNotesEvents: {
      addListener: (event: string, listener: Listener) => {
        (control.listeners[event] ??= new Set()).add(listener);
        return {remove: () => control.listeners[event]?.delete(listener)};
      },
    },
  };
});

const SCO = (id: string, name: string): AudioDeviceIdentity => ({
  stableId: `BLUETOOTH_SCO:${id}`,
  androidDeviceId: 1,
  productName: name,
  kind: AudioDeviceKind.BLUETOOTH_SCO,
  isSource: true,
  isSink: true,
  isCommunicationCapable: true,
  address: null,
  sampleRates: [],
  channelCounts: [],
});
const A = SCO('A', 'Buds A');
const B = SCO('B', 'Headset B');

function recorderState(phase: Phase, requested: string | null): RecorderState {
  return {
    phase,
    engine: null,
    route: {
      requestedStableId: requested,
      communicationStableId: null,
      recorderRoutedStableId: null,
      verifiedOnRequestedDevice: phase === Phase.RECORDING,
      awaitingCommunicationConfirmation: false,
    },
    outputFilePath: null,
    elapsedMs: 0,
    errorCode: null,
    errorMessage: null,
  };
}

async function flush(): Promise<void> {
  await act(async () => {
    for (let i = 0; i < 8; i += 1) {
      await Promise.resolve();
    }
  });
}

async function emit(event: string, payload: unknown): Promise<void> {
  await act(async () => {
    ctl().listeners[event]?.forEach(listener => listener(payload));
  });
  await flush();
}

const DEVICES_CHANGED = 'RobustBluetoothHeadsetVoiceNotes:devicesChanged';
const STATE_CHANGED = 'RobustBluetoothHeadsetVoiceNotes:stateChanged';

async function setPhase(phase: Phase, requested: string | null): Promise<void> {
  ctl().state = recorderState(phase, requested);
  await emit(STATE_CHANGED, ctl().state);
}

async function mount(devices: AudioDeviceIdentity[], state: RecorderState): Promise<ReactTestRenderer> {
  ctl().devices = devices;
  ctl().state = state;
  let renderer!: ReactTestRenderer;
  await act(async () => {
    renderer = create(<App />);
  });
  await flush();
  return renderer;
}

let renderer: ReactTestRenderer | undefined;
beforeEach(() => {
  Object.keys(ctl().listeners).forEach(key => delete ctl().listeners[key]);
  ctl().devices = [];
  ctl().events = [];
  ctl().state = recorderState(Phase.IDLE, null);
});
afterEach(() => {
  act(() => renderer?.unmount());
  renderer = undefined;
  Object.values(ctl().api).forEach(m => m.mockClear());
});

describe('App live input switch wiring', () => {
  it('calls switchInput once with the new stableId when a device connects while RECORDING', async () => {
    renderer = await mount([A], recorderState(Phase.RECORDING, A.stableId));
    expect(ctl().api.switchInput).not.toHaveBeenCalled(); // adopting the live session is not a switch

    ctl().devices = [A, B];
    ctl().state = recorderState(Phase.RECORDING, B.stableId); // result of the switch
    await emit(DEVICES_CHANGED, [A, B]);

    expect(ctl().api.switchInput).toHaveBeenCalledTimes(1);
    expect(ctl().api.switchInput).toHaveBeenCalledWith(B.stableId, 'new-connection');

    // Later unrelated refreshes / state events never repeat the call.
    await emit(STATE_CHANGED, recorderState(Phase.RECORDING, B.stableId));
    await emit(DEVICES_CHANGED, [A, B]);
    expect(ctl().api.switchInput).toHaveBeenCalledTimes(1);
  });

  it('does not switch on a fallback (the selected device disconnects)', async () => {
    renderer = await mount([A], recorderState(Phase.RECORDING, A.stableId));
    ctl().devices = [];
    await emit(DEVICES_CHANGED, []); // A gone -> selection falls back to the phone mic
    await setPhase(Phase.PAUSED_ROUTE_LOST, A.stableId);
    expect(ctl().api.switchInput).not.toHaveBeenCalled();
  });

  it('applies a pick made during AWAITING_ROUTE once the session is RECORDING, exactly once', async () => {
    renderer = await mount([A, B], recorderState(Phase.IDLE, null)); // B auto-selected (newest)
    await setPhase(Phase.AWAITING_ROUTE, A.stableId); // session started on A

    // User picks B (differs from the session's A) while still awaiting the route.
    const root = renderer.root;
    const selector = root.find(n => typeof n.props.accessibilityLabel === 'string' &&
      n.props.accessibilityLabel.startsWith('Audio input') && typeof n.props.onPress === 'function');
    await act(async () => selector.props.onPress());
    const row = root.find(n => n.props.accessibilityLabel === 'Headset B, Bluetooth' &&
      typeof n.props.onPress === 'function');
    await act(async () => row.props.onPress());
    await flush();
    expect(ctl().api.switchInput).not.toHaveBeenCalled(); // not live yet: stays pending

    ctl().state = recorderState(Phase.RECORDING, B.stableId); // result of the switch
    await setPhase(Phase.RECORDING, A.stableId);
    expect(ctl().api.switchInput).toHaveBeenCalledTimes(1);
    expect(ctl().api.switchInput).toHaveBeenCalledWith(B.stableId, 'user');

    await emit(STATE_CHANGED, recorderState(Phase.RECORDING, B.stableId));
    expect(ctl().api.switchInput).toHaveBeenCalledTimes(1);
  });
});
