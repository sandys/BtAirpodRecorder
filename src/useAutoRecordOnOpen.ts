/**
 * Wires the pure `decideAutoRecord` to app opens: a cold start (open 1) and every
 * return to the foreground from the background (AppState background -> active).
 * The decision is taken once per open; see autoRecord.ts.
 */
import {useEffect, useRef, useState} from 'react';
import {AppState} from 'react-native';
import {decideAutoRecord} from './autoRecord';
import type {AutoRecordInput} from './autoRecord';

export interface AutoRecordOnOpenOptions extends Omit<AutoRecordInput, 'openId' | 'handledOpenId'> {
  /** Begin recording with the current selection (permissions are already granted). */
  onStart: () => void;
  /** Permissions are missing: show a prompt (non-empty list) / clear it (null). */
  onPrompt: (missing: string[] | null) => void;
  /** Re-read native state, devices and permissions after returning to the foreground. */
  refreshOnForeground: () => Promise<unknown>;
  /** True while the app itself has a system permission dialog open (that is not a new "open"). */
  isPermissionDialogOpen: () => boolean;
}

export function useAutoRecordOnOpen(options: AutoRecordOnOpenOptions): void {
  const [openId, setOpenId] = useState(1);
  const handledOpenId = useRef(0);
  const latest = useRef(options);
  latest.current = options;

  useEffect(() => {
    let previous = AppState.currentState;
    let alive = true;
    const subscription = AppState.addEventListener('change', next => {
      const wasBackground = previous === 'background';
      previous = next;
      if (next !== 'active' || !wasBackground || latest.current.isPermissionDialogOpen()) {
        return;
      }
      latest.current.refreshOnForeground()
        .catch(() => undefined)
        .then(() => alive && setOpenId(id => id + 1));
    });
    return () => {
      alive = false;
      subscription.remove();
    };
  }, []);

  const {enabled, settingsLoaded, ready, phase, recordAudioGranted, bluetoothConnectGranted,
    selectionNeedsBluetooth} = options;
  useEffect(() => {
    const decision = decideAutoRecord({
      enabled,
      settingsLoaded,
      ready,
      openId,
      handledOpenId: handledOpenId.current,
      phase,
      recordAudioGranted,
      bluetoothConnectGranted,
      selectionNeedsBluetooth,
    });
    if (decision.action === 'wait' || (decision.action === 'none' && decision.reason === 'already-handled')) {
      return;
    }
    handledOpenId.current = openId;
    latest.current.onPrompt(decision.action === 'prompt' ? decision.missing.map(label) : null);
    if (decision.action === 'start') {
      latest.current.onStart();
    }
  }, [enabled, settingsLoaded, ready, openId, phase, recordAudioGranted, bluetoothConnectGranted,
    selectionNeedsBluetooth]);
}

function label(missing: 'microphone' | 'nearby-devices'): string {
  return missing === 'microphone' ? 'microphone' : 'Nearby devices';
}
