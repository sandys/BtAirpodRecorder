import {controlStates, deviceNameFor, describeStatus, displayElapsedMs, pausedReason} from '../src/recordStatus';
import {AudioDeviceKind, RecorderStatePhase as Phase} from '../src/types';
import type {AudioDeviceIdentity, RecorderEvent, RecorderState} from '../src/types';

const state = (phase: Phase, extra: Partial<RecorderState> = {}, requested: string | null = null): RecorderState => ({
  phase,
  engine: null,
  route: {
    requestedStableId: requested,
    communicationStableId: null,
    recorderRoutedStableId: null,
    verifiedOnRequestedDevice: false,
    awaitingCommunicationConfirmation: false,
  },
  outputFilePath: null,
  elapsedMs: 0,
  errorCode: null,
  errorMessage: null,
  ...extra,
});
const BUDS: AudioDeviceIdentity = {
  stableId: 'BLUETOOTH_SCO:AA', androidDeviceId: 1, productName: 'Buds A', kind: AudioDeviceKind.BLUETOOTH_SCO,
  isSource: true, isSink: true, isCommunicationCapable: true, address: null, sampleRates: [], channelCounts: [],
};
const ev = (reason: string, type: RecorderEvent['type'] = 'PAUSE'): RecorderEvent => ({
  id: reason, timeMs: 1, uptimeMs: 1, type, severity: 'warning', reason, message: '', sessionId: null,
  phaseBefore: null, phaseAfter: null, requestedStableId: BUDS.stableId, requestedName: 'Buds A',
  communicationStableId: null, recorderRoutedStableId: null, deviceStableId: null, deviceName: null,
  deviceKind: null, extra: {recorderName: 'Phone microphone'},
});
const base = {available: [BUDS], events: [] as RecorderEvent[], savedName: null, notice: null};

describe('controlStates', () => {
  it('maps every phase', () => {
    const rows: Array<[Phase | null, boolean, boolean, boolean, boolean]> = [
      // phase, canStart, canPause, canResume, canFinish
      [null, true, false, false, false],
      [Phase.IDLE, true, false, false, false],
      [Phase.PREPARING, false, false, false, false],
      [Phase.AWAITING_ROUTE, false, false, false, false],
      [Phase.RECORDING, false, true, false, true],
      [Phase.PAUSED, false, false, true, true],
      [Phase.PAUSED_ROUTE_LOST, false, false, true, true],
      [Phase.STOPPING, false, false, false, false],
      [Phase.ERROR, true, false, false, false],
    ];
    for (const [phase, start, pause, resume, finish] of rows) {
      const c = controlStates(phase);
      expect([phase, c.canStart, c.canPause, c.canResume, c.canFinish]).toEqual([phase, start, pause, resume, finish]);
      expect(c.showResume).toBe(resume);
    }
    expect(controlStates(Phase.IDLE, true).canStart).toBe(false); // start request in flight
  });
});

describe('describeStatus', () => {
  it('uses plain language per phase', () => {
    expect(describeStatus({...base, state: null}).text).toBe('Ready');
    expect(describeStatus({...base, state: state(Phase.IDLE)}).text).toBe('Ready');
    expect(describeStatus({...base, state: state(Phase.PREPARING)}).text).toBe('Getting ready\u2026');
    expect(describeStatus({...base, state: state(Phase.RECORDING, {}, BUDS.stableId)}).text).toBe('Recording on Buds A');
    expect(describeStatus({...base, state: state(Phase.RECORDING)}).text).toBe('Recording on Phone microphone');
    expect(describeStatus({...base, state: state(Phase.PAUSED)}).text).toBe('Paused');
    expect(describeStatus({...base, state: state(Phase.STOPPING)}).text).toBe('Saving\u2026');
  });

  it('shows the reason of the latest route-loss pause, never of a user pause', () => {
    const text = describeStatus({
      ...base,
      state: state(Phase.PAUSED_ROUTE_LOST),
      events: [ev('USER_PAUSE'), ev('RECORDER_ON_WRONG_DEVICE'), ev('COMMUNICATION_ROUTE_LOST')],
    }).text;
    expect(text).toBe('Paused: recording input moved to Phone microphone while Buds A was selected');
    expect(pausedReason([])).toBe('Paused: the recording input was lost');
    expect(describeStatus({...base, state: state(Phase.PAUSED), events: [ev('RECORDER_ON_WRONG_DEVICE')]}).text)
      .toBe('Paused');
  });

  it('reports saved recordings, notices and errors', () => {
    expect(describeStatus({...base, state: state(Phase.IDLE), savedName: 'Today 14:05'}).text)
      .toBe('Saved Today 14:05');
    const notice = describeStatus({...base, state: state(Phase.IDLE), notice: 'Microphone access is needed'});
    expect(notice).toEqual({text: 'Microphone access is needed', tone: 'error'});
    expect(describeStatus({...base, state: state(Phase.ERROR, {errorCode: 'X', errorMessage: 'codec died'})}))
      .toEqual({text: 'Recording problem: codec died', tone: 'error'});
    expect(describeStatus({...base, state: state(Phase.ERROR, {errorCode: 'START_FAILED'})}).text)
      .toBe('Recording problem (START_FAILED). Try again.');
  });
});

describe('deviceNameFor / displayElapsedMs', () => {
  it('resolves names', () => {
    expect(deviceNameFor(null, [])).toBe('Phone microphone');
    expect(deviceNameFor(BUDS.stableId, [BUDS])).toBe('Buds A');
    expect(deviceNameFor('gone', [BUDS])).toBe('the selected input');
  });

  it('ticks locally only while RECORDING', () => {
    expect(displayElapsedMs(Phase.RECORDING, 5000, 1000, 3500)).toBe(7500);
    expect(displayElapsedMs(Phase.PAUSED, 5000, 1000, 3500)).toBe(5000);
    expect(displayElapsedMs(Phase.IDLE, 0, 1000, 3500)).toBe(0);
    expect(displayElapsedMs(Phase.RECORDING, 5000, 4000, 3500)).toBe(5000); // clock skew never goes backwards
  });
});
