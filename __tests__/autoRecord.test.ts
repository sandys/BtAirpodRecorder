import {decideAutoRecord, isSessionActive} from '../src/autoRecord';
import type {AutoRecordInput} from '../src/autoRecord';
import {RecorderStatePhase as Phase} from '../src/types';

const base: AutoRecordInput = {
  enabled: true,
  settingsLoaded: true,
  ready: true,
  openId: 1,
  handledOpenId: 0,
  phase: Phase.IDLE,
  recordAudioGranted: true,
  bluetoothConnectGranted: true,
  selectionNeedsBluetooth: false,
};
const decide = (patch: Partial<AutoRecordInput> = {}) => decideAutoRecord({...base, ...patch});

describe('decideAutoRecord', () => {
  it('starts when enabled, idle and permitted', () => {
    expect(decide()).toEqual({action: 'start'});
  });

  it('does nothing when the setting is off (the default), and consumes the open', () => {
    expect(decide({enabled: false})).toEqual({action: 'none', reason: 'disabled'});
  });

  it('waits for settings, the first refresh and the native state; never decides on defaults', () => {
    expect(decide({settingsLoaded: false})).toEqual({action: 'wait'});
    expect(decide({ready: false})).toEqual({action: 'wait'});
    expect(decide({phase: null})).toEqual({action: 'wait'});
    expect(decide({recordAudioGranted: null})).toEqual({action: 'wait'});
    expect(decide({selectionNeedsBluetooth: true, bluetoothConnectGranted: null})).toEqual({action: 'wait'});
  });

  it('prompts instead of starting when a permission is missing', () => {
    expect(decide({recordAudioGranted: false})).toEqual({action: 'prompt', missing: ['microphone']});
    // Bluetooth permission only matters when the selected input is a Bluetooth device.
    expect(decide({bluetoothConnectGranted: false})).toEqual({action: 'start'});
    expect(decide({selectionNeedsBluetooth: true, bluetoothConnectGranted: false}))
      .toEqual({action: 'prompt', missing: ['nearby-devices']});
    expect(decide({recordAudioGranted: false, selectionNeedsBluetooth: true, bluetoothConnectGranted: false}))
      .toEqual({action: 'prompt', missing: ['microphone', 'nearby-devices']});
  });

  it('never starts while a session is active', () => {
    for (const phase of [Phase.PREPARING, Phase.AWAITING_ROUTE, Phase.RECORDING, Phase.PAUSED,
      Phase.PAUSED_ROUTE_LOST, Phase.STOPPING]) {
      expect(decide({phase})).toEqual({action: 'none', reason: 'session-active'});
      expect(isSessionActive(phase)).toBe(true);
    }
    expect(isSessionActive(Phase.IDLE)).toBe(false);
    expect(isSessionActive(Phase.ERROR)).toBe(false);
    expect(decide({phase: Phase.ERROR})).toEqual({action: 'start'});
  });

  it('decides once per open: a handled open is never started again, a new open is', () => {
    expect(decide({openId: 1, handledOpenId: 1})).toEqual({action: 'none', reason: 'already-handled'});
    expect(decide({openId: 2, handledOpenId: 1})).toEqual({action: 'start'});
    // Even with everything else permitting, an old open stays handled (e.g. after Finish).
    expect(decide({openId: 3, handledOpenId: 5})).toEqual({action: 'none', reason: 'already-handled'});
  });
});
