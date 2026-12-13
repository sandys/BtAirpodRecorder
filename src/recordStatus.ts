/** Plain-language recording status and control states (pure). */
import {formatEventMessage, isAutomaticPause, PHONE_MIC_LABEL} from './eventLogFormat';
import {isLiveSession} from './switchDecision';
import {RecorderStatePhase} from './types';
import type {AudioDeviceIdentity, RecorderEvent, RecorderState} from './types';

export interface ControlStates {
  /** "Record" is available (no session in progress). */
  canStart: boolean;
  canPause: boolean;
  /** The second button reads "Resume" instead of "Pause". */
  showResume: boolean;
  canResume: boolean;
  canFinish: boolean;
}

export function controlStates(phase: RecorderStatePhase | null, starting = false): ControlStates {
  const idle = phase === null || phase === RecorderStatePhase.IDLE || phase === RecorderStatePhase.ERROR;
  const paused = phase === RecorderStatePhase.PAUSED || phase === RecorderStatePhase.PAUSED_ROUTE_LOST;
  return {
    canStart: idle && !starting,
    canPause: phase === RecorderStatePhase.RECORDING,
    showResume: paused,
    canResume: paused,
    canFinish: isLiveSession(phase),
  };
}

/** Name of the device a session is bound to (null id = phone microphone). */
export function deviceNameFor(
  stableId: string | null,
  available: readonly AudioDeviceIdentity[],
): string {
  if (stableId === null) {
    return PHONE_MIC_LABEL;
  }
  return available.find(d => d.stableId === stableId)?.productName ?? 'the selected input';
}

/** Local ticking clock: native elapsed + time since that snapshot arrived, only while RECORDING. */
export function displayElapsedMs(
  phase: RecorderStatePhase | null,
  elapsedMs: number,
  receivedAtMs: number,
  nowMs: number,
): number {
  const base = Math.max(0, elapsedMs);
  return phase === RecorderStatePhase.RECORDING ? base + Math.max(0, nowMs - receivedAtMs) : base;
}

export interface StatusInput {
  state: RecorderState | null;
  available: readonly AudioDeviceIdentity[];
  /** Newest-first recorder events. */
  events: readonly RecorderEvent[];
  /** "Today 14:05" of the recording that was just saved, until the next start. */
  savedName: string | null;
  /** UI-level problem (e.g. permission denied) shown when nothing is recording. */
  notice: string | null;
}

export interface StatusLine {
  text: string;
  tone: 'normal' | 'error';
}

/** Why the latest automatic pause happened, as "Paused: ..." (eventLogFormat wording). */
export function pausedReason(events: readonly RecorderEvent[]): string {
  const latest = events.find(isAutomaticPause);
  if (!latest) {
    return 'Paused: the recording input was lost';
  }
  const message = formatEventMessage(latest);
  return message.startsWith('Paused') ? message : `Paused: ${message}`;
}

export function errorSentence(state: RecorderState): string {
  const detail = state.errorMessage?.trim();
  if (detail) {
    return `Recording problem: ${detail}`;
  }
  return state.errorCode
    ? `Recording problem (${state.errorCode}). Try again.`
    : 'Recording problem. Try again.';
}

export function describeStatus(input: StatusInput): StatusLine {
  const {state} = input;
  const phase = state?.phase ?? null;
  switch (phase) {
    case RecorderStatePhase.PREPARING:
    case RecorderStatePhase.AWAITING_ROUTE:
      return {text: 'Getting ready\u2026', tone: 'normal'};
    case RecorderStatePhase.RECORDING:
      return {
        text: `Recording on ${deviceNameFor(state?.route.requestedStableId ?? null, input.available)}`,
        tone: 'normal',
      };
    case RecorderStatePhase.PAUSED:
      return {text: 'Paused', tone: 'normal'};
    case RecorderStatePhase.PAUSED_ROUTE_LOST:
      return {text: pausedReason(input.events), tone: 'normal'};
    case RecorderStatePhase.STOPPING:
      return {text: 'Saving\u2026', tone: 'normal'};
    case RecorderStatePhase.ERROR:
      return {text: state ? errorSentence(state) : 'Recording problem. Try again.', tone: 'error'};
    default:
      break;
  }
  if (input.notice) {
    return {text: input.notice, tone: 'error'};
  }
  if (input.savedName) {
    return {text: `Saved ${input.savedName}`, tone: 'normal'};
  }
  return {text: 'Ready', tone: 'normal'};
}
