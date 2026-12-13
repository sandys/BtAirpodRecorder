/**
 * Record tab (Standard mode): the three controls sit at the top, their enabled states follow the
 * recorder phase and they call the native start / pause / resume / stop. Also tab navigation,
 * status text, Recordings tab and Settings persistence. The bridge is mocked; App is real.
 */
import type {ReactTestRenderer} from 'react-test-renderer';
import {act} from 'react-test-renderer';
import * as Bridge from '../src/RobustBluetoothHeadsetVoiceNotes';
import {bridgeControl} from '../testUtils/bridgeMock';
import {emit, flush, isDisabled, switchByLabel, makeState, mountApp, press, pressableByLabel, textDump} from '../testUtils/render';
import {AudioDeviceKind, RecorderStatePhase as Phase} from '../src/types';
import type {AudioDeviceIdentity, RecorderEvent} from '../src/types';

jest.mock('../src/RobustBluetoothHeadsetVoiceNotes', () =>
  require('../testUtils/bridgeMock').createBridgeMock());

const ctl = () => bridgeControl(Bridge);
const STATE_CHANGED = 'RobustBluetoothHeadsetVoiceNotes:stateChanged';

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

let renderer: ReactTestRenderer | undefined;
beforeEach(() => {
  Object.keys(ctl().listeners).forEach(key => delete ctl().listeners[key]);
  ctl().devices = [];
  ctl().events = [];
  ctl().recordings = [];
  ctl().settingsJson = null;
  ctl().recordAudioGranted = true;
  ctl().bluetoothGranted = true;
  ctl().state = makeState(Phase.IDLE);
});
afterEach(() => {
  act(() => renderer?.unmount());
  renderer = undefined;
  Object.values(ctl().api).forEach(m => m.mockClear());
});

async function setPhase(phase: Phase, extra = {}): Promise<void> {
  ctl().state = makeState(phase, extra);
  await emit(ctl().listeners, STATE_CHANGED, ctl().state);
}

