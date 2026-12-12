/**
 * Pure formatting / filtering for the recorder event log (decision 29).
 *
 * The native side (RecorderEvents.kt) sends a stable `reason` code, structured
 * fields and an English `message`. This module is the UI source of truth: it builds
 * the one-line text from the code + fields and falls back to the native `message`
 * only for reason codes it does not know.
 *
 * Extra keys (RecorderEvents.kt `EventExtra`): recorderName, communicationName,
 * pauseReason, pauseEventId, pausedMs, sinceDisconnectMs, sinceConnectMs, flap,
 * sessionDevice, attempt, failure, why, trigger, pendingMs, from, fromName, to,
 * toName, origin, file, durationMs, code, stoppedWhilePaused.
 */
import type {RecorderEvent, RecorderEventSeverity} from './types';

export const PHONE_MIC_LABEL = 'Phone microphone';
export const MAX_EVENTS_IN_MEMORY = 500;
export const EXPORT_EVENT_LIMIT = 200;

export const EVENT_FILTERS = ['all', 'pauses', 'devices', 'errors'] as const;
export type EventFilter = (typeof EVENT_FILTERS)[number];

export const EVENT_FILTER_LABELS: Record<EventFilter, string> = {
  all: 'All',
  pauses: 'Pauses & resumes',
  devices: 'Devices',
  errors: 'Errors',
};

/** Reason codes that mean "the user (or a switch) paused", not a route problem. */
const DELIBERATE_PAUSE_REASONS: ReadonlySet<string> = new Set(['USER_PAUSE', 'SWITCH_PAUSE']);

/** Every reason code the formatter knows (the native catalogue, decision 29). */
export const KNOWN_REASON_CODES: readonly string[] = [
  'DEVICE_CONNECTED',
  'DEVICE_DISCONNECTED',
  'COMMUNICATION_DEVICE_CHANGED',
  'RECORDER_ROUTE_CHANGED',
  'ROUTE_LOSS_PENDING',
  'ROUTE_LOSS_CLEARED',
  'RECORDER_ON_WRONG_DEVICE',
  'COMMUNICATION_ROUTE_LOST',
  'ROUTE_UNVERIFIED_TIMEOUT',
  'USER_PAUSE',
  'SWITCH_PAUSE',
  'USER_RESUME',
  'AUTO_RESUME',
  'SWITCH_RESUME',
  'AUTO_RESUME_DEVICE_RETURNED',
  'AUTO_RESUME_DISABLED',
  'AUTO_RESUME_ATTEMPT_FAILED',
  'AUTO_RESUME_GAVE_UP',
  'START_REQUESTED',
  'START_OK',
  'STOP_OK',
  'SWITCH_REQUESTED',
  'SWITCH_OK',
  'SWITCH_NOOP',
  'STATE_PREPARING',
  'STATE_AWAITING_ROUTE',
  'STATE_STOPPING',
];

/** Error / failure codes (reason of ERROR events and of failed resumes) with a short label. */
const ERROR_LABELS: Record<string, string> = {
  ENGINE_FAILED: 'Recording engine failed',
  FOREGROUND_SERVICE_FAILED: 'Could not start the foreground recording service',
  START_FAILED: 'Start failed',
  START_CANCELLED: 'Start was cancelled by stop',
  RECORDER_START_FAILED: 'The recorder failed to start',
  ROUTE_REQUEST_FAILED: 'The communication route was not confirmed',
  ROUTE_VERIFICATION_FAILED: 'The input route did not match the selected device',
  DEVICE_UNAVAILABLE: 'The selected input is unavailable',
  PERMISSION_DENIED: 'Microphone permission is required',
  BLUETOOTH_PERMISSION_DENIED: 'Bluetooth permission is required',
  INVALID_CONFIG: 'Invalid recording settings',
  PAUSE_FAILED: 'Pause failed',
  RESUME_FAILED: 'Resume failed',
  STOP_FAILED: 'Recording could not be finalized and was discarded',
  SWITCH_FAILED: 'Input switch failed',
  SWITCH_ROUTE_FAILED: 'Input switch not verified; staying paused',
  SWITCH_NOT_ALLOWED: 'Input can only be switched while recording or paused',
  RESUME_ROUTE_UNAVAILABLE: 'Resume failed: could not re-establish the requested input',
  RESUME_ROUTE_NOT_VERIFIED: 'Resume failed: the input route was not verified',
};

const FAILURE_TEXT: Record<string, string> = {
  RESUME_ROUTE_UNAVAILABLE: 'could not re-establish the requested input',
  RESUME_ROUTE_NOT_VERIFIED: 'route not verified after resume',
  RESUME_FAILED: 'the recorder failed to resume',
};

