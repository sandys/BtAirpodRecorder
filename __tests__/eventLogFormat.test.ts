/**
 * Pure tests for src/eventLogFormat.ts (decision 29): one-line text for every
 * reason code, native-message fallback for unknown codes, filters, badge count,
 * list merging, details and export.
 */
import {
  buildEventLogExport,
  countUnseenPauses,
  deviceKindLabel,
  eventDetails,
  filterEvents,
  formatClockTime,
  formatDuration,
  formatEventMessage,
  isAutomaticPause,
  KNOWN_REASON_CODES,
  matchesFilter,
  mergeLiveEvent,
  mergeLoadedEvents,
} from '../src/eventLogFormat';
import type {RecorderEvent} from '../src/types';

const BUDS = 'soundcore Liberty 5 Pro';
const BUDS_ID = 'BLUETOOTH_SCO:AA:BB';

let counter = 0;
function ev(partial: Partial<RecorderEvent> & Pick<RecorderEvent, 'type' | 'reason'>): RecorderEvent {
  counter += 1;
  return {
    id: `e${counter}`,
    timeMs: 1_700_000_000_000 + counter * 1000,
    uptimeMs: counter * 1000,
    severity: 'info',
    message: `native message for ${partial.reason}`,
    sessionId: null,
    phaseBefore: null,
    phaseAfter: null,
    requestedStableId: null,
    requestedName: null,
    communicationStableId: null,
    recorderRoutedStableId: null,
    deviceStableId: null,
    deviceName: null,
    deviceKind: null,
    extra: {},
    ...partial,
  };
}

const session = {requestedStableId: BUDS_ID, requestedName: BUDS};

