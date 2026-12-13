import {
  NativeEventEmitter,
  NativeModules,
  PermissionsAndroid,
  Platform,
} from 'react-native';
import type {Permission} from 'react-native/Libraries/PermissionsAndroid/PermissionsAndroid';
import type {
  AudioDeviceIdentity,
  Diagnostics,
  RecorderConfig,
  RecorderEvent,
  RecordingFile,
  RecorderState,
} from './types';
import {RECORDER_EVENT} from './types';

const LINKING_ERROR = "The native module 'RobustBluetoothHeadsetVoiceNotes' is not linked. Rebuild the Android app.";

interface RobustBluetoothHeadsetVoiceNotesNative {
  requestPermissions(includeBluetooth: boolean): Promise<Diagnostics>;
  getDiagnostics(): Promise<Diagnostics>;
  listInputDevices(): Promise<AudioDeviceIdentity[]>;
  listOutputDevices(): Promise<AudioDeviceIdentity[]>;
  listCommunicationDevices(): Promise<AudioDeviceIdentity[]>;
  getState(): Promise<RecorderState>;
  startRecording(config: RecorderConfig): Promise<RecorderState>;
  pauseRecording(): Promise<RecorderState>;
  resumeRecording(): Promise<RecorderState>;
  switchInput(stableId: string | null, origin: string | null): Promise<RecorderState>;
  getEventLog(limit: number): Promise<RecorderEvent[]>;
  clearEventLog(): Promise<void>;
  stopRecording(): Promise<RecorderState>;
  listRecordings(): Promise<RecordingFile[]>;
  playRecording(path: string): Promise<void>;
  stopPlayback(): Promise<void>;
  deleteRecording(path: string): Promise<void>;
  /** The persisted settings JSON string, or null when never saved. */
  getSettings(): Promise<string | null>;
  setSettings(json: string): Promise<void>;
}

const Native = NativeModules.RobustBluetoothHeadsetVoiceNotes as RobustBluetoothHeadsetVoiceNotesNative | undefined;

function native(): RobustBluetoothHeadsetVoiceNotesNative {
  if (!Native) {
    throw new Error(LINKING_ERROR);
  }
  return Native;
}

async function requestPermissions(includeBluetooth: boolean): Promise<Diagnostics> {
  if (Platform.OS !== 'android') {
    throw new Error('This application is Android-only.');
  }
  const permissions: Permission[] = ['android.permission.RECORD_AUDIO'];
  if (includeBluetooth && Number(Platform.Version) >= 31) {
    permissions.push('android.permission.BLUETOOTH_CONNECT');
  }
  if (Number(Platform.Version) >= 33) {
    permissions.push('android.permission.POST_NOTIFICATIONS');
  }
  return PermissionsAndroid.requestMultiple(permissions).then(async permissionRequestResults => ({
    ...(await native().requestPermissions(includeBluetooth)),
    permissionRequestResults,
  }));
}

export const RobustBluetoothHeadsetVoiceNotes = {
  requestPermissions,
  getDiagnostics: async (): Promise<Diagnostics> => native().getDiagnostics(),
  listInputDevices: async (): Promise<AudioDeviceIdentity[]> => native().listInputDevices(),
  listOutputDevices: async (): Promise<AudioDeviceIdentity[]> => native().listOutputDevices(),
  listCommunicationDevices: async (): Promise<AudioDeviceIdentity[]> =>
    native().listCommunicationDevices(),
  getState: async (): Promise<RecorderState> => native().getState(),
  startRecording: async (config: RecorderConfig): Promise<RecorderState> =>
    native().startRecording(config),
  pauseRecording: async (): Promise<RecorderState> => native().pauseRecording(),
  resumeRecording: async (): Promise<RecorderState> => native().resumeRecording(),
  /** @param origin why the app asked for the switch ('user' | 'new-connection'); logged only. */
  switchInput: async (stableId: string | null, origin?: string): Promise<RecorderState> =>
    native().switchInput(stableId, origin ?? null),
  /** Newest-first recorder event log (at most `limit` entries). */
  getEventLog: async (limit: number = 500): Promise<RecorderEvent[]> => native().getEventLog(limit),
  clearEventLog: async (): Promise<void> => native().clearEventLog(),
  stopRecording: async (): Promise<RecorderState> => native().stopRecording(),
  listRecordings: async (): Promise<RecordingFile[]> => native().listRecordings(),
  playRecording: async (path: string): Promise<void> => native().playRecording(path),
  stopPlayback: async (): Promise<void> => native().stopPlayback(),
  deleteRecording: async (path: string): Promise<void> => native().deleteRecording(path),
  getSettings: async (): Promise<string | null> => native().getSettings(),
  setSettings: async (json: string): Promise<void> => native().setSettings(json),
};

export const RobustBluetoothHeadsetVoiceNotesEvents = Native
  ? new NativeEventEmitter(NativeModules.RobustBluetoothHeadsetVoiceNotes)
  : undefined;

export {RECORDER_EVENT};
export type {
  AudioDeviceIdentity,
  Diagnostics,
  RecorderConfig,
  RecorderEvent,
  RecordingFile,
  RecorderState,
};
