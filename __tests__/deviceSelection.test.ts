import {
  describeSelection,
  initialDeviceSelection,
  reduceDeviceSelection,
} from '../src/deviceSelection';
import type {DeviceSelectionState} from '../src/deviceSelection';
import {AudioDeviceKind} from '../src/types';
import type {AudioDeviceIdentity} from '../src/types';

function dev(
  stableId: string,
  over: Partial<AudioDeviceIdentity> = {},
): AudioDeviceIdentity {
  return {
    stableId,
    androidDeviceId: 1,
    productName: stableId,
    kind: AudioDeviceKind.BLUETOOTH_SCO,
    isSource: true,
    isSink: true,
    isCommunicationCapable: true,
    address: null,
    sampleRates: [],
    channelCounts: [],
    ...over,
  };
}

const A = dev('BLUETOOTH_SCO:A', {productName: 'Buds A'});
const B = dev('BLUETOOTH_SCO:B', {productName: 'Headset B'});
const C = dev('WIRED_HEADSET:C', {kind: AudioDeviceKind.WIRED_HEADSET});

function update(s: DeviceSelectionState, devices: AudioDeviceIdentity[]): DeviceSelectionState {
  return reduceDeviceSelection(s, {type: 'DEVICES_UPDATED', devices});
}
function pick(s: DeviceSelectionState, stableId: string | null): DeviceSelectionState {
  return reduceDeviceSelection(s, {type: 'USER_SELECT', stableId});
}

describe('deviceSelection policy', () => {
  it('starts on the phone mic with no devices', () => {
    expect(initialDeviceSelection.selectedStableId).toBeNull();
    expect(describeSelection(initialDeviceSelection).name).toBe('Phone microphone');
  });

  it('first launch with BT present auto-selects it', () => {
    const s = update(initialDeviceSelection, [A]);
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('auto');
    expect(describeSelection(s)).toEqual({name: 'Buds A', kind: 'Bluetooth'});
  });

  it('first launch with nothing keeps the phone mic', () => {
    const s = update(initialDeviceSelection, []);
    expect(s.selectedStableId).toBeNull();
  });

  it('a newly connected device auto-switches', () => {
    let s = update(initialDeviceSelection, [A]);
    s = update(s, [A, B]);
    expect(s.selectedStableId).toBe(B.stableId);
    expect(s.origin).toBe('auto');
  });

  it('manual override (including phone mic) sticks across unrelated refreshes', () => {
    let s = update(initialDeviceSelection, [A, B]);
    s = pick(s, null);
    expect(s.origin).toBe('user');
    s = update(s, [A, B]);
    s = update(s, [{...A, androidDeviceId: 99}, B]);
    expect(s.selectedStableId).toBeNull();
    expect(s.origin).toBe('user');
    s = pick(s, A.stableId);
    s = update(s, [A, B]);
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('user');
  });

  it('manual override is replaced when a new device connects', () => {
    let s = update(initialDeviceSelection, [A]);
    s = pick(s, null);
    s = update(s, [A, C]);
    expect(s.selectedStableId).toBe(C.stableId);
    expect(s.origin).toBe('auto');
  });

  it('manual override of another device survives disconnect of a non-selected one', () => {
    let s = update(initialDeviceSelection, [A]);
    s = update(s, [A, B]);
    s = pick(s, A.stableId);
    s = update(s, [A]);
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('user');
  });

  it('selected disconnect falls back to the most recently connected remaining device', () => {
    let s = update(initialDeviceSelection, [A]);
    s = update(s, [A, B]);
    s = update(s, [A, B, C]);
    s = update(s, [A, B]);
    expect(s.selectedStableId).toBe(B.stableId);
    s = update(s, [A]);
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('auto');
  });

  it('selected disconnect with nothing left falls back to phone mic', () => {
    let s = update(initialDeviceSelection, [A]);
    s = update(s, []);
    expect(s.selectedStableId).toBeNull();
    expect(s.origin).toBe('auto');
  });

  it('a user pick that disconnects falls back by recency, not to the old auto pick', () => {
    let s = update(initialDeviceSelection, [A]);
    s = update(s, [A, B]);
    s = pick(s, A.stableId);
    s = update(s, [B]);
    expect(s.selectedStableId).toBe(B.stableId);
  });

  it('reconnect of the same stableId counts as a new connection and re-selects', () => {
    let s = update(initialDeviceSelection, [A]);
    s = pick(s, null);
    s = update(s, []); // earbuds into the case
    expect(s.selectedStableId).toBeNull();
    s = update(s, [{...A, androidDeviceId: 42}]); // out of the case
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('auto');
  });

  it('excludes A2DP, non-capable and built-in entries', () => {
    const a2dp = dev('BLUETOOTH_A2DP:X', {kind: AudioDeviceKind.BLUETOOTH_A2DP});
    const notCapable = dev('USB_DEVICE:Y', {isCommunicationCapable: false});
    const builtin = dev('BUILTIN_MIC:Z', {kind: AudioDeviceKind.BUILTIN_MIC});
    const s = update(initialDeviceSelection, [a2dp, notCapable, builtin]);
    expect(s.available).toEqual([]);
    expect(s.selectedStableId).toBeNull();
  });

  it('ignores a user pick of an unavailable device', () => {
    const s = update(initialDeviceSelection, [A]);
    expect(pick(s, 'BLUETOOTH_SCO:ghost')).toBe(s);
  });

  it('androidDeviceId changes do not affect identity or trigger a switch', () => {
    let s = update(initialDeviceSelection, [A, B]);
    s = pick(s, A.stableId);
    s = update(s, [{...A, androidDeviceId: 500}, {...B, androidDeviceId: 501}]);
    expect(s.selectedStableId).toBe(A.stableId);
    expect(s.origin).toBe('user');
    expect(s.available[0]?.androidDeviceId).toBe(500);
  });

  it('duplicate stableIds in one update collapse to one entry', () => {
    const s = update(initialDeviceSelection, [A, {...A, androidDeviceId: 2}]);
    expect(s.available).toHaveLength(1);
  });
});