describe('Record tab, Standard mode', () => {
  it('is the default tab, with the input selector, three controls and the Event log entry', async () => {
    renderer = await mountApp();
    const text = textDump(renderer);
    expect(text).toContain('Event log');
    expect(text).toContain('Ready');
    expect(text).toContain('00:00');
    for (const label of ['Start recording', 'Pause recording', 'Finish recording']) {
      expect(pressableByLabel(renderer.root, label)).toBeDefined();
    }
    expect(pressableByLabel(renderer.root, /^Audio input: Phone microphone/)).toBeDefined();
    // Controls come before the Event log entry and the settings accordions are not on this tab.
    expect(text).not.toContain('Engine');
    expect(renderer.root.findAll(n => n.props.testID === 'big-record-button')).toHaveLength(0);
  });

  it('enables each control only in the phases where it applies', async () => {
    renderer = await mountApp();
    const root = renderer.root;
    const flags = () => ({
      record: !isDisabled(root, 'Start recording'),
      pause: (() => { try { return !isDisabled(root, 'Pause recording'); } catch { return null; } })(),
      resume: (() => { try { return !isDisabled(root, 'Resume recording'); } catch { return null; } })(),
      finish: !isDisabled(root, 'Finish recording'),
    });

    expect(flags()).toEqual({record: true, pause: false, resume: null, finish: false}); // IDLE
    await setPhase(Phase.RECORDING);
    expect(flags()).toEqual({record: false, pause: true, resume: null, finish: true});
    await setPhase(Phase.PAUSED);
    expect(flags()).toEqual({record: false, pause: null, resume: true, finish: true});
    await setPhase(Phase.PAUSED_ROUTE_LOST);
    expect(flags()).toEqual({record: false, pause: null, resume: true, finish: true});
    await setPhase(Phase.AWAITING_ROUTE);
    expect(flags()).toEqual({record: false, pause: false, resume: null, finish: false});
    await setPhase(Phase.ERROR, {errorCode: 'ENGINE_FAILED', errorMessage: 'codec died'});
    expect(flags()).toEqual({record: true, pause: false, resume: null, finish: false});
    expect(textDump(renderer)).toContain('Recording problem: codec died');
  });

  it('calls native start, pause, resume and stop', async () => {
    renderer = await mountApp();
    const root = renderer.root;

    ctl().state = makeState(Phase.RECORDING);
    await press(root, 'Start recording');
    expect(ctl().api.requestPermissions).toHaveBeenCalledTimes(1);
    expect(ctl().api.startRecording).toHaveBeenCalledTimes(1);
    expect(ctl().api.startRecording.mock.calls[0]?.[0]).toMatchObject({selectedStableId: null, engine: 'MEDIA_RECORDER'});

    ctl().state = makeState(Phase.PAUSED);
    await press(root, 'Pause recording');
    expect(ctl().api.pauseRecording).toHaveBeenCalledTimes(1);
    expect(textDump(renderer)).toContain('Paused');

    ctl().state = makeState(Phase.RECORDING);
    await press(root, 'Resume recording');
    expect(ctl().api.resumeRecording).toHaveBeenCalledTimes(1);

    ctl().state = makeState(Phase.IDLE);
    await press(root, 'Finish recording');
    expect(ctl().api.stopRecording).toHaveBeenCalledTimes(1);
    expect(textDump(renderer)).toMatch(/Saved Today \d\d:\d\d/);
  });

  it('shows plain-language status with the device name, the paused reason and a running timer', async () => {
    ctl().devices = [BUDS];
    renderer = await mountApp();
    await setPhase(Phase.RECORDING, {requested: BUDS.stableId, elapsedMs: 65_000});
    expect(textDump(renderer)).toContain('Recording on Buds A');
    expect(textDump(renderer)).toContain('01:05');

    const pause: RecorderEvent = {
      id: 'e1', timeMs: Date.now(), uptimeMs: 1, type: 'PAUSE', severity: 'warning',
      reason: 'COMMUNICATION_ROUTE_LOST', message: '', sessionId: null, phaseBefore: null, phaseAfter: null,
      requestedStableId: BUDS.stableId, requestedName: 'Buds A', communicationStableId: null,
      recorderRoutedStableId: null, deviceStableId: null, deviceName: null, deviceKind: null,
      extra: {communicationName: 'Phone microphone'},
    };
    ctl().events = [pause];
    await emit(ctl().listeners, 'RobustBluetoothHeadsetVoiceNotes:eventLogged', pause);
    await setPhase(Phase.PAUSED_ROUTE_LOST, {requested: BUDS.stableId, elapsedMs: 70_000});
    expect(textDump(renderer)).toContain('Paused: Buds A is no longer the active communication device');
  });

  it('explains a denied microphone permission instead of silently doing nothing', async () => {
    ctl().recordAudioGranted = false;
    renderer = await mountApp();
    await press(renderer.root, 'Start recording');
    expect(ctl().api.startRecording).not.toHaveBeenCalled();
    expect(textDump(renderer)).toContain('Microphone access is needed to record');
  });
});