/** One representative event per reason code, with the exact expected text. */
const CASES: Array<[RecorderEvent, string]> = [
  [
    ev({type: 'DEVICE', reason: 'DEVICE_CONNECTED', deviceName: BUDS, deviceKind: 'BLUETOOTH_SCO'}),
    `${BUDS} connected (Bluetooth)`,
  ],
  [
    ev({
      type: 'DEVICE',
      reason: 'DEVICE_CONNECTED',
      deviceName: BUDS,
      deviceKind: 'BLUETOOTH_SCO',
      extra: {sinceDisconnectMs: '2100', flap: 'true'},
    }),
    `${BUDS} reconnected after 2.1 s`,
  ],
  [
    ev({type: 'DEVICE', reason: 'DEVICE_DISCONNECTED', deviceName: BUDS, deviceKind: 'BLUETOOTH_SCO'}),
    `${BUDS} disconnected (Bluetooth)`,
  ],
  [
    ev({
      type: 'DEVICE',
      reason: 'DEVICE_DISCONNECTED',
      deviceName: BUDS,
      deviceKind: 'BLUETOOTH_SCO',
      extra: {sinceConnectMs: '3400', flap: 'true'},
    }),
    `${BUDS} disconnected (Bluetooth) after only 3.4 s connected`,
  ],
  [
    ev({type: 'ROUTE', reason: 'COMMUNICATION_DEVICE_CHANGED', extra: {fromName: BUDS, toName: 'none'}}),
    `Communication device: ${BUDS} \u2192 none`,
  ],
  [
    ev({type: 'ROUTE', reason: 'RECORDER_ROUTE_CHANGED', extra: {fromName: BUDS, toName: 'Phone microphone'}}),
    `Recorder input: ${BUDS} \u2192 Phone microphone`,
  ],
  [
    ev({type: 'ROUTE', reason: 'ROUTE_LOSS_PENDING', ...session, extra: {pendingMs: '1500'}}),
    `Recording input not confirmed on ${BUDS}; will pause in 1.5 s unless it recovers`,
  ],
  [
    ev({type: 'ROUTE', reason: 'ROUTE_LOSS_CLEARED', ...session, extra: {pendingMs: '800'}}),
    `Recording input recovered on ${BUDS} after 0.8 s`,
  ],
  [
    ev({
      type: 'PAUSE',
      reason: 'RECORDER_ON_WRONG_DEVICE',
      severity: 'warning',
      ...session,
      recorderRoutedStableId: 'BUILTIN_MIC:x',
      extra: {recorderName: 'Phone microphone'},
    }),
    `Paused: recording input moved to Phone microphone while ${BUDS} was selected`,
  ],
  [
    ev({
      type: 'PAUSE',
      reason: 'COMMUNICATION_ROUTE_LOST',
      severity: 'warning',
      ...session,
      extra: {communicationName: 'Phone speaker'},
    }),
    `Paused: ${BUDS} is no longer the active communication device (now Phone speaker)`,
  ],
  [
    ev({type: 'PAUSE', reason: 'COMMUNICATION_ROUTE_LOST', severity: 'warning', ...session}),
    `Paused: ${BUDS} is no longer the active communication device (now none)`,
  ],
  [
    ev({type: 'PAUSE', reason: 'ROUTE_UNVERIFIED_TIMEOUT', severity: 'warning', ...session, extra: {pendingMs: '1500'}}),
    `Paused: could not confirm the recording input on ${BUDS} for 1.5 s`,
  ],
  [ev({type: 'PAUSE', reason: 'USER_PAUSE'}), 'Paused by user'],
  [ev({type: 'PAUSE', reason: 'SWITCH_PAUSE'}), 'Paused to switch input'],
  [
    ev({type: 'RESUME', reason: 'USER_RESUME', ...session, extra: {pausedMs: '12300', pauseReason: 'USER_PAUSE'}}),
    `Resumed on ${BUDS} after 12.3 s`,
  ],
  [
    ev({type: 'RESUME', reason: 'AUTO_RESUME', ...session, extra: {pausedMs: '2100', pauseReason: 'COMMUNICATION_ROUTE_LOST'}}),
    `Auto-resumed on ${BUDS} after 2.1 s`,
  ],
  [
    ev({type: 'RESUME', reason: 'SWITCH_RESUME', ...session}),
    `Resumed on ${BUDS} after switching input`,
  ],
  [
    ev({type: 'AUTO_RESUME', reason: 'AUTO_RESUME_DEVICE_RETURNED', ...session}),
    `${BUDS} returned; trying to resume automatically`,
  ],
  [
    ev({type: 'AUTO_RESUME', reason: 'AUTO_RESUME_DISABLED', ...session}),
    `${BUDS} returned but same-device auto-resume is off; staying paused`,
  ],
  [
    ev({
      type: 'AUTO_RESUME',
      reason: 'AUTO_RESUME_ATTEMPT_FAILED',
      severity: 'warning',
      ...session,
      extra: {attempt: '2/4', failure: 'RESUME_ROUTE_NOT_VERIFIED'},
    }),
    'Auto-resume attempt 2/4 failed: route not verified after resume',
  ],
  [
    ev({
      type: 'AUTO_RESUME',
      reason: 'AUTO_RESUME_GAVE_UP',
      severity: 'warning',
      ...session,
      extra: {attempt: '4', why: 'RETRIES_EXHAUSTED'},
    }),
    `Gave up auto-resuming on ${BUDS} after 4 attempts (retries used up); staying paused`,
  ],
  [
    ev({
      type: 'AUTO_RESUME',
      reason: 'AUTO_RESUME_GAVE_UP',
      severity: 'warning',
      ...session,
      extra: {attempt: '1', why: 'DEVICE_UNAVAILABLE'},
    }),
    `Gave up auto-resuming on ${BUDS} after 1 attempt (device gone again); staying paused`,
  ],
  [ev({type: 'ACTION', reason: 'START_REQUESTED', ...session}), `Start requested on ${BUDS}`],
  [ev({type: 'ACTION', reason: 'START_OK', ...session}), `Recording started on ${BUDS}`],
  [
    ev({type: 'ACTION', reason: 'STOP_OK', extra: {file: 'rec_1.m4a', durationMs: '65400'}}),
    'Recording stopped (rec_1.m4a, 65.4 s)',
  ],
  [ev({type: 'ACTION', reason: 'STOP_OK'}), 'Recording stopped'],
  [
    ev({type: 'ACTION', reason: 'SWITCH_REQUESTED', extra: {fromName: BUDS, toName: 'Phone microphone', origin: 'user'}}),
    `Switch input: ${BUDS} \u2192 Phone microphone (user)`,
  ],
  [ev({type: 'ACTION', reason: 'SWITCH_OK', extra: {toName: 'Headset B'}}), 'Switched input to Headset B'],
  [ev({type: 'ACTION', reason: 'SWITCH_NOOP', ...session}), `Already recording on ${BUDS}`],
  [ev({type: 'STATE', reason: 'STATE_PREPARING'}), 'Preparing to record'],
  [ev({type: 'STATE', reason: 'STATE_AWAITING_ROUTE'}), 'Requesting the communication route'],
  [ev({type: 'STATE', reason: 'STATE_STOPPING'}), 'Stopping'],
];

