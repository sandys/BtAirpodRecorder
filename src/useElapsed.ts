import {useEffect, useRef, useState} from 'react';
import {displayElapsedMs} from './recordStatus';
import {RecorderStatePhase} from './types';
import type {RecorderState} from './types';

/**
 * Elapsed recording time for display: the native `elapsedMs` of the latest state
 * snapshot, advanced by a local clock (4 Hz) only while RECORDING.
 */
export function useElapsed(state: RecorderState | null): number {
  const stamp = useRef<{state: RecorderState | null; at: number}>({state: null, at: 0});
  if (stamp.current.state !== state) {
    stamp.current = {state, at: Date.now()};
  }
  const phase = state?.phase ?? null;
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (phase !== RecorderStatePhase.RECORDING) {
      return undefined;
    }
    setNow(Date.now());
    const id = setInterval(() => setNow(Date.now()), 250);
    return () => clearInterval(id);
  }, [phase]);
  return displayElapsedMs(phase, state?.elapsedMs ?? 0, stamp.current.at, Math.max(now, stamp.current.at));
}
