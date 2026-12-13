/**
 * Render test of the Event log entry point and screen in App.tsx (decision 29).
 * The native bridge is mocked (getEventLog / clearEventLog / eventLogged); App,
 * the hook and the screen are real.
 */
import React from 'react';
import {act, create} from 'react-test-renderer';
import type {ReactTestInstance, ReactTestRenderer} from 'react-test-renderer';
import App from '../App';
import * as Bridge from '../src/RobustBluetoothHeadsetVoiceNotes';
import {RecorderStatePhase as Phase} from '../src/types';
import type {RecorderEvent, RecorderState} from '../src/types';

type Listener = (payload: unknown) => void;
interface Control {
  listeners: Record<string, Set<Listener>>;
  api: Record<string, jest.Mock>;
  events: RecorderEvent[];
  state: RecorderState;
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
  const control = {listeners: {}, api: {}, events: [], state: null} as unknown as Control;
  const fn = (name: string, impl: () => unknown) => {
    control.api[name] = jest.fn(impl);
    return control.api[name];
  };
  return {
    __ctl: control,
    RECORDER_EVENT,
    RobustBluetoothHeadsetVoiceNotes: {
      listCommunicationDevices: fn('listCommunicationDevices', async () => []),
      listInputDevices: fn('listInputDevices', async () => []),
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

const EVENT_LOGGED = 'RobustBluetoothHeadsetVoiceNotes:eventLogged';
const BUDS = 'soundcore Liberty 5 Pro';
const BUDS_ID = 'BLUETOOTH_SCO:AA:BB';

let counter = 0;
function ev(partial: Partial<RecorderEvent> & Pick<RecorderEvent, 'type' | 'reason'>): RecorderEvent {
  counter += 1;
  return {
    id: `t${counter}`,
    timeMs: Date.now() + counter,
    uptimeMs: counter,
    severity: 'info',
    message: partial.reason,
    sessionId: null,
    phaseBefore: null,
    phaseAfter: null,
    requestedStableId: BUDS_ID,
    requestedName: BUDS,
    communicationStableId: null,
    recorderRoutedStableId: null,
    deviceStableId: null,
    deviceName: null,
    deviceKind: null,
    extra: {},
    ...partial,
  };
}

/** Gives a newest-first fixture list strictly decreasing timestamps (as native sends them). */
function newestFirst(...list: RecorderEvent[]): RecorderEvent[] {
  const base = Date.now();
  return list.map((e, i) => ({...e, timeMs: base - i * 1000}));
}

const idle: RecorderState = {
  phase: Phase.IDLE,
  engine: null,
  route: {
    requestedStableId: null,
    communicationStableId: null,
    recorderRoutedStableId: null,
    verifiedOnRequestedDevice: false,
    awaitingCommunicationConfirmation: false,
  },
  outputFilePath: null,
  elapsedMs: 0,
  errorCode: null,
  errorMessage: null,
};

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

async function mount(): Promise<ReactTestRenderer> {
  let renderer!: ReactTestRenderer;
  await act(async () => {
    renderer = create(<App />);
  });
  await flush();
  return renderer;
}

function pressable(root: ReactTestInstance, label: RegExp | string): ReactTestInstance {
  const matches = root.findAll(n => typeof n.props.onPress === 'function' &&
    typeof n.props.accessibilityLabel === 'string' &&
    (typeof label === 'string' ? n.props.accessibilityLabel === label : label.test(n.props.accessibilityLabel)));
  const first = matches[0];
  if (!first) {
    throw new Error(`no pressable matching ${String(label)}`);
  }
  return first;
}

async function press(root: ReactTestInstance, label: RegExp | string): Promise<void> {
  const target = pressable(root, label);
  await act(async () => target.props.onPress());
  await flush();
}

/** All rendered text (document order), one host Text string per line. */
const dump = (r: ReactTestRenderer): string =>
  r.root
    .findAll(n => (n.type as unknown) === 'Text')
    .flatMap(n => n.children.filter((c): c is string => typeof c === 'string'))
    .join('\n');

let renderer: ReactTestRenderer | undefined;
beforeEach(() => {
  Object.keys(ctl().listeners).forEach(key => delete ctl().listeners[key]);
  ctl().state = idle;
  ctl().events = [];
});
afterEach(() => {
  act(() => renderer?.unmount());
  renderer = undefined;
  Object.values(ctl().api).forEach(m => m.mockClear());
});

describe('Event log entry point and screen', () => {
  const wrongDevice = () => ev({
    type: 'PAUSE',
    reason: 'RECORDER_ON_WRONG_DEVICE',
    severity: 'warning',
    extra: {recorderName: 'Phone microphone'},
  });
  const autoResume = () => ev({type: 'RESUME', reason: 'AUTO_RESUME', extra: {pausedMs: '2100'}});
  const disconnected = () => ev({
    type: 'DEVICE',
    reason: 'DEVICE_DISCONNECTED',
    deviceName: BUDS,
    deviceKind: 'BLUETOOTH_SCO',
  });
  const failure = () => ev({type: 'ERROR', reason: 'ENGINE_FAILED', severity: 'error', message: 'codec died'});

  it('shows an always-visible, labelled entry and loads the history when opened', async () => {
    ctl().events = newestFirst(autoResume(), wrongDevice(), disconnected());
    renderer = await mount();
    expect(ctl().api.getEventLog).toHaveBeenCalled();
    const entry = pressable(renderer.root, /^Event log\./);
    expect(entry.props.accessibilityRole).toBe('button');
    expect(entry.props.accessibilityLabel).toContain('3 events recorded');
    expect(dump(renderer)).not.toContain('Auto-resumed on');

    await press(renderer.root, /^Event log\./);
    const screen = dump(renderer);
    expect(screen).toContain('Auto-resumed on soundcore Liberty 5 Pro after 2.1 s');
    expect(screen).toContain(
      'Paused: recording input moved to Phone microphone while soundcore Liberty 5 Pro was selected',
    );
    expect(screen).toContain('soundcore Liberty 5 Pro disconnected (Bluetooth)');
    // Newest first.
    expect(screen.indexOf('Auto-resumed on')).toBeLessThan(screen.indexOf('Paused: recording input moved'));
    expect(screen.indexOf('Paused: recording input moved')).toBeLessThan(screen.indexOf('disconnected (Bluetooth)'));
  });

  it('badges automatic pauses that happen after launch and clears the badge when viewed', async () => {
    let now = 1_000_000;
    const clock = jest.spyOn(Date, 'now').mockImplementation(() => now);
    try {
      renderer = await mount();
      expect(renderer.root.findAll(n => n.props.testID === 'event-log-badge')).toHaveLength(0);

      const pause = wrongDevice();
      pause.timeMs = now + 10;
      await emit(EVENT_LOGGED, pause);
      expect(renderer.root.findAll(n => n.props.testID === 'event-log-badge').length).toBeGreaterThan(0);
      expect(pressable(renderer.root, /^Event log\./).props.accessibilityLabel)
        .toContain('1 automatic pause since you last looked');

      now += 1000;
      await press(renderer.root, /^Event log\./);
      await press(renderer.root, 'Close event log');
      expect(renderer.root.findAll(n => n.props.testID === 'event-log-badge')).toHaveLength(0);
    } finally {
      clock.mockRestore();
    }
  });

  it('updates live while open and applies filters', async () => {
    ctl().events = newestFirst(disconnected());
    renderer = await mount();
    await press(renderer.root, /^Event log\./);
    expect(dump(renderer)).not.toContain('Auto-resumed on');

    await emit(EVENT_LOGGED, autoResume());
    await emit(EVENT_LOGGED, failure());
    let screen = dump(renderer);
    expect(screen).toContain('Auto-resumed on soundcore Liberty 5 Pro after 2.1 s');
    expect(screen).toContain('Recording engine failed');
    expect(screen).toContain('3 of 3 events');

    await press(renderer.root, 'Pauses & resumes filter');
    screen = dump(renderer);
    expect(screen).toContain('Auto-resumed on');
    expect(screen).not.toContain('Recording engine failed');
    expect(screen).not.toContain('disconnected (Bluetooth)');
    expect(screen).toContain('1 of 3 events');

    await press(renderer.root, 'Devices filter');
    screen = dump(renderer);
    expect(screen).toContain('disconnected (Bluetooth)');
    expect(screen).not.toContain('Auto-resumed on');

    await press(renderer.root, 'Errors filter');
    screen = dump(renderer);
    expect(screen).toContain('Recording engine failed');
    expect(screen).not.toContain('disconnected (Bluetooth)');

    await press(renderer.root, 'All filter');
    expect(dump(renderer)).toContain('3 of 3 events');
  });

  it('expands a row to show its details', async () => {
    const pause = wrongDevice();
    pause.recorderRoutedStableId = 'BUILTIN_MIC:x';
    pause.phaseBefore = 'RECORDING';
    pause.phaseAfter = 'PAUSED_ROUTE_LOST';
    ctl().events = newestFirst(pause);
    renderer = await mount();
    await press(renderer.root, /^Event log\./);
    expect(dump(renderer)).not.toContain('PAUSED_ROUTE_LOST');

    await press(renderer.root, /^\d\d:\d\d:\d\d\.\d{3}, Warning\./);
    const screen = dump(renderer);
    expect(screen).toContain('RECORDING \u2192 PAUSED_ROUTE_LOST');
    expect(screen).toContain('BUILTIN_MIC:x');
  });

  it('clears only after confirmation', async () => {
    ctl().events = newestFirst(autoResume());
    renderer = await mount();
    await press(renderer.root, /^Event log\./);

    await press(renderer.root, 'Clear event log');
    expect(ctl().api.clearEventLog).not.toHaveBeenCalled();
    expect(dump(renderer)).toContain('Delete all 1 event?');

    await press(renderer.root, 'Cancel clearing the event log');
    expect(ctl().api.clearEventLog).not.toHaveBeenCalled();
    expect(dump(renderer)).toContain('Auto-resumed on');

    await press(renderer.root, 'Clear event log');
    await press(renderer.root, 'Confirm clear event log');
    expect(ctl().api.clearEventLog).toHaveBeenCalledTimes(1);
    expect(dump(renderer)).toContain('No events recorded yet.');
  });
});
