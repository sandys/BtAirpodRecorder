/**
 * Persisted app settings (pure; no React or native imports).
 *
 * Stored as ONE JSON string by the native module (SharedPreferences key
 * `settings_json`). Parsing is tolerant: anything missing, of the wrong type or
 * outside the allowed choices falls back to its default, so an old or damaged
 * blob can never break startup.
 *
 * Schema (version 1):
 *   {"version":1,"autoRecordOnOpen":false,
 *    "recording":{"engine","audioSource","audioMode","sampleRate","bitRate",
 *                 "channelCount","enableNoiseSuppressor","enableAcousticEchoCanceler",
 *                 "enableAutomaticGainControl","allowSameDeviceResume"}}
 */
import {
  AUDIO_MODE_CHOICES,
  AUDIO_SOURCE_CHOICES,
  BIT_RATE_CHOICES,
  CHANNEL_CHOICES,
  DEFAULT_CONFIG,
  ENGINE_CHOICES,
  SAMPLE_RATE_CHOICES,
} from './consoleReducer';
import type {ConsoleConfig} from './consoleReducer';

export const SETTINGS_VERSION = 1;

export interface AppSettings {
  /** Start recording when the app is opened (default OFF; Shazam-style layout). */
  autoRecordOnOpen: boolean;
  recording: ConsoleConfig;
}

export const DEFAULT_SETTINGS: AppSettings = {
  autoRecordOnOpen: false,
  recording: DEFAULT_CONFIG,
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function bool(value: unknown, fallback: boolean): boolean {
  return typeof value === 'boolean' ? value : fallback;
}

function oneOf<T extends string | number>(value: unknown, choices: readonly T[], fallback: T): T {
  return choices.find(choice => choice === value) ?? fallback;
}

/** Never throws. null/undefined/garbage -> defaults. */
export function parseSettings(json: string | null | undefined): AppSettings {
  if (typeof json !== 'string' || json.length === 0) {
    return DEFAULT_SETTINGS;
  }
  let raw: unknown;
  try {
    raw = JSON.parse(json);
  } catch {
    return DEFAULT_SETTINGS;
  }
  if (!isRecord(raw)) {
    return DEFAULT_SETTINGS;
  }
  const r = isRecord(raw.recording) ? raw.recording : {};
  const d = DEFAULT_CONFIG;
  return {
    autoRecordOnOpen: bool(raw.autoRecordOnOpen, DEFAULT_SETTINGS.autoRecordOnOpen),
    recording: {
      engine: oneOf(r.engine, ENGINE_CHOICES, d.engine),
      audioSource: oneOf(r.audioSource, AUDIO_SOURCE_CHOICES, d.audioSource),
      audioMode: oneOf(r.audioMode, AUDIO_MODE_CHOICES, d.audioMode),
      sampleRate: oneOf(r.sampleRate, SAMPLE_RATE_CHOICES, d.sampleRate),
      bitRate: oneOf(r.bitRate, BIT_RATE_CHOICES, d.bitRate),
      channelCount: oneOf(r.channelCount, CHANNEL_CHOICES, d.channelCount),
      enableNoiseSuppressor: bool(r.enableNoiseSuppressor, d.enableNoiseSuppressor),
      enableAcousticEchoCanceler: bool(r.enableAcousticEchoCanceler, d.enableAcousticEchoCanceler),
      enableAutomaticGainControl: bool(r.enableAutomaticGainControl, d.enableAutomaticGainControl),
      allowSameDeviceResume: bool(r.allowSameDeviceResume, d.allowSameDeviceResume),
    },
  };
}

export function serializeSettings(settings: AppSettings): string {
  const c = settings.recording;
  return JSON.stringify({
    version: SETTINGS_VERSION,
    autoRecordOnOpen: settings.autoRecordOnOpen,
    recording: {
      engine: c.engine,
      audioSource: c.audioSource,
      audioMode: c.audioMode,
      sampleRate: c.sampleRate,
      bitRate: c.bitRate,
      channelCount: c.channelCount,
      enableNoiseSuppressor: c.enableNoiseSuppressor,
      enableAcousticEchoCanceler: c.enableAcousticEchoCanceler,
      enableAutomaticGainControl: c.enableAutomaticGainControl,
      allowSameDeviceResume: c.allowSameDeviceResume,
    },
  });
}
