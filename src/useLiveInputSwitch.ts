/**
 * Applies a device-selection change to a live recording session.
 * The decision is the pure `planLiveSwitch` (switchDecision.ts); this hook only
 * owns the bookkeeping (last evaluated changeSeq, in-flight flag) and re-runs the
 * evaluation when the session phase / requested device changes or a switch ends.
 */
import {useEffect, useRef, useState} from 'react';
import type {DeviceSelectionState} from './deviceSelection';
import {planLiveSwitch} from './switchDecision';
import type {RecorderStatePhase} from './types';

export interface LiveInputSwitchOptions {
  selection: Pick<DeviceSelectionState, 'selectedStableId' | 'lastChange' | 'changeSeq'>;
  phase: RecorderStatePhase | null;
  sessionStableId: string | null;
  /** Performs the native switch; must resolve/reject when the switch is finished. */
  perform: (stableId: string | null, reason: 'user' | 'new-connection') => Promise<unknown>;
}

export function useLiveInputSwitch(options: LiveInputSwitchOptions): void {
  const {selection, phase, sessionStableId} = options;
  const handledChangeSeq = useRef(selection.changeSeq);
  const inFlight = useRef(false);
  const mounted = useRef(true);
  const perform = useRef(options.perform);
  perform.current = options.perform;
  // Bumped when a switch settles so a change kept pending meanwhile is re-evaluated.
  const [settledCount, setSettledCount] = useState(0);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const {selectedStableId, lastChange, changeSeq} = selection;
  useEffect(() => {
    const plan = planLiveSwitch({
      selection: {selectedStableId, lastChange, changeSeq},
      handledChangeSeq: handledChangeSeq.current,
      phase,
      sessionStableId,
      inFlight: inFlight.current,
    });
    if (plan.consume) {
      handledChangeSeq.current = changeSeq;
    }
    if (plan.action !== 'switch') {
      return;
    }
    inFlight.current = true;
    const settle = () => {
      inFlight.current = false;
      if (mounted.current) {
        setSettledCount(count => count + 1);
      }
    };
    let started: Promise<unknown>;
    try {
      started = perform.current(plan.stableId, plan.reason);
    } catch (error) {
      started = Promise.reject(error);
    }
    started.then(settle, settle);
  }, [selectedStableId, lastChange, changeSeq, phase, sessionStableId, settledCount]);
}
