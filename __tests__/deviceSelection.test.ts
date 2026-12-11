import {
  describeSelection,
  initialDeviceSelection,
  REAPPEAR_DEBOUNCE_MS,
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

// Fake clock: every update advances time by `dt` (default far above the
// flicker window) so tests are independent of REAPPEAR_DEBOUNCE_MS unless
// they pass a small dt on purpose.
let clock = 0;
beforeEach(() => {
  clock = 0;
});
function update(
  s: DeviceSelectionState,
  devices: AudioDeviceIdentity[],
  dt = 10 * REAPPEAR_DEBOUNCE_MS,
): DeviceSelectionState {
  clock += dt;
  return reduceDeviceSelection(s, {type: 'DEVICES_UPDATED', devices, nowMs: clock});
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

  describe('lastChange reason', () => {
    it('is null before any change', () => {
      expect(initialDeviceSelection.lastChange).toBeNull();
      expect(update(initialDeviceSelection, []).lastChange).toBeNull();
    });

    it('new connection', () => {
      const s = update(initialDeviceSelection, [A]);
      expect(s.lastChange).toBe('new-connection');
      expect(s.changeSeq).toBe(1);
    });

    it('user pick, including the phone mic, bumps changeSeq', () => {
      let s = update(initialDeviceSelection, [A]);
      s = pick(s, null);
      expect(s.lastChange).toBe('user');
      expect(s.changeSeq).toBe(2);
      s = pick(s, null); // re-pick of the same choice is still an explicit act
      expect(s.changeSeq).toBe(3);
    });

    it('disconnect of the selected device is a fallback, not a new connection', () => {
      let s = update(initialDeviceSelection, [A, B]);
      s = update(s, [A]);
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.lastChange).toBe('fallback');
      s = update(s, []);
      expect(s.selectedStableId).toBeNull();
      expect(s.lastChange).toBe('fallback');
    });

    it('unrelated refreshes leave lastChange and changeSeq alone', () => {
      let s = update(initialDeviceSelection, [A]);
      const before = s;
      s = update(s, [{...A, androidDeviceId: 7}]);
      expect(s.lastChange).toBe(before.lastChange);
      expect(s.changeSeq).toBe(before.changeSeq);
    });

    it('adopting the session device is a restore and a no-op when already selected', () => {
      let s = update(initialDeviceSelection, [A, B]); // selects B
      const same = reduceDeviceSelection(s, {type: 'ADOPT_SESSION_DEVICE', stableId: B.stableId});
      expect(same).toBe(s);
      s = reduceDeviceSelection(s, {type: 'ADOPT_SESSION_DEVICE', stableId: A.stableId});
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.lastChange).toBe('restore');
      expect(reduceDeviceSelection(s, {type: 'ADOPT_SESSION_DEVICE', stableId: 'ghost'})).toBe(s);
    });
  });

  describe('D2 flicker debounce', () => {
    it('reappearing within REAPPEAR_DEBOUNCE_MS is not a new connection', () => {
      let s = update(initialDeviceSelection, [A, B]); // B selected
      s = pick(s, B.stableId);
      s = update(s, [B], 100); // A drops
      const seq = s.changeSeq;
      s = update(s, [A, B], REAPPEAR_DEBOUNCE_MS - 1);
      expect(s.selectedStableId).toBe(B.stableId);
      expect(s.origin).toBe('user');
      expect(s.changeSeq).toBe(seq);
    });

    it('a manual pick is preserved across a flicker of another device', () => {
      let s = update(initialDeviceSelection, [A, B]);
      s = pick(s, A.stableId);
      s = update(s, [A], 50);
      s = update(s, [A, B], 200);
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.origin).toBe('user');
      expect(s.lastChange).toBe('user');
    });

    it('a flickering device keeps its connection order', () => {
      let s = update(initialDeviceSelection, [A]);
      s = update(s, [A, B]);
      s = update(s, [B], 10); // A drops
      s = update(s, [A, B], 10); // A back within the window
      expect(s.connectionOrder).toEqual([A.stableId, B.stableId]);
      expect(s.available.map(d => d.stableId)).toEqual([A.stableId, B.stableId]);
    });

    it('absent for exactly REAPPEAR_DEBOUNCE_MS is new again and re-selects', () => {
      let s = update(initialDeviceSelection, [A]);
      s = pick(s, null);
      s = update(s, [], 10);
      s = update(s, [A], REAPPEAR_DEBOUNCE_MS);
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.lastChange).toBe('new-connection');
      expect(s.origin).toBe('auto');
    });

    it('absence is measured from the moment it disappeared, across several updates', () => {
      let s = update(initialDeviceSelection, [A]);
      s = pick(s, null);
      s = update(s, [], 10); // disappears at t
      s = update(s, [], 600); // still absent at t+600
      s = update(s, [A], 600); // returns at t+1200 -> new
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.lastChange).toBe('new-connection');
    });

    it('a flicker of the selected device restores it instead of staying on the fallback', () => {
      let s = update(initialDeviceSelection, [A, B]);
      s = pick(s, A.stableId);
      s = update(s, [B], 10);
      expect(s.selectedStableId).toBe(B.stableId);
      expect(s.lastChange).toBe('fallback');
      s = update(s, [A, B], 300);
      expect(s.selectedStableId).toBe(A.stableId);
      expect(s.origin).toBe('user');
      expect(s.lastChange).toBe('restore');
    });

    it('does not restore after the user chose something in between', () => {
      let s = update(initialDeviceSelection, [A, B]);
      s = pick(s, A.stableId);
      s = update(s, [B], 10);
      s = pick(s, null);
      s = update(s, [A, B], 300);
      expect(s.selectedStableId).toBeNull();
      expect(s.lastChange).toBe('user');
    });

    it('a genuinely new device still wins during another device flicker', () => {
      let s = update(initialDeviceSelection, [A]);
      s = update(s, [], 10);
      s = update(s, [A, B], 10);
      expect(s.selectedStableId).toBe(B.stableId);
      expect(s.lastChange).toBe('new-connection');
    });
  });
});