const GIVE_UP_TEXT: Record<string, string> = {
  RETRIES_EXHAUSTED: 'retries used up',
  DEVICE_UNAVAILABLE: 'device gone again',
  DISABLED: 'auto-resume is off',
};

export function pad(value: number, width: number): string {
  return String(value).padStart(width, '0');
}

/** Local wall-clock `HH:MM:SS.mmm`. */
export function formatClockTime(ms: number): string {
  const d = new Date(ms);
  return `${pad(d.getHours(), 2)}:${pad(d.getMinutes(), 2)}:${pad(d.getSeconds(), 2)}.${pad(d.getMilliseconds(), 3)}`;
}

/** `2.1 s` (one decimal). */
export function formatDuration(ms: number): string {
  return `${(Math.max(0, ms) / 1000).toFixed(1)} s`;
}

export function deviceKindLabel(kind: string | null): string {
  switch (kind) {
    case 'BLUETOOTH_SCO':
    case 'BLUETOOTH_A2DP':
      return 'Bluetooth';
    case 'BLE_HEADSET':
      return 'Bluetooth LE';
    case 'USB_HEADSET':
    case 'USB_DEVICE':
      return 'USB';
    case 'WIRED_HEADSET':
    case 'WIRED_HEADPHONES':
      return 'Wired';
    case 'BUILTIN_MIC':
      return 'Built-in';
    case null:
    case '':
      return 'unknown';
    default:
      return kind;
  }
}

function num(value: string | undefined): number | null {
  if (value === undefined || value === '') {
    return null;
  }
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
}

function stripId(stableId: string | null): string | null {
  if (!stableId) {
    return null;
  }
  return stableId.startsWith('BUILTIN_MIC:') ? PHONE_MIC_LABEL : stableId.slice(stableId.indexOf(':') + 1);
}

function requestedLabel(e: RecorderEvent): string {
  return e.requestedName ?? stripId(e.requestedStableId) ?? PHONE_MIC_LABEL;
}

function recorderLabel(e: RecorderEvent): string {
  return e.extra.recorderName ?? stripId(e.recorderRoutedStableId) ?? 'none';
}

function communicationLabel(e: RecorderEvent): string {
  return e.extra.communicationName ?? stripId(e.communicationStableId) ?? 'none';
}

function deviceLabel(e: RecorderEvent): string {
  return e.deviceName ?? stripId(e.deviceStableId) ?? 'Device';
}

function after(ms: number | null): string {
  return ms === null ? '' : ` after ${formatDuration(ms)}`;
}

function plural(n: number, word: string): string {
  return `${n} ${word}${n === 1 ? '' : 's'}`;
}