describe('Recordings tab', () => {
  it('lists newest first with human names, size and duration, and deletes after confirmation', async () => {
    const now = new Date();
    const at = (daysAgo: number, h: number, m: number) =>
      new Date(now.getFullYear(), now.getMonth(), now.getDate() - daysAgo, h, m).getTime();
    ctl().recordings = [
      {name: 'old.m4a', path: '/r/old.m4a', sizeBytes: 500_000, modifiedAtMs: at(10, 8, 0)},
      {name: 'b.m4a', path: '/r/b.m4a', sizeBytes: 1_234_567, modifiedAtMs: at(0, 14, 5), durationMs: 125_000},
      {name: 'a.m4a', path: '/r/a.m4a', sizeBytes: 2_000_000, modifiedAtMs: at(1, 9, 12)},
    ];
    renderer = await mountApp();
    await press(renderer.root, 'Recordings tab');
    const text = textDump(renderer);
    expect(text).toContain('Today 14:05');
    expect(text).toContain('Yesterday 09:12');
    expect(text).toContain('02:05 \u00B7 1.2 MB');
    expect(text).toContain('2.0 MB');
    expect(text).not.toContain('b.m4a');
    expect(text.indexOf('Today 14:05')).toBeLessThan(text.indexOf('Yesterday 09:12'));
    expect(text.indexOf('Yesterday 09:12')).toBeLessThan(text.indexOf('0.5 MB'));

    await press(renderer.root, 'Play recording Today 14:05');
    expect(ctl().api.playRecording).toHaveBeenCalledWith('/r/b.m4a');
    await press(renderer.root, 'Stop playing Today 14:05');
    expect(ctl().api.stopPlayback).toHaveBeenCalledTimes(1);

    await press(renderer.root, 'Delete recording Today 14:05');
    expect(ctl().api.deleteRecording).not.toHaveBeenCalled();
    expect(textDump(renderer)).toContain('Delete recording?');
    await press(renderer.root, 'Cancel delete');
    expect(ctl().api.deleteRecording).not.toHaveBeenCalled();
    await press(renderer.root, 'Delete recording Today 14:05');
    await press(renderer.root, 'Confirm delete recording');
    expect(ctl().api.deleteRecording).toHaveBeenCalledWith('/r/b.m4a');
    await flush();
    expect(textDump(renderer)).not.toContain('Today 14:05');
  });

  it('shows an empty state', async () => {
    renderer = await mountApp();
    await press(renderer.root, 'Recordings tab');
    expect(textDump(renderer)).toContain('No recordings yet');
  });
});

describe('Settings tab', () => {
  it('shows the auto-record switch first (off) and persists it with setSettings', async () => {
    renderer = await mountApp();
    await press(renderer.root, 'Settings tab');
    const text = textDump(renderer);
    expect(text).toContain('Start recording when the app opens');
    expect(text.indexOf('Start recording when the app opens')).toBeLessThan(text.indexOf('Engine'));
    expect(text).toContain('Diagnostics');
    expect(text).toContain('Three-stage route truth');
    const sw = switchByLabel(renderer.root, 'Start recording when the app opens');
    expect(sw.props.value).toBe(false);
    expect(ctl().api.setSettings).not.toHaveBeenCalled(); // loading defaults is not a change

    await act(async () => sw.props.onValueChange(true));
    await flush();
    expect(ctl().api.setSettings).toHaveBeenCalledTimes(1);
    expect(JSON.parse(ctl().settingsJson ?? '{}')).toMatchObject({version: 1, autoRecordOnOpen: true});
  });

  it('loads persisted settings at startup and persists recording options too', async () => {
    ctl().settingsJson = JSON.stringify({autoRecordOnOpen: false, recording: {sampleRate: 16000}});
    renderer = await mountApp();
    await press(renderer.root, 'Settings tab');
    expect(textDump(renderer)).toContain('16000');
    expect(ctl().api.setSettings).not.toHaveBeenCalled();

    const accordion = renderer.root.findAll(
      n => typeof n.props.onPress === 'function' &&
        n.findAll(c => c.children.includes('Route-loss policy')).length > 0,
    )[0];
    await act(async () => accordion?.props.onPress());
    const sw = switchByLabel(renderer.root, /^verified same-device resume ON/);
    await act(async () => sw.props.onValueChange(false));
    await flush();
    expect(ctl().api.setSettings).toHaveBeenCalledTimes(1);
    expect(JSON.parse(ctl().settingsJson ?? '{}').recording).toMatchObject({
      sampleRate: 16000,
      allowSameDeviceResume: false,
      engine: 'MEDIA_RECORDER',
    });
  });
});
