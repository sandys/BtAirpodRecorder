/**
 * Shared jest mock of src/RobustBluetoothHeadsetVoiceNotes for App-level render tests.
 * Use: jest.mock('../src/RobustBluetoothHeadsetVoiceNotes', () => require('../testUtils/bridgeMock').createBridgeMock());
 * and read the control surface back with `bridgeControl(Bridge)`.
 */
import type {AudioDeviceIdentity, Diagnostics, RecorderEvent, RecorderState, RecordingFile} from '../src/types';

type Listener = (payload: unknown) => void;

export type ApiName =
  | 'listCommunicationDevices' | 'listInputDevices' | 'listOutputDevices' | 'getDiagnostics' | 'getState'
  | 'listRecordings' | 'switchInput' | 'requestPermissions' | 'startRecording' | 'pauseRecording'
  | 'resumeRecording' | 'stopRecording' | 'playRecording' | 'stopPlayback' | 'deleteRecording'
  | 'getSettings' | 'setSettings' | 'getEventLog' | 'clearEventLog';

export interface BridgeControl {
  listeners: Record<string, Set<Listener>>;
  api: Record<ApiName, jest.Mock>;
  devices: AudioDeviceIdentity[];
  state: RecorderState;
  events: RecorderEvent[];
  recordings: RecordingFile[];
  settingsJson: string | null;
  recordAudioGranted: boolean;
  bluetoothGranted: boolean;
}

export function bridgeControl(bridge: unknown): BridgeControl {
  return (bridge as {__ctl: BridgeControl}).__ctl;
}

export function createBridgeMock(): unknown {
  const {RECORDER_EVENT} = jest.requireActual('../src/types');
  const control = {
    listeners: {},
    api: {},
    devices: [],
    state: null,
    events: [],
    recordings: [],
    settingsJson: null,
    recordAudioGranted: true,
    bluetoothGranted: true,
  } as unknown as BridgeControl;
  const diagnostics = (): Diagnostics => ({
    audioMode: 'MODE_NORMAL',
    activeRecordingConfigCount: 0,
    availableCommunicationDeviceIds: [],
    effects: {
      noiseSuppressorAvailable: false,
      acousticEchoCancelerAvailable: false,
      automaticGainControlAvailable: false,
      noiseSuppressorEnabled: false,
      acousticEchoCancelerEnabled: false,
      automaticGainControlEnabled: false,
    },
    bluetoothConnectPermissionGranted: control.bluetoothGranted,
    recordAudioPermissionGranted: control.recordAudioGranted,
  });
  const fn = (name: ApiName, impl: (...args: never[]) => unknown) => {
    control.api[name] = jest.fn(impl);
    return control.api[name];
  };
  return {
    __ctl: control,
    RECORDER_EVENT,
    RobustBluetoothHeadsetVoiceNotes: {
      listCommunicationDevices: fn('listCommunicationDevices', async () => control.devices),
      listInputDevices: fn('listInputDevices', async () => control.devices),
      listOutputDevices: fn('listOutputDevices', async () => []),
      getDiagnostics: fn('getDiagnostics', async () => diagnostics()),
      getState: fn('getState', async () => control.state),
      listRecordings: fn('listRecordings', async () => control.recordings),
      switchInput: fn('switchInput', async () => control.state),
      requestPermissions: fn('requestPermissions', async () => diagnostics()),
      startRecording: fn('startRecording', async () => control.state),
      pauseRecording: fn('pauseRecording', async () => control.state),
      resumeRecording: fn('resumeRecording', async () => control.state),
      stopRecording: fn('stopRecording', async () => control.state),
      playRecording: fn('playRecording', async () => undefined),
      stopPlayback: fn('stopPlayback', async () => undefined),
      deleteRecording: fn('deleteRecording', async (path: string) => {
        control.recordings = control.recordings.filter(r => r.path !== path);
      }),
      getSettings: fn('getSettings', async () => control.settingsJson),
      setSettings: fn('setSettings', async (json: string) => {
        control.settingsJson = json;
      }),
      getEventLog: fn('getEventLog', async () => control.events),
      clearEventLog: fn('clearEventLog', async () => {
        control.events = [];
      }),
    },
    RobustBluetoothHeadsetVoiceNotesEvents: {
      addListener: (event: string, listener: Listener) => {
        (control.listeners[event] ??= new Set()).add(listener);
        return {remove: () => control.listeners[event]?.delete(listener)};
      },
    },
  };
}