/** One-line human text for [e]; unknown codes use the native message. */
export function formatEventMessage(e: RecorderEvent): string {
  const x = e.extra;
  switch (e.reason) {
    case 'DEVICE_CONNECTED': {
      const gap = num(x.sinceDisconnectMs);
      return gap === null
        ? `${deviceLabel(e)} connected (${deviceKindLabel(e.deviceKind)})`
        : `${deviceLabel(e)} reconnected${after(gap)}`;
    }
    case 'DEVICE_DISCONNECTED': {
      const up = num(x.sinceConnectMs);
      const flap = x.flap === 'true' && up !== null ? ` after only ${formatDuration(up)} connected` : '';
      return `${deviceLabel(e)} disconnected (${deviceKindLabel(e.deviceKind)})${flap}`;
    }
    case 'COMMUNICATION_DEVICE_CHANGED':
      return `Communication device: ${x.fromName ?? 'none'} \u2192 ${x.toName ?? 'none'}`;
    case 'RECORDER_ROUTE_CHANGED':
      return `Recorder input: ${x.fromName ?? 'none'} \u2192 ${x.toName ?? 'none'}`;
    case 'ROUTE_LOSS_PENDING': {
      const wait = num(x.pendingMs);
      return `Recording input not confirmed on ${requestedLabel(e)}; will pause` +
        `${wait === null ? '' : ` in ${formatDuration(wait)}`} unless it recovers`;
    }
    case 'ROUTE_LOSS_CLEARED':
      return `Recording input recovered on ${requestedLabel(e)}${after(num(x.pendingMs))}`;
    case 'RECORDER_ON_WRONG_DEVICE':
      return `Paused: recording input moved to ${recorderLabel(e)} while ${requestedLabel(e)} was selected`;
    case 'COMMUNICATION_ROUTE_LOST':
      return `Paused: ${requestedLabel(e)} is no longer the active communication device ` +
        `(now ${communicationLabel(e)})`;
    case 'ROUTE_UNVERIFIED_TIMEOUT': {
      const waited = num(x.pendingMs);
      return `Paused: could not confirm the recording input on ${requestedLabel(e)}` +
        `${waited === null ? '' : ` for ${formatDuration(waited)}`}`;
    }
    case 'USER_PAUSE':
      return 'Paused by user';
    case 'SWITCH_PAUSE':
      return 'Paused to switch input';
    case 'USER_RESUME':
      return `Resumed on ${requestedLabel(e)}${after(num(x.pausedMs))}`;
    case 'AUTO_RESUME':
      return `Auto-resumed on ${requestedLabel(e)}${after(num(x.pausedMs))}`;
    case 'SWITCH_RESUME':
      return `Resumed on ${requestedLabel(e)} after switching input`;
    case 'AUTO_RESUME_DEVICE_RETURNED':
      return `${requestedLabel(e)} returned; trying to resume automatically`;
    case 'AUTO_RESUME_DISABLED':
      return `${requestedLabel(e)} returned but same-device auto-resume is off; staying paused`;
    case 'AUTO_RESUME_ATTEMPT_FAILED': {
      const failure = x.failure ?? x.code ?? '';
      return `Auto-resume attempt ${x.attempt ?? '?'} failed: ${FAILURE_TEXT[failure] ?? (failure || 'unknown reason')}`;
    }
    case 'AUTO_RESUME_GAVE_UP': {
      const attempts = num(x.attempt) ?? 0;
      const why = GIVE_UP_TEXT[x.why ?? ''] ?? x.why ?? 'unknown reason';
      return `Gave up auto-resuming on ${requestedLabel(e)} after ${plural(attempts, 'attempt')} (${why}); staying paused`;
    }
    case 'START_REQUESTED':
      return `Start requested on ${requestedLabel(e)}`;
    case 'START_OK':
      return `Recording started on ${requestedLabel(e)}`;
    case 'STOP_OK': {
      const parts = [x.file, num(x.durationMs) === null ? undefined : formatDuration(num(x.durationMs) ?? 0)]
        .filter((p): p is string => Boolean(p));
      return `Recording stopped${parts.length ? ` (${parts.join(', ')})` : ''}`;
    }
    case 'SWITCH_REQUESTED':
      return `Switch input: ${x.fromName ?? PHONE_MIC_LABEL} \u2192 ${x.toName ?? PHONE_MIC_LABEL}` +
        `${x.origin ? ` (${x.origin})` : ''}`;
    case 'SWITCH_OK':
      return `Switched input to ${x.toName ?? requestedLabel(e)}`;
    case 'SWITCH_NOOP':
      return `Already recording on ${requestedLabel(e)}`;
    case 'STATE_PREPARING':
      return 'Preparing to record';
    case 'STATE_AWAITING_ROUTE':
      return 'Requesting the communication route';
    case 'STATE_STOPPING':
      return 'Stopping';
    default:
      break;
  }
  const label = ERROR_LABELS[e.reason];
  if (label !== undefined) {
    return e.message && !label.includes(e.message) ? `${label} \u2014 ${e.message}` : label;
  }
  return e.message || e.reason;
}

export function severityIcon(severity: RecorderEventSeverity): string {
  switch (severity) {
    case 'error':
      return '\u2716';
    case 'warning':
      return '\u26A0';
    default:
      return '\u2139';
  }
}

export function severityColor(severity: RecorderEventSeverity): string {
  switch (severity) {
    case 'error':
      return '#f28b82';
    case 'warning':
      return '#fdd663';
    default:
      return '#8ab4f8';
  }
}

export function severityLabel(severity: RecorderEventSeverity): string {
  return severity === 'warning' ? 'Warning' : severity === 'error' ? 'Error' : 'Info';
}

const ROUTE_WATCH_REASONS: ReadonlySet<string> = new Set(['ROUTE_LOSS_PENDING', 'ROUTE_LOSS_CLEARED']);

export function matchesFilter(e: RecorderEvent, filter: EventFilter): boolean {
  switch (filter) {
    case 'pauses':
      return e.type === 'PAUSE' || e.type === 'RESUME' || e.type === 'AUTO_RESUME' ||
        ROUTE_WATCH_REASONS.has(e.reason);
    case 'devices':
      return e.type === 'DEVICE' || (e.type === 'ROUTE' && !ROUTE_WATCH_REASONS.has(e.reason));
    case 'errors':
      return e.severity === 'error' || e.type === 'ERROR';
    default:
      return true;
  }
}

export function filterEvents(events: readonly RecorderEvent[], filter: EventFilter): RecorderEvent[] {
  return filter === 'all' ? events.slice() : events.filter(e => matchesFilter(e, filter));
}

