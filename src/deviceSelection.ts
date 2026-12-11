/**
 * Pure input-device selection policy. No React or native imports.
 *
 * Every rule lives in `reduceDeviceSelection` (or in a constant exported
 * here); change it there.
 *  1. A "new connection" is a stableId present in the incoming list that was
 *     not present in the previous list AND was not absent for less than
 *     REAPPEAR_DEBOUNCE_MS (rule 7). A device that leaves and returns after
 *     >= REAPPEAR_DEBOUNCE_MS (e.g. earbuds out of and back into the case)
 *     is NEW again and is re-selected.
 *  2. A new connection is auto-selected, even over a manual pick. If several
 *     appear in one update, the last one in list order wins.
 *  3. A manual pick (origin 'user') is kept across unrelated list refreshes
 *     until that device disconnects or another device connects.
 *  4. When the selected device disconnects: fall back to the most recently
 *     connected still-available device, else null (phone built-in mic).
 *  5. Identity is the stableId only; androidDeviceId is never compared.
 *  6. Only communication-capable capture candidates are listed. A2DP is never
 *     an input. BUILTIN_MIC entries are dropped from the list because the
 *     phone mic is always offered as the explicit `null` choice.
 *  7. Flicker debounce (D2): a stableId that disappears and reappears within
 *     REAPPEAR_DEBOUNCE_MS is NOT a new connection: it keeps its connection
 *     order, never overrides a manual pick, and if it was the selection that
 *     the disappearance replaced with a fallback (and nothing was chosen
 *     since) the previous selection is restored (`lastChange: 'restore'`).
 *  8. `lastChange` / `changeSeq` tell the app WHY the selection changed so it
 *     can decide whether to re-route a live recording (see switchDecision.ts).
 *
 * Purity: time is carried by `nowMs` in DEVICES_UPDATED; the reducer never
 * reads a clock.
 */
import {AudioDeviceKind} from './types';
import type {AudioDeviceIdentity} from './types';

/** D2: a device absent for less than this is not a new connection when it returns. */
export const REAPPEAR_DEBOUNCE_MS = 1000;

export type SelectionOrigin = 'auto' | 'user';

/**
 * Why the selection last changed.
 *  - 'new-connection': a genuinely new device was auto-selected;
 *  - 'user': explicit pick in the selector;
 *  - 'fallback': the selected device disconnected (never re-routes a recording);
 *  - 'restore': flicker restore or adoption of the native session's device
 *    (never re-routes a recording).
 */
export type SelectionChange = 'new-connection' | 'user' | 'fallback' | 'restore';

interface AbsentDevice {
  /** Connection sequence number it had; reused so connection order is kept. */
  seq: number;
  /** nowMs of the update in which it disappeared. */
  sinceMs: number;
  wasSelected: boolean;
  /** Selection origin at the time it disappeared (restored with it). */
  origin: SelectionOrigin;
}

export interface DeviceSelectionState {
  /** Selectable external input devices, in connection order (oldest first). */
  available: AudioDeviceIdentity[];
  /** stableId of the selection; null = phone built-in microphone. */
  selectedStableId: string | null;
  origin: SelectionOrigin;
  /** stableIds currently present, oldest connection first. */
  connectionOrder: string[];
  /** Reason for the most recent selection change; null before any change. */
  lastChange: SelectionChange | null;
  /** Incremented on every selection-affecting event (consumers de-duplicate on it). */
  changeSeq: number;
  /** Connection sequence number of each currently present id. */
  connectionSeq: Record<string, number>;
  /** Recently disappeared ids (< REAPPEAR_DEBOUNCE_MS old at the last update). */
  absent: Record<string, AbsentDevice>;
  /** Next connection sequence number to hand out. */
  nextConnectionSeq: number;
}

export type DeviceSelectionAction =
  | {type: 'DEVICES_UPDATED'; devices: AudioDeviceIdentity[]; nowMs: number}
  | {type: 'USER_SELECT'; stableId: string | null}
  /** Align the selection with the device a live native session already uses. */
  | {type: 'ADOPT_SESSION_DEVICE'; stableId: string | null};

export const initialDeviceSelection: DeviceSelectionState = {
  available: [],
  selectedStableId: null,
  origin: 'auto',
  connectionOrder: [],
  lastChange: null,
  changeSeq: 0,
  connectionSeq: {},
  absent: {},
  nextConnectionSeq: 1,
};

export function isSelectableInput(device: AudioDeviceIdentity): boolean {
  return device.isCommunicationCapable &&
    device.kind !== AudioDeviceKind.BLUETOOTH_A2DP &&
    device.kind !== AudioDeviceKind.BUILTIN_MIC;
}

