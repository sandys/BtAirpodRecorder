/**
 * Auto mode ("Start recording when the app opens" ON): Shazam-style Record tab and the
 * once-per-open auto-start wiring (cold start, AppState foreground return). Bridge mocked; App real.
 */
import {Animated, AppState, AccessibilityInfo} from 'react-native';
import type {ReactTestRenderer} from 'react-test-renderer';
import {act} from 'react-test-renderer';
import * as Bridge from '../src/RobustBluetoothHeadsetVoiceNotes';
import {bridgeControl} from '../testUtils/bridgeMock';
import {emit, flush, isDisabled, makeState, mountApp, press, pressableByLabel, textDump} from '../testUtils/render';
import {AudioDeviceKind, RecorderStatePhase as Phase} from '../src/types';
import type {AudioDeviceIdentity} from '../src/types';

jest.mock('../src/RobustBluetoothHeadsetVoiceNotes', () =>
  require('../testUtils/bridgeMock').createBridgeMock());

const ctl = () => bridgeControl(Bridge);
const STATE_CHANGED = 'RobustBluetoothHeadsetVoiceNotes:stateChanged';
const AUTO_ON = JSON.stringify({autoRecordOnOpen: true});

const BUDS: AudioDeviceIdentity = {
  stableId: 'BLUETOOTH_SCO:AA',
  androidDeviceId: 1,
  productName: 'Buds A',
  kind: AudioDeviceKind.BLUETOOTH_SCO,
  isSource: true,
  isSink: true,
  isCommunicationCapable: true,
  address: null,
  sampleRates: [],
  channelCounts: [],
};

type AppStateHandler = (state: string) => void;
let appStateHandlers: AppStateHandler[] = [];
let renderer: ReactTestRenderer | undefined;

beforeEach(() => {
  appStateHandlers = [];
  jest.spyOn(AppState, 'addEventListener').mockImplementation(((_type: string, handler: AppStateHandler) => {
    appStateHandlers.push(handler);
    return {remove: () => { appStateHandlers = appStateHandlers.filter(h => h !== handler); }};
  }) as unknown as typeof AppState.addEventListener);
  Object.keys(ctl().listeners).forEach(key => delete ctl().listeners[key]);
  ctl().devices = [];
  ctl().events = [];
  ctl().recordings = [];
  ctl().settingsJson = AUTO_ON;
  ctl().recordAudioGranted = true;
  ctl().bluetoothGranted = true;
  ctl().state = makeState(Phase.IDLE);
  // A successful native start moves the session to RECORDING.
  ctl().api.startRecording.mockImplementation(async () => {
    ctl().state = makeState(Phase.RECORDING, {requested: null});
    return ctl().state;
  });
  ctl().api.stopRecording.mockImplementation(async () => {
    ctl().state = makeState(Phase.IDLE);
    return ctl().state;
  });
});
afterEach(() => {
  act(() => renderer?.unmount());
  renderer = undefined;
  jest.restoreAllMocks();
  Object.values(ctl().api).forEach(m => m.mockClear());
});

async function foreground(): Promise<void> {
  await act(async () => {
    appStateHandlers.forEach(h => h('background'));
    appStateHandlers.forEach(h => h('active'));
  });
  await flush();
}

describe('Record tab, Auto mode', () => {
  it('renders the big circular button with the same accessibility labels, and starts exactly once on open', async () => {
    ctl().state = makeState(Phase.IDLE);
    // Keep the session IDLE until we look, so the idle layout can be inspected first.
    ctl().api.startRecording.mockImplementation(async () => makeState(Phase.PREPARING));
    renderer = await mountApp();

    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
    expect(ctl().api.requestPermissions).not.toHaveBeenCalled(); // already granted: no prompt on auto-start
    expect(ctl().api.startRecording.mock.calls[0]?.[0]).toMatchObject({selectedStableId: null});
    expect(pressableByLabel(renderer.root, /^Audio input: Phone microphone/)).toBeDefined();
    expect(textDump(renderer)).toContain('Event log');
    expect(renderer.root.findAll(n => n.props.testID === 'big-record-button').length).toBeGreaterThan(0);

    // Later state events never start it again.
    await emit(ctl().listeners, STATE_CHANGED, makeState(Phase.RECORDING));
    await emit(ctl().listeners, STATE_CHANGED, makeState(Phase.IDLE));
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
  });

  it('shows the big idle button when nothing started it, with Pause and Finish disabled', async () => {
    ctl().settingsJson = JSON.stringify({autoRecordOnOpen: true});
    ctl().recordAudioGranted = false;
    renderer = await mountApp();
    const big = renderer.root.findAll(n => n.props.testID === 'big-record-button');
    expect(big.length).toBeGreaterThan(0);
    expect(pressableByLabel(renderer.root, 'Start recording')).toBeDefined();
    expect(isDisabled(renderer.root, 'Pause recording')).toBe(true);
    expect(isDisabled(renderer.root, 'Finish recording')).toBe(true);
  });

  it('does not start automatically when the setting is off', async () => {
    ctl().settingsJson = null;
    renderer = await mountApp();
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
    expect(renderer.root.findAll(n => n.props.testID === 'big-record-button')).toHaveLength(0);
  });

  it('never starts over an active session, nor after the user finishes it', async () => {
    ctl().state = makeState(Phase.RECORDING, {requested: null});
    renderer = await mountApp();
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
    await press(renderer.root, 'Finish recording');
    expect(ctl().api.stopRecording).toHaveBeenCalledTimes(1);
    await flush();
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
  });

  it('does not restart after Finish until the app is next opened (foreground return)', async () => {
    renderer = await mountApp();
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
    await press(renderer.root, 'Finish recording');
    await flush();
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);

    await foreground();
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(2);
    // A foreground return while recording does not start a second session.
    await foreground();
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(2);
  });

  it('shows a permission prompt instead of starting when the microphone is not allowed', async () => {
    ctl().recordAudioGranted = false;
    renderer = await mountApp();
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
    expect(textDump(renderer)).toContain('Permission needed to start recording automatically');

    ctl().recordAudioGranted = true; // user allows in the system dialog
    await press(renderer.root, 'Allow access and start recording');
    expect(ctl().api.requestPermissions).toHaveBeenCalledTimes(1);
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
    expect(textDump(renderer)).not.toContain('Permission needed to start recording automatically');
  });

  it('needs Nearby devices permission only when the selected input is Bluetooth', async () => {
    ctl().devices = [BUDS]; // a new connection is auto-selected
    ctl().bluetoothGranted = false;
    renderer = await mountApp();
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
    expect(textDump(renderer)).toContain('Nearby devices');
  });

  it('pulses while recording unless the system asks to reduce motion', async () => {
    const loop = jest.spyOn(Animated, 'loop');
    renderer = await mountApp();
    expect(loop).toHaveBeenCalled();
    act(() => renderer?.unmount());
    renderer = undefined;

    loop.mockClear();
    jest.spyOn(AccessibilityInfo, 'isReduceMotionEnabled').mockResolvedValue(true);
    ctl().api.startRecording.mockClear();
    ctl().state = makeState(Phase.IDLE);
    renderer = await mountApp();
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
    expect(loop).not.toHaveBeenCalled();
  });
});
