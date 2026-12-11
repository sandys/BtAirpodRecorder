import type {
  AudioDeviceIdentity,
  Diagnostics,
  RecorderConfig,
  RecorderState,
} from './types';
import {
  CaptureAudioMode,
  CaptureAudioSource,
  RecorderEngine,
  RecorderStatePhase,
} from './types';

export interface LogEntry {
  ts: number;
  level: 'info' | 'warn' | 'error';
  message: string;
}

export interface ConsoleConfig {
  engine: RecorderEngine;
  bitRate: number;
  sampleRate: number;
  channelCount: number;
  audioSource: CaptureAudioSource;
  audioMode: CaptureAudioMode;
  enableNoiseSuppressor: boolean;
  enableAcousticEchoCanceler: boolean;
  enableAutomaticGainControl: boolean;
  allowSameDeviceResume: boolean;
}

export interface ConsoleState {
  commDevices: AudioDeviceIdentity[];
  inputDevices: AudioDeviceIdentity[];
  outputDevices: AudioDeviceIdentity[];
  selectedStableId: string | null;
  config: ConsoleConfig;
  recorderState: RecorderState | null;
  diagnostics: Diagnostics | null;
  logs: LogEntry[];
  nativeLinked: boolean;
}

export const LOG_LIMIT = 200;
export const ENGINE_CHOICES = Object.values(RecorderEngine);
export const AUDIO_SOURCE_CHOICES = Object.values(CaptureAudioSource);
export const AUDIO_MODE_CHOICES = Object.values(CaptureAudioMode);
export const SAMPLE_RATE_CHOICES = [8000, 16000, 24000, 32000, 44100, 48000] as const;
export const BIT_RATE_CHOICES = [64000, 96000, 128000, 192000, 256000] as const;
export const CHANNEL_CHOICES = [1, 2] as const;

export const DEFAULT_CONFIG: ConsoleConfig = {
  engine: RecorderEngine.MEDIA_RECORDER,
  bitRate: 128000,
  sampleRate: 48000,
  channelCount: 1,
  audioSource: CaptureAudioSource.MIC,
  audioMode: CaptureAudioMode.IN_COMMUNICATION,
  enableNoiseSuppressor: false,
  enableAcousticEchoCanceler: false,
  enableAutomaticGainControl: false,
  allowSameDeviceResume: true,
};

export const initialConsoleState: ConsoleState = {
  commDevices: [],
  inputDevices: [],
  outputDevices: [],
  selectedStableId: null,
  config: DEFAULT_CONFIG,
  recorderState: null,
  diagnostics: null,
  logs: [],
  nativeLinked: false,
};

export type ConsoleAction =
  | {
      type: 'DEVICES_LOADED';
      comm: AudioDeviceIdentity[];
      input: AudioDeviceIdentity[];
      output?: AudioDeviceIdentity[];
    }
  | {type: 'SELECT_DEVICE'; stableId: string | null}
  | {type: 'SET_ENGINE'; engine: RecorderEngine}
  | {type: 'SET_SAMPLE_RATE'; sampleRate: number}
  | {type: 'SET_BIT_RATE'; bitRate: number}
  | {type: 'SET_CHANNELS'; channelCount: number}
  | {type: 'SET_AUDIO_SOURCE'; audioSource: CaptureAudioSource}
  | {type: 'SET_AUDIO_MODE'; audioMode: CaptureAudioMode}
  | {type: 'TOGGLE_EFFECT'; effect: 'ns' | 'aec' | 'agc'}
  | {type: 'TOGGLE_SAME_DEVICE_RESUME'}
  | {type: 'STATE_UPDATED'; state: RecorderState}
  | {type: 'DIAGNOSTICS_UPDATED'; diagnostics: Diagnostics}
  | {type: 'LOG'; level: LogEntry['level']; message: string; ts: number}
  | {type: 'CLEAR_LOGS'}
  | {type: 'NATIVE_LINKED'; linked: boolean};

function isSelectable(stableId: string | null, devices: AudioDeviceIdentity[]): boolean {
  if (stableId === null) {
    return true;
  }
  return devices.some(d => d.stableId === stableId && d.isCommunicationCapable);
}