export function reduceDeviceSelection(
  state: DeviceSelectionState,
  action: DeviceSelectionAction,
): DeviceSelectionState {
  switch (action.type) {
    case 'USER_SELECT': {
      if (
        action.stableId !== null &&
        !state.available.some(d => d.stableId === action.stableId)
      ) {
        return state;
      }
      return {
        ...state,
        selectedStableId: action.stableId,
        origin: 'user',
        lastChange: 'user',
        changeSeq: state.changeSeq + 1,
      };
    }
    case 'ADOPT_SESSION_DEVICE': {
      if (
        action.stableId !== null &&
        !state.available.some(d => d.stableId === action.stableId)
      ) {
        return state;
      }
      if (action.stableId === state.selectedStableId) {
        return state;
      }
      return {
        ...state,
        selectedStableId: action.stableId,
        origin: 'auto',
        lastChange: 'restore',
        changeSeq: state.changeSeq + 1,
      };
    }
    case 'DEVICES_UPDATED':
      return reduceDevicesUpdated(state, action.devices, action.nowMs);
  }
}

function reduceDevicesUpdated(
  state: DeviceSelectionState,
  devices: AudioDeviceIdentity[],
  nowMs: number,
): DeviceSelectionState {
  const byId = new Map<string, AudioDeviceIdentity>();
  for (const device of devices) {
    if (isSelectableInput(device) && !byId.has(device.stableId)) {
      byId.set(device.stableId, device);
    }
  }
  const wasPresent = new Set(state.connectionOrder);

  // Ids that disappeared in this update start their absence window.
  const absent: Record<string, AbsentDevice> = {};
  for (const [id, record] of Object.entries(state.absent)) {
    if (!byId.has(id) && nowMs - record.sinceMs < REAPPEAR_DEBOUNCE_MS) {
      absent[id] = record;
    }
  }
  for (const id of state.connectionOrder) {
    if (!byId.has(id)) {
      absent[id] = {
        seq: state.connectionSeq[id] ?? 0,
        sinceMs: nowMs,
        wasSelected: id === state.selectedStableId,
        origin: state.origin,
      };
    }
  }

  // Classify appearing ids: flicker (kept) vs genuinely new.
  const connectionSeq: Record<string, number> = {};
  let nextConnectionSeq = state.nextConnectionSeq;
  const added: string[] = [];
  const flickered: string[] = [];
  for (const id of byId.keys()) {
    if (wasPresent.has(id)) {
      connectionSeq[id] = state.connectionSeq[id] ?? 0;
      continue;
    }
    const gone = state.absent[id];
    if (gone !== undefined && nowMs - gone.sinceMs < REAPPEAR_DEBOUNCE_MS) {
      connectionSeq[id] = gone.seq;
      flickered.push(id);
    } else {
      connectionSeq[id] = nextConnectionSeq;
      nextConnectionSeq += 1;
      added.push(id);
    }
  }

  const connectionOrder = [...byId.keys()].sort(
    (a, b) => (connectionSeq[a] ?? 0) - (connectionSeq[b] ?? 0),
  );
  const available = connectionOrder.flatMap(id => {
    const device = byId.get(id);
    return device ? [device] : [];
  });
  const base = {available, connectionOrder, connectionSeq, absent, nextConnectionSeq};

  const newest = added[added.length - 1];
  if (newest !== undefined) {
    return {
      ...base,
      selectedStableId: newest,
      origin: 'auto',
      lastChange: 'new-connection',
      changeSeq: state.changeSeq + 1,
    };
  }

  const selectionStillThere =
    state.selectedStableId === null || byId.has(state.selectedStableId);
  if (!selectionStillThere) {
    const fallback = connectionOrder[connectionOrder.length - 1] ?? null;
    return {
      ...base,
      selectedStableId: fallback,
      origin: 'auto',
      lastChange: 'fallback',
      changeSeq: state.changeSeq + 1,
    };
  }

  // Flicker restore: the selected device blinked out and back; nothing was
  // chosen in between (lastChange is still the fallback it caused).
  if (state.lastChange === 'fallback') {
    const restored = flickered.find(id => state.absent[id]?.wasSelected === true);
    if (restored !== undefined) {
      return {
        ...base,
        selectedStableId: restored,
        origin: state.absent[restored]?.origin ?? 'auto',
        lastChange: 'restore',
        changeSeq: state.changeSeq + 1,
      };
    }
  }
  return {...state, ...base};
}

export function selectedDevice(state: DeviceSelectionState): AudioDeviceIdentity | null {
  return state.available.find(d => d.stableId === state.selectedStableId) ?? null;
}

/** Human label for the selector control. */
export function describeSelection(state: DeviceSelectionState): {name: string; kind: string} {
  const device = selectedDevice(state);
  return device
    ? {name: device.productName, kind: kindLabel(device.kind)}
    : {name: 'Phone microphone', kind: 'Built-in'};
}

export function kindLabel(kind: AudioDeviceKind): string {
  switch (kind) {
    case AudioDeviceKind.BLUETOOTH_SCO:
      return 'Bluetooth';
    case AudioDeviceKind.BLE_HEADSET:
      return 'Bluetooth LE';
    case AudioDeviceKind.USB_HEADSET:
    case AudioDeviceKind.USB_DEVICE:
      return 'USB';
    case AudioDeviceKind.WIRED_HEADSET:
    case AudioDeviceKind.WIRED_HEADPHONES:
      return 'Wired';
    case AudioDeviceKind.BUILTIN_MIC:
      return 'Built-in';
    default:
      return 'Other';
  }
}
