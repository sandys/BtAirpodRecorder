export enum AudioDeviceKind {
  BUILTIN_MIC = 'BUILTIN_MIC',
  WIRED_HEADSET = 'WIRED_HEADSET',
  WIRED_HEADPHONES = 'WIRED_HEADPHONES',
  USB_HEADSET = 'USB_HEADSET',
  USB_DEVICE = 'USB_DEVICE',
  BLUETOOTH_SCO = 'BLUETOOTH_SCO',
  BLUETOOTH_A2DP = 'BLUETOOTH_A2DP',
  BLE_HEADSET = 'BLE_HEADSET',
  TELEPHONY = 'TELEPHONY',
  UNKNOWN = 'UNKNOWN',
}

export interface AudioDeviceIdentity {
  stableId: string;
  androidDeviceId: number;
  productName: string;
  kind: AudioDeviceKind;
  isSource: boolean;
  isSink: boolean;
  isCommunicationCapable: boolean;
  address: string | null;
  sampleRates: number[];
  channelCounts: number[];
}

export enum RecorderEngine {
  MEDIA_RECORDER = 'MEDIA_RECORDER',
  AUDIO_RECORD = 'AUDIO_RECORD',
}

/** Processing policy only; physical input is independently verified. */
export enum CaptureAudioSource {
  MIC = 'MIC',
  VOICE_RECOGNITION = 'VOICE_RECOGNITION',
  VOICE_COMMUNICATION = 'VOICE_COMMUNICATION',
  UNPROCESSED = 'UNPROCESSED',
}

export enum CaptureAudioMode {
  NORMAL = 'NORMAL',
  IN_COMMUNICATION = 'IN_COMMUNICATION',
}

export enum RecorderStatePhase {
  IDLE = 'IDLE',
  PREPARING = 'PREPARING',
  AWAITING_ROUTE = 'AWAITING_ROUTE',
  RECORDING = 'RECORDING',
  PAUSED = 'PAUSED',
  PAUSED_ROUTE_LOST = 'PAUSED_ROUTE_LOST',
  STOPPING = 'STOPPING',
  ERROR = 'ERROR',
}

export interface RouteStatus {
  requestedStableId: string | null;
  communicationStableId: string | null;
  recorderRoutedStableId: string | null;
  verifiedOnRequestedDevice: boolean;
  awaitingCommunicationConfirmation: boolean;
}

export interface RecorderConfig {
  engine: RecorderEngine;
  selectedStableId: string | null;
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

export interface RecorderState {
  phase: RecorderStatePhase;
  engine: RecorderEngine | null;
  route: RouteStatus;
  outputFilePath: string | null;
  elapsedMs: number;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface Diagnostics {
  audioMode: string;
  activeRecordingConfigCount: number;
  availableCommunicationDeviceIds: string[];
  effects: {
    noiseSuppressorAvailable: boolean;
    acousticEchoCancelerAvailable: boolean;
    automaticGainControlAvailable: boolean;
    noiseSuppressorEnabled: boolean;
    acousticEchoCancelerEnabled: boolean;
    automaticGainControlEnabled: boolean;
  };
  bluetoothConnectPermissionGranted: boolean;
  recordAudioPermissionGranted: boolean;
  permissionRequestResults?: Record<string, string>;
}

export interface RecordingFile {
  name: string;
  path: string;
  sizeBytes: number;
  modifiedAtMs: number;
  /** Audio duration; absent when it could not be read cheaply. */
  durationMs?: number;
}

export const RECORDER_EVENT = {
  STATE_CHANGED: 'RobustBluetoothHeadsetVoiceNotes:stateChanged',
  /** Payload: AudioDeviceIdentity[] (communication-capable devices). */
  DEVICES_CHANGED: 'RobustBluetoothHeadsetVoiceNotes:devicesChanged',
  /** Payload: RecorderEvent (one new entry of the recorder event log). */
  EVENT_LOGGED: 'RobustBluetoothHeadsetVoiceNotes:eventLogged',
  /** Payload: none. Playback ended on its own (end of file). */
  PLAYBACK_ENDED: 'RobustBluetoothHeadsetVoiceNotes:playbackEnded',
} as const;

export type RecorderEventSeverity = 'info' | 'warning' | 'error';

export type RecorderEventType =
  | 'DEVICE'
  | 'ROUTE'
  | 'PAUSE'
  | 'RESUME'
  | 'AUTO_RESUME'
  | 'ACTION'
  | 'ERROR'
  | 'STATE';

/**
 * One entry of the native recorder event log (observability only).
 * `reason` is a stable code (see src/eventLogFormat.ts); `message` is the native
 * English fallback text. Ids/names may be null when not applicable.
 */
export interface RecorderEvent {
  id: string;
  /** Wall clock, epoch ms. */
  timeMs: number;
  /** Monotonic elapsedRealtime ms (for intervals). */
  uptimeMs: number;
  type: RecorderEventType;
  severity: RecorderEventSeverity;
  reason: string;
  message: string;
  sessionId: string | null;
  phaseBefore: string | null;
  phaseAfter: string | null;
  requestedStableId: string | null;
  requestedName: string | null;
  communicationStableId: string | null;
  recorderRoutedStableId: string | null;
  deviceStableId: string | null;
  deviceName: string | null;
  deviceKind: string | null;
  extra: Record<string, string>;
}