export function consoleReducer(state: ConsoleState, action: ConsoleAction): ConsoleState {
  switch (action.type) {
    case 'DEVICES_LOADED':
      return {
        ...state,
        commDevices: action.comm,
        inputDevices: action.input,
        outputDevices: action.output ?? state.outputDevices,
        selectedStableId: isSelectable(state.selectedStableId, action.comm)
          ? state.selectedStableId
          : null,
      };
    case 'SELECT_DEVICE':
      if (!isSelectable(action.stableId, state.commDevices)) {
        return state;
      }
      return {
        ...state,
        selectedStableId: action.stableId,
        config: {
          ...state.config,
          channelCount: action.stableId === null ? state.config.channelCount : 1,
        },
      };
    case 'SET_ENGINE':
      return {...state, config: {...state.config, engine: action.engine}};
    case 'SET_SAMPLE_RATE':
      return {...state, config: {...state.config, sampleRate: action.sampleRate}};
    case 'SET_BIT_RATE':
      return {...state, config: {...state.config, bitRate: action.bitRate}};
    case 'SET_CHANNELS':
      return {...state, config: {...state.config, channelCount: action.channelCount}};
    case 'SET_AUDIO_SOURCE':
      return {...state, config: {...state.config, audioSource: action.audioSource}};
    case 'SET_AUDIO_MODE':
      return {...state, config: {...state.config, audioMode: action.audioMode}};
    case 'TOGGLE_EFFECT': {
      const config = action.effect === 'ns'
        ? {...state.config, enableNoiseSuppressor: !state.config.enableNoiseSuppressor}
        : action.effect === 'aec'
          ? {...state.config, enableAcousticEchoCanceler: !state.config.enableAcousticEchoCanceler}
          : {
              ...state.config,
              enableAutomaticGainControl: !state.config.enableAutomaticGainControl,
            };
      return {...state, config};
    }
    case 'TOGGLE_SAME_DEVICE_RESUME':
      return {
        ...state,
        config: {
          ...state.config,
          allowSameDeviceResume: !state.config.allowSameDeviceResume,
        },
      };
    case 'STATE_UPDATED':
      return {...state, recorderState: action.state, nativeLinked: true};
    case 'DIAGNOSTICS_UPDATED':
      return {...state, diagnostics: action.diagnostics, nativeLinked: true};
    case 'LOG': {
      const logs = [...state.logs, {
        ts: action.ts,
        level: action.level,
        message: action.message,
      }];
      return {
        ...state,
        logs: logs.length > LOG_LIMIT ? logs.slice(-LOG_LIMIT) : logs,
      };
    }
    case 'CLEAR_LOGS':
      return {...state, logs: []};
    case 'NATIVE_LINKED':
      return {...state, nativeLinked: action.linked};
  }
}

export function buildRecorderConfig(state: ConsoleState): RecorderConfig {
  const c = state.config;
  const effectsApply = c.engine === RecorderEngine.AUDIO_RECORD;
  return {
    engine: c.engine,
    selectedStableId: state.selectedStableId,
    bitRate: c.bitRate,
    sampleRate: c.sampleRate,
    channelCount: c.channelCount,
    audioSource: c.audioSource,
    audioMode: c.audioMode,
    enableNoiseSuppressor: effectsApply && c.enableNoiseSuppressor,
    enableAcousticEchoCanceler: effectsApply && c.enableAcousticEchoCanceler,
    enableAutomaticGainControl: effectsApply && c.enableAutomaticGainControl,
    allowSameDeviceResume: c.allowSameDeviceResume,
  };
}

export function routeVerdict(state: RecorderState | null): {
  label: string;
  verified: boolean;
} {
  if (!state) {
    return {label: 'unknown (no native state yet)', verified: false};
  }
  const route = state.route;
  if (route.awaitingCommunicationConfirmation) {
    return {label: 'awaiting communication-route confirmation', verified: false};
  }
  if (route.verifiedOnRequestedDevice) {
    return {
      label: `VERIFIED on ${route.requestedStableId ?? 'built-in microphone'}`,
      verified: true,
    };
  }
  if (state.phase === RecorderStatePhase.ERROR) {
    return {label: `ERROR: ${state.errorCode ?? 'route not verified'}`, verified: false};
  }
  return {label: 'not verified on requested device', verified: false};
}

/**
 * @param selection the live device selection (src/deviceSelection.ts). The console
 * state's own `selectedStableId` is legacy and no longer drives recording, so the
 * export reports the real selection when provided.
 */
export function buildDiagnosticExport(
  state: ConsoleState,
  selection?: {selectedStableId: string | null; origin: 'auto' | 'user'},
): string {
  return JSON.stringify(
    {
      exportedAt: new Date().toISOString(),
      nativeLinked: state.nativeLinked,
      selectedStableId: selection ? selection.selectedStableId : state.selectedStableId,
      selectionOrigin: selection?.origin ?? null,
      config: state.config,
      recorderState: state.recorderState,
      diagnostics: state.diagnostics,
      communicationDevices: state.commDevices,
      inputDevices: state.inputDevices,
      outputDevices: state.outputDevices,
      logs: state.logs.map(entry => ({
        ...entry,
        ts: new Date(entry.ts).toISOString(),
      })),
    },
    null,
    2,
  );
}