/** A pause caused by the route (not by the user or an input switch). */
export function isAutomaticPause(e: RecorderEvent): boolean {
  return e.type === 'PAUSE' && !DELIBERATE_PAUSE_REASONS.has(e.reason);
}

/** Badge number: automatic pauses newer than [sinceMs] (the last time the log was viewed). */
export function countUnseenPauses(events: readonly RecorderEvent[], sinceMs: number): number {
  return events.reduce((n, e) => (isAutomaticPause(e) && e.timeMs > sinceMs ? n + 1 : n), 0);
}

/**
 * Merge a freshly loaded newest-first list with what live events already added:
 * union by id, newest first, capped.
 */
export function mergeLoadedEvents(
  current: readonly RecorderEvent[],
  loaded: readonly RecorderEvent[],
  cap: number = MAX_EVENTS_IN_MEMORY,
): RecorderEvent[] {
  const loadedIds = new Set(loaded.map(e => e.id));
  const onlyLive = current.filter(e => !loadedIds.has(e.id));
  // Array.prototype.sort is stable: equal timestamps keep native (newest-first) order.
  return [...onlyLive, ...loaded].sort((a, b) => b.timeMs - a.timeMs).slice(0, cap);
}

/** Insert a live event into a newest-first list (de-duplicated by id, capped). */
export function mergeLiveEvent(
  newestFirst: readonly RecorderEvent[],
  incoming: RecorderEvent,
  cap: number = MAX_EVENTS_IN_MEMORY,
): RecorderEvent[] {
  if (newestFirst.some(e => e.id === incoming.id)) {
    return newestFirst.slice();
  }
  return [incoming, ...newestFirst].slice(0, cap);
}

export interface DetailRow {
  label: string;
  value: string;
}

function deviceRef(name: string | null, stableId: string | null): string | null {
  if (!stableId && !name) {
    return null;
  }
  return name && stableId ? `${name} (${stableId})` : (name ?? stableId);
}

/** Expandable details of an event; rows with no data are omitted. */
export function eventDetails(e: RecorderEvent): DetailRow[] {
  const rows: DetailRow[] = [];
  const add = (label: string, value: string | null | undefined) => {
    if (value !== null && value !== undefined && value !== '') {
      rows.push({label, value});
    }
  };
  add('Time', new Date(e.timeMs).toISOString());
  add('Code', e.reason);
  if (e.phaseBefore || e.phaseAfter) {
    add('Phase', `${e.phaseBefore ?? '-'} \u2192 ${e.phaseAfter ?? '-'}`);
  }
  add('Session', e.sessionId);
  add('Selected input', e.requestedStableId || e.requestedName
    ? deviceRef(e.requestedName, e.requestedStableId)
    : null);
  add('Communication device', deviceRef(e.extra.communicationName ?? null, e.communicationStableId));
  add('Recorder input', deviceRef(e.extra.recorderName ?? null, e.recorderRoutedStableId));
  add('Device', deviceRef(e.deviceName, e.deviceStableId));
  add('Device type', e.deviceKind ? deviceKindLabel(e.deviceKind) : null);
  const pausedMs = num(e.extra.pausedMs);
  if (pausedMs !== null) {
    add('Paused for', formatDuration(pausedMs));
  }
  add('Pause reason', e.extra.pauseReason);
  add('Trigger', e.extra.trigger);
  Object.keys(e.extra)
    .filter(key => !DETAIL_HIDDEN_EXTRA.has(key))
    .sort()
    .forEach(key => add(key, e.extra[key]));
  add('Native message', e.message);
  return rows;
}

/** Extra keys already shown as dedicated rows (or as part of the headline). */
const DETAIL_HIDDEN_EXTRA: ReadonlySet<string> = new Set([
  'recorderName',
  'communicationName',
  'pausedMs',
  'pauseReason',
  'trigger',
]);

/** Accessible one-sentence summary of a row. */
export function eventAccessibilityLabel(e: RecorderEvent): string {
  return `${formatClockTime(e.timeMs)}, ${severityLabel(e.severity)}. ${formatEventMessage(e)}`;
}

/** Share/export payload: chronological, each entry with its formatted text. */
export function buildEventLogExport(newestFirst: readonly RecorderEvent[], exportedAtMs: number): string {
  const chronological = newestFirst.slice().reverse();
  return JSON.stringify(
    {
      exportedAt: new Date(exportedAtMs).toISOString(),
      count: chronological.length,
      events: chronological.map(e => ({
        ...e,
        time: new Date(e.timeMs).toISOString(),
        text: formatEventMessage(e),
      })),
    },
    null,
    2,
  );
}
