import {decideSelectionSwitch, isLiveSession} from '../src/switchDecision';
import type {SwitchDecisionInput} from '../src/switchDecision';
import {RecorderStatePhase} from '../src/types';

const A = 'BLUETOOTH_SCO:A';
const B = 'BLUETOOTH_SCO:B';

function input(over: Partial<SwitchDecisionInput>): SwitchDecisionInput {
  return {
    phase: RecorderStatePhase.RECORDING,
    sessionStableId: A,
    selectedStableId: B,
    lastChange: 'user',
    ...over,
  };
}

describe('decideSelectionSwitch', () => {
  it('switches on a user pick while recording', () => {
    expect(decideSelectionSwitch(input({}))).toEqual({action: 'switch', stableId: B, reason: 'user'});
  });

  it('switches on a genuinely new connection', () => {
    expect(decideSelectionSwitch(input({lastChange: 'new-connection'}))).toEqual({
      action: 'switch',
      stableId: B,
      reason: 'new-connection',
    });
  });

  it('supports switching to the phone mic (null)', () => {
    expect(decideSelectionSwitch(input({selectedStableId: null}))).toEqual({
      action: 'switch',
      stableId: null,
      reason: 'user',
    });
  });

  it('switches while PAUSED and PAUSED_ROUTE_LOST', () => {
    for (const phase of [RecorderStatePhase.PAUSED, RecorderStatePhase.PAUSED_ROUTE_LOST]) {
      expect(decideSelectionSwitch(input({phase})).action).toBe('switch');
    }
  });

  it('never switches for a disconnect fallback or a restore/adoption', () => {
    expect(decideSelectionSwitch(input({lastChange: 'fallback', selectedStableId: null})).action).toBe('none');
    expect(decideSelectionSwitch(input({lastChange: 'restore'})).action).toBe('none');
    expect(decideSelectionSwitch(input({lastChange: null})).action).toBe('none');
  });

  it('does nothing when the selection already equals the session device', () => {
    expect(decideSelectionSwitch(input({selectedStableId: A})).action).toBe('none');
    expect(decideSelectionSwitch(input({sessionStableId: null, selectedStableId: null})).action).toBe('none');
  });

  it('does nothing without a live session', () => {
    for (const phase of [
      null,
      RecorderStatePhase.IDLE,
      RecorderStatePhase.PREPARING,
      RecorderStatePhase.AWAITING_ROUTE,
      RecorderStatePhase.STOPPING,
      RecorderStatePhase.ERROR,
    ]) {
      expect(decideSelectionSwitch(input({phase})).action).toBe('none');
      expect(isLiveSession(phase)).toBe(false);
    }
  });
});