describe('formatEventMessage', () => {
  it.each(CASES.map(([event, text]) => [event.reason, event, text] as const))(
    '%s',
    (_reason, event, text) => {
      expect(formatEventMessage(event)).toBe(text);
    },
  );

  it('covers every known reason code at least once', () => {
    const covered = new Set(CASES.map(([event]) => event.reason));
    const missing = KNOWN_REASON_CODES.filter(code => !covered.has(code));
    expect(missing).toEqual([]);
  });

  it('never returns the native fallback for a known reason code', () => {
    for (const [event] of CASES) {
      expect(formatEventMessage(event)).not.toBe(event.message);
    }
  });

  it.each([
    ['ENGINE_FAILED', 'Recording engine failed'],
    ['FOREGROUND_SERVICE_FAILED', 'Could not start the foreground recording service'],
    ['START_FAILED', 'Start failed'],
    ['PAUSE_FAILED', 'Pause failed'],
    ['RESUME_FAILED', 'Resume failed'],
    ['SWITCH_ROUTE_FAILED', 'Input switch not verified; staying paused'],
    ['RESUME_ROUTE_UNAVAILABLE', 'Resume failed: could not re-establish the requested input'],
  ])('error code %s has a label and appends the native detail', (code, label) => {
    const event = ev({type: 'ERROR', reason: code, severity: 'error', message: 'codec died'});
    expect(formatEventMessage(event)).toBe(`${label} \u2014 codec died`);
  });

  it('does not repeat a native message already contained in the label', () => {
    const event = ev({type: 'ERROR', reason: 'PAUSE_FAILED', message: 'Pause failed'});
    expect(formatEventMessage(event)).toBe('Pause failed');
  });

  it('falls back to the native message for an unknown code', () => {
    const event = ev({type: 'STATE', reason: 'SOMETHING_NEW', message: 'Something new happened'});
    expect(formatEventMessage(event)).toBe('Something new happened');
  });

  it('falls back to the code when an unknown event has no message', () => {
    const event = ev({type: 'STATE', reason: 'SOMETHING_NEW', message: ''});
    expect(formatEventMessage(event)).toBe('SOMETHING_NEW');
  });

  it('derives names from stable ids when the native names are missing', () => {
    const event = ev({
      type: 'PAUSE',
      reason: 'RECORDER_ON_WRONG_DEVICE',
      requestedStableId: BUDS_ID,
      recorderRoutedStableId: 'BUILTIN_MIC:Built-in mic#15',
    });
    expect(formatEventMessage(event)).toBe(
      'Paused: recording input moved to Phone microphone while AA:BB was selected',
    );
  });
});

