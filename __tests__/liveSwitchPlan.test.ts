import {planLiveSwitch} from '../src/switchDecision';
import type {LiveSwitchPlanInput} from '../src/switchDecision';
import {RecorderStatePhase as Phase} from '../src/types';

const A = 'BLUETOOTH_SCO:A';
const B = 'BLUETOOTH_SCO:B';

function plan(over: Partial<Omit<LiveSwitchPlanInput, 'selection'>> & {
  selection?: Partial<LiveSwitchPlanInput['selection']>;
} = {}) {
  const {selection, ...rest} = over;
  return planLiveSwitch({
    selection: {selectedStableId: B, lastChange: 'user', changeSeq: 2, ...selection},
    handledChangeSeq: 1,
    phase: Phase.RECORDING,
    sessionStableId: A,
    inFlight: false,
    ...rest,
  });
}

describe('planLiveSwitch', () => {
  it('switches on an unhandled user change in a live session', () => {
    expect(plan()).toEqual({action: 'switch', consume: true, stableId: B, reason: 'user'});
    expect(plan({selection: {lastChange: 'new-connection'}, phase: Phase.PAUSED}))
      .toEqual({action: 'switch', consume: true, stableId: B, reason: 'new-connection'});
    expect(plan({selection: {selectedStableId: null}}))
      .toEqual({action: 'switch', consume: true, stableId: null, reason: 'user'});
  });

  it('never switches for fallback or restore, but consumes the change', () => {
    expect(plan({selection: {lastChange: 'fallback'}})).toEqual({action: 'none', consume: true});
    expect(plan({selection: {lastChange: 'restore'}})).toEqual({action: 'none', consume: true});
  });

  it('ignores an already handled change without consuming', () => {
    expect(plan({handledChangeSeq: 2})).toEqual({action: 'none', consume: false});
  });

  it('keeps the change pending while the session is unknown, PREPARING or AWAITING_ROUTE', () => {
    for (const phase of [null, Phase.PREPARING, Phase.AWAITING_ROUTE]) {
      expect(plan({phase})).toEqual({action: 'none', consume: false});
    }
  });

  it('consumes without switching when there is no session to re-route', () => {
    for (const phase of [Phase.IDLE, Phase.STOPPING, Phase.ERROR]) {
      expect(plan({phase})).toEqual({action: 'none', consume: true});
    }
  });

  it('keeps the change pending while a switch is in flight (no duplicate call)', () => {
    expect(plan({inFlight: true})).toEqual({action: 'none', consume: false});
  });

  it('evaluates a pending change against the session device once it is live', () => {
    // pick during AWAITING_ROUTE for the device the session already uses -> no-op
    expect(plan({phase: Phase.AWAITING_ROUTE})).toEqual({action: 'none', consume: false});
    expect(plan({phase: Phase.RECORDING, sessionStableId: B}))
      .toEqual({action: 'none', consume: true});
  });
});
