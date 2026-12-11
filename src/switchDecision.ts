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

/** Session exists but is not live yet: a selection change must wait, not be dropped. */
export function isStartingSession(phase: RecorderStatePhase | null): boolean {
  return phase === RecorderStatePhase.PREPARING ||
    phase === RecorderStatePhase.AWAITING_ROUTE;
}

export interface LiveSwitchPlanInput {
  selection: {
    selectedStableId: string | null;
    lastChange: SelectionChange | null;
    changeSeq: number;
  };
  /** changeSeq of the last selection change already evaluated (applied or ruled out). */
  handledChangeSeq: number;
  /** Native recorder phase, null when not known yet. */
  phase: RecorderStatePhase | null;
  /** route.requestedStableId of the session (null = phone mic). */
  sessionStableId: string | null;
  /** A switchInput call is still running. */
  inFlight: boolean;
}

export type LiveSwitchPlan =
  /** consume=false keeps the change pending: evaluate it again on the next input change. */
  | {action: 'none'; consume: boolean}
  | {action: 'switch'; consume: true; stableId: string | null; reason: 'user' | 'new-connection'};

/**
 * Decides, for the current render, whether to call switchInput now.
 *  - a change already evaluated (changeSeq === handled) does nothing;
 *  - phase unknown, PREPARING or AWAITING_ROUTE: the change stays PENDING and is
 *    re-evaluated when the session becomes live (or consumed once it is not going to be);
 *  - a switch in flight blocks every new call and keeps the change pending, so one
 *    change never produces two calls and a later change is judged against the
 *    session's updated requestedStableId;
 *  - in a live session the change is consumed and decideSelectionSwitch decides
 *    (only 'user' / 'new-connection'; never 'fallback' / 'restore');
 *  - IDLE / STOPPING / ERROR: no session to re-route; consumed (Record uses the selection).
 */
export function planLiveSwitch(input: LiveSwitchPlanInput): LiveSwitchPlan {
  if (input.selection.changeSeq === input.handledChangeSeq) {
    return {action: 'none', consume: false};
  }
  if (input.phase === null || isStartingSession(input.phase)) {
    return {action: 'none', consume: false};
  }
  if (!isLiveSession(input.phase)) {
    return {action: 'none', consume: true};
  }
  if (input.inFlight) {
    return {action: 'none', consume: false};
  }
  const decision = decideSelectionSwitch({
    phase: input.phase,
    sessionStableId: input.sessionStableId,
    selectedStableId: input.selection.selectedStableId,
    lastChange: input.selection.lastChange,
  });
  if (decision.action === 'switch') {
    return {
      action: 'switch',
      consume: true,
      stableId: decision.stableId,
      reason: decision.reason,
    };
  }
  return {action: 'none', consume: true};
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