describe('time and duration formatting', () => {
  it('formats local HH:MM:SS.mmm with zero padding', () => {
    expect(formatClockTime(new Date(2024, 0, 2, 3, 4, 5, 6).getTime())).toBe('03:04:05.006');
    expect(formatClockTime(new Date(2024, 0, 2, 23, 59, 59, 999).getTime())).toBe('23:59:59.999');
  });

  it('formats durations with one decimal and clamps negatives', () => {
    expect(formatDuration(2100)).toBe('2.1 s');
    expect(formatDuration(0)).toBe('0.0 s');
    expect(formatDuration(-5)).toBe('0.0 s');
  });

  it('labels device kinds', () => {
    expect(deviceKindLabel('BLUETOOTH_SCO')).toBe('Bluetooth');
    expect(deviceKindLabel('BLE_HEADSET')).toBe('Bluetooth LE');
    expect(deviceKindLabel('USB_HEADSET')).toBe('USB');
    expect(deviceKindLabel('WIRED_HEADSET')).toBe('Wired');
    expect(deviceKindLabel('BUILTIN_MIC')).toBe('Built-in');
    expect(deviceKindLabel(null)).toBe('unknown');
    expect(deviceKindLabel('SOMETHING')).toBe('SOMETHING');
  });
});

describe('filters', () => {
  const pause = ev({type: 'PAUSE', reason: 'COMMUNICATION_ROUTE_LOST', severity: 'warning'});
  const resume = ev({type: 'RESUME', reason: 'AUTO_RESUME'});
  const auto = ev({type: 'AUTO_RESUME', reason: 'AUTO_RESUME_GAVE_UP', severity: 'warning'});
  const pending = ev({type: 'ROUTE', reason: 'ROUTE_LOSS_PENDING'});
  const connected = ev({type: 'DEVICE', reason: 'DEVICE_CONNECTED'});
  const commChanged = ev({type: 'ROUTE', reason: 'COMMUNICATION_DEVICE_CHANGED'});
  const failure = ev({type: 'ERROR', reason: 'ENGINE_FAILED', severity: 'error'});
  const start = ev({type: 'ACTION', reason: 'START_OK'});
  const all = [pause, resume, auto, pending, connected, commChanged, failure, start];

  it('all keeps everything in order (as a copy)', () => {
    const result = filterEvents(all, 'all');
    expect(result).toEqual(all);
    expect(result).not.toBe(all);
  });

  it('pauses & resumes: pause, resume, auto-resume bookkeeping and debounce events', () => {
    expect(filterEvents(all, 'pauses')).toEqual([pause, resume, auto, pending]);
  });

  it('devices: device events and route/device changes, not the debounce', () => {
    expect(filterEvents(all, 'devices')).toEqual([connected, commChanged]);
  });

  it('errors: error severity or error type only', () => {
    expect(filterEvents(all, 'errors')).toEqual([failure]);
    expect(matchesFilter(ev({type: 'ERROR', reason: 'SWITCH_ROUTE_FAILED', severity: 'warning'}), 'errors')).toBe(true);
    expect(matchesFilter(ev({type: 'STATE', reason: 'X', severity: 'error'}), 'errors')).toBe(true);
    expect(matchesFilter(pause, 'errors')).toBe(false);
  });
});

describe('pause badge', () => {
  it('counts only automatic pauses newer than the last view', () => {
    const t = 1_000_000;
    const events = [
      ev({type: 'PAUSE', reason: 'RECORDER_ON_WRONG_DEVICE', timeMs: t + 3}),
      ev({type: 'PAUSE', reason: 'COMMUNICATION_ROUTE_LOST', timeMs: t + 2}),
      ev({type: 'PAUSE', reason: 'USER_PAUSE', timeMs: t + 2}),
      ev({type: 'PAUSE', reason: 'SWITCH_PAUSE', timeMs: t + 2}),
      ev({type: 'RESUME', reason: 'AUTO_RESUME', timeMs: t + 2}),
      ev({type: 'PAUSE', reason: 'ROUTE_UNVERIFIED_TIMEOUT', timeMs: t - 1}),
    ];
    expect(countUnseenPauses(events, t)).toBe(2);
    expect(countUnseenPauses(events, t + 3)).toBe(0);
    expect(isAutomaticPause(events[2] as RecorderEvent)).toBe(false);
    expect(isAutomaticPause(events[0] as RecorderEvent)).toBe(true);
  });
});

