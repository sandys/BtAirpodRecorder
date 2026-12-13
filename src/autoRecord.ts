/**
 * Auto-record-on-open decision (pure; no React or native imports).
 *
 * An "open" is a cold start or a return to the foreground from the background.
 * Each open gets an id (1, 2, ...). The decision is taken ONCE per open:
 * every answer except 'wait' consumes that open, so finishing a recording
 * never triggers another auto-start until the app is next opened.
 */
import {RecorderStatePhase} from './types';

export interface AutoRecordInput {
  /** Setting "Start recording when the app opens". */
  enabled: boolean;
  /** Persisted settings have been read (the decision must not run on defaults). */
  settingsLoaded: boolean;
  /** Device list, native state and permissions have been read at least once. */
  ready: boolean;
  /** Current open id (>= 1). */
  openId: number;
  /** Last open id for which a decision was already taken (0 = none). */
  handledOpenId: number;
  /** Native recorder phase; null = unknown. */
  phase: RecorderStatePhase | null;
  /** RECORD_AUDIO granted; null = unknown. */
  recordAudioGranted: boolean | null;
  /** BLUETOOTH_CONNECT granted; null = unknown. */
  bluetoothConnectGranted: boolean | null;
  /** The selected input is a Bluetooth device (needs BLUETOOTH_CONNECT). */
  selectionNeedsBluetooth: boolean;
}

export type AutoRecordDecision =
  | {action: 'wait'}
  | {action: 'none'; reason: 'disabled' | 'already-handled' | 'session-active'}
  | {action: 'prompt'; missing: Array<'microphone' | 'nearby-devices'>}
  | {action: 'start'};

/** True for phases in which a session exists or is being set up/torn down. */
export function isSessionActive(phase: RecorderStatePhase | null): boolean {
  return phase !== null && phase !== RecorderStatePhase.IDLE && phase !== RecorderStatePhase.ERROR;
}

export function decideAutoRecord(input: AutoRecordInput): AutoRecordDecision {
  if (input.openId <= input.handledOpenId) {
    return {action: 'none', reason: 'already-handled'};
  }
  if (!input.settingsLoaded || !input.ready || input.phase === null) {
    return {action: 'wait'};
  }
  if (!input.enabled) {
    return {action: 'none', reason: 'disabled'};
  }
  if (isSessionActive(input.phase)) {
    return {action: 'none', reason: 'session-active'};
  }
  if (input.recordAudioGranted === null) {
    return {action: 'wait'};
  }
  if (input.selectionNeedsBluetooth && input.bluetoothConnectGranted === null) {
    return {action: 'wait'};
  }
  const missing: Array<'microphone' | 'nearby-devices'> = [];
  if (!input.recordAudioGranted) {
    missing.push('microphone');
  }
  if (input.selectionNeedsBluetooth && !input.bluetoothConnectGranted) {
    missing.push('nearby-devices');
  }
  return missing.length > 0 ? {action: 'prompt', missing} : {action: 'start'};
}
