/**
 * Pure input-device selection policy. No React or native imports.
 *
 * DEFAULT POLICY (not yet confirmed by the user; every rule below lives in
 * `reduceDeviceSelection`, change it there):
 *  1. A "new connection" is a stableId present in the incoming list but absent
 *     from the previous list. A device that leaves and later returns (e.g.
 *     earbuds put in and out of the case) is therefore NEW again and is
 *     re-selected.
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
 *
 * Reducer purity note: the list of previously seen ids is `connectionOrder`
 * (ids currently present, oldest connection first). Because it is replaced on
 * every update, an id that disappeared is forgotten, which implements rule 1.
 */
import {AudioDeviceKind} from './types';
import type {AudioDeviceIdentity} from './types';

export type SelectionOrigin = 'auto' | 'user';

export interface DeviceSelectionState {
  /** Selectable external input devices, in connection order (oldest first). */
  available: AudioDeviceIdentity[];
  /** stableId of the selection; null = phone built-in microphone. */
  selectedStableId: string | null;
  origin: SelectionOrigin;
  /** stableIds seen in the previous update, oldest connection first. */
  connectionOrder: string[];
}

export type DeviceSelectionAction =
  | {type: 'DEVICES_UPDATED'; devices: AudioDeviceIdentity[]}
  | {type: 'USER_SELECT'; stableId: string | null};

export const initialDeviceSelection: DeviceSelectionState = {
  available: [],
  selectedStableId: null,
  origin: 'auto',
  connectionOrder: [],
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
      return {...state, selectedStableId: action.stableId, origin: 'user'};
    }
    case 'DEVICES_UPDATED': {
      const byId = new Map<string, AudioDeviceIdentity>();
      for (const device of action.devices) {
        if (isSelectableInput(device) && !byId.has(device.stableId)) {
          byId.set(device.stableId, device);
        }
      }
      const previous = new Set(state.connectionOrder);
      const retained = state.connectionOrder.filter(id => byId.has(id));
      const added = [...byId.keys()].filter(id => !previous.has(id));
      const connectionOrder = [...retained, ...added];
      const available = connectionOrder.flatMap(id => {
        const device = byId.get(id);
        return device ? [device] : [];
      });

      const newest = added[added.length - 1];
      if (newest !== undefined) {
        return {available, connectionOrder, selectedStableId: newest, origin: 'auto'};
      }
      const stillThere = state.selectedStableId === null || byId.has(state.selectedStableId);
      if (stillThere) {
        return {...state, available, connectionOrder};
      }
      const fallback = connectionOrder[connectionOrder.length - 1] ?? null;
      return {available, connectionOrder, selectedStableId: fallback, origin: 'auto'};
    }
  }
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