describe('list merging', () => {
  const a = ev({type: 'DEVICE', reason: 'DEVICE_CONNECTED', timeMs: 3000});
  const b = ev({type: 'DEVICE', reason: 'DEVICE_DISCONNECTED', timeMs: 2000});
  const c = ev({type: 'DEVICE', reason: 'DEVICE_CONNECTED', timeMs: 1000});

  it('adds a live event at the front and ignores a duplicate id', () => {
    const next = ev({type: 'PAUSE', reason: 'USER_PAUSE', timeMs: 4000});
    const merged = mergeLiveEvent([a, b], next);
    expect(merged.map(e => e.id)).toEqual([next.id, a.id, b.id]);
    expect(mergeLiveEvent(merged, next).map(e => e.id)).toEqual([next.id, a.id, b.id]);
  });

  it('caps the in-memory list, dropping the oldest', () => {
    const merged = mergeLiveEvent([a, b, c], ev({type: 'PAUSE', reason: 'USER_PAUSE', timeMs: 5000}), 3);
    expect(merged).toHaveLength(3);
    expect(merged.map(e => e.timeMs)).toEqual([5000, 3000, 2000]);
  });

  it('merges a loaded list with live events that arrived meanwhile, newest first, without duplicates', () => {
    const live = ev({type: 'PAUSE', reason: 'USER_PAUSE', timeMs: 4000});
    const merged = mergeLoadedEvents([live, a], [a, b, c]);
    expect(merged.map(e => e.id)).toEqual([live.id, a.id, b.id, c.id]);
  });
});

describe('details and export', () => {
  it('lists devices, phases and extras and omits empty rows', () => {
    const event = ev({
      type: 'PAUSE',
      reason: 'RECORDER_ON_WRONG_DEVICE',
      severity: 'warning',
      phaseBefore: 'RECORDING',
      phaseAfter: 'PAUSED_ROUTE_LOST',
      sessionId: 's1',
      ...session,
      communicationStableId: null,
      recorderRoutedStableId: 'BUILTIN_MIC:x',
      extra: {recorderName: 'Phone microphone', trigger: 'recorderRouted=BUILTIN_MIC:x', pauseEventId: 'p-1'},
    });
    const rows = Object.fromEntries(eventDetails(event).map(row => [row.label, row.value]));
    expect(rows.Phase).toBe('RECORDING \u2192 PAUSED_ROUTE_LOST');
    expect(rows['Selected input']).toBe(`${BUDS} (${BUDS_ID})`);
    expect(rows['Recorder input']).toBe('Phone microphone (BUILTIN_MIC:x)');
    expect(rows.Trigger).toBe('recorderRouted=BUILTIN_MIC:x');
    expect(rows.pauseEventId).toBe('p-1');
    expect(rows.Session).toBe('s1');
    expect(rows['Communication device']).toBeUndefined();
    expect(rows.Device).toBeUndefined();
  });

  it('shows the pause duration of a resume', () => {
    const event = ev({
      type: 'RESUME',
      reason: 'AUTO_RESUME',
      extra: {pausedMs: '2100', pauseReason: 'COMMUNICATION_ROUTE_LOST'},
    });
    const rows = Object.fromEntries(eventDetails(event).map(row => [row.label, row.value]));
    expect(rows['Paused for']).toBe('2.1 s');
    expect(rows['Pause reason']).toBe('COMMUNICATION_ROUTE_LOST');
  });

  it('exports chronologically with formatted text', () => {
    const newer = ev({type: 'PAUSE', reason: 'USER_PAUSE', timeMs: 2000});
    const older = ev({type: 'RESUME', reason: 'USER_RESUME', timeMs: 1000});
    const parsed = JSON.parse(buildEventLogExport([newer, older], 5000));
    expect(parsed.count).toBe(2);
    expect(parsed.exportedAt).toBe(new Date(5000).toISOString());
    expect(parsed.events.map((e: {id: string}) => e.id)).toEqual([older.id, newer.id]);
    expect(parsed.events[1].text).toBe('Paused by user');
  });
});
