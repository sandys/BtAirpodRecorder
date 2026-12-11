/**
 * App-level rule (D1) for re-routing a live session when the selection changes.
 * Pure; no React or native imports. Change the policy here.
 *
 * A switch is requested only when ALL hold:
 *  - a session is live (RECORDING, PAUSED or PAUSED_ROUTE_LOST);
 *  - the selection was changed for an explicit reason: a user pick or a
 *    genuinely new connection. Fallbacks (the selected device disconnected)
 *    and restores/adoptions NEVER re-route: after a disconnect the recording
 *    stays PAUSED_ROUTE_LOST until the user explicitly resumes or switches;
 *  - the effective selection differs from the device the session requested.
 */
import {RecorderStatePhase} from './types';
import type {SelectionChange} from './deviceSelection';

export type SwitchDecision =
  | {action: 'none'}
  | {action: 'switch'; stableId: string | null; reason: 'user' | 'new-connection'};

export interface SwitchDecisionInput {
  /** Native recorder phase, null when unknown. */
  phase: RecorderStatePhase | null;
  /** route.requestedStableId of the live session (null = phone mic). */
  sessionStableId: string | null;
  selectedStableId: string | null;
  lastChange: SelectionChange | null;
}

export function isLiveSession(phase: RecorderStatePhase | null): boolean {
  return phase === RecorderStatePhase.RECORDING ||
    phase === RecorderStatePhase.PAUSED ||
    phase === RecorderStatePhase.PAUSED_ROUTE_LOST;
}

export function decideSelectionSwitch(input: SwitchDecisionInput): SwitchDecision {
  if (!isLiveSession(input.phase)) {
    return {action: 'none'};
  }
  if (input.lastChange !== 'user' && input.lastChange !== 'new-connection') {
    return {action: 'none'};
  }
  if (input.selectedStableId === input.sessionStableId) {
    return {action: 'none'};
  }
  return {
    action: 'switch',
    stableId: input.selectedStableId,
    reason: input.lastChange,
  };
}
