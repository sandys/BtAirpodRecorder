/**
 * Unit tests for the pure console reducer. These exercise the honest-labelling
 * and route-truth rules without React or the native module.
 */
import {
  buildDiagnosticExport,
  buildRecorderConfig,
  consoleReducer,
  DEFAULT_CONFIG,
  initialConsoleState,
  LOG_LIMIT,
  routeVerdict,
} from '../src/consoleReducer';
import type {ConsoleState} from '../src/consoleReducer';
import {
  AudioDeviceKind,
  CaptureAudioMode,
  CaptureAudioSource,
  RecorderEngine,
  RecorderStatePhase,
} from '../src/types';
import type {
  AudioDeviceIdentity,
  RecorderState,
  RouteStatus,
} from '../src/types';

const sco: AudioDeviceIdentity = {
  stableId: 'BLUETOOTH_SCO:AA:BB',
  androidDeviceId: 7,
  productName: 'Galaxy Buds',
  kind: AudioDeviceKind.BLUETOOTH_SCO,
  isSource: true,
  isSink: true,
  isCommunicationCapable: true,
  address: 'AA:BB',
  sampleRates: [16000, 48000],
  channelCounts: [1],
};

const a2dp: AudioDeviceIdentity = {
  stableId: 'BLUETOOTH_A2DP:CC:DD',
  androidDeviceId: 9,
  productName: 'Soundbar',
  kind: AudioDeviceKind.BLUETOOTH_A2DP,
  isSource: false,
  isSink: true,
  isCommunicationCapable: false,
  address: 'CC:DD',
  sampleRates: [44100, 48000],
  channelCounts: [2],
};

function route(partial: Partial<RouteStatus> = {}): RouteStatus {
  return {
    requestedStableId: null,
    communicationStableId: null,
    recorderRoutedStableId: null,
    verifiedOnRequestedDevice: false,
    awaitingCommunicationConfirmation: false,
    ...partial,
  };
}

function stateWith(partial: Partial<RecorderState> = {}): RecorderState {
  return {
    phase: RecorderStatePhase.IDLE,
    engine: null,
    route: route(),
    outputFilePath: null,
    elapsedMs: 0,
    errorCode: null,
    errorMessage: null,
    ...partial,
  };
}

describe('consoleReducer: device loading & selection', () => {
  it('loads devices and keeps a still-present selection', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco],
      input: [sco],
    });
    s = consoleReducer(s, {type: 'SELECT_DEVICE', stableId: sco.stableId});
    expect(s.selectedStableId).toBe(sco.stableId);

    // Device still present on next load -> selection preserved.
    s = consoleReducer(s, {type: 'DEVICES_LOADED', comm: [sco], input: [sco]});
    expect(s.selectedStableId).toBe(sco.stableId);
  });

  it('falls back to built-in mic when the selected device disappears', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco],
      input: [sco],
    });
    s = consoleReducer(s, {type: 'SELECT_DEVICE', stableId: sco.stableId});
    s = consoleReducer(s, {type: 'DEVICES_LOADED', comm: [], input: []});
    expect(s.selectedStableId).toBeNull();
  });

  it('ignores selection of a non-communication-capable device (A2DP, decision 6)', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco], // A2DP never appears as communication-capable
      input: [sco],
    });
    s = consoleReducer(s, {type: 'SELECT_DEVICE', stableId: a2dp.stableId});
    expect(s.selectedStableId).toBeNull();
  });

  it('forces mono when a communication device is selected (SCO)', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco],
      input: [sco],
    });
    s = consoleReducer(s, {type: 'SET_CHANNELS', channelCount: 2});
    s = consoleReducer(s, {type: 'SELECT_DEVICE', stableId: sco.stableId});
    expect(s.config.channelCount).toBe(1);
  });
});

describe('consoleReducer: config controls', () => {
  it('sets engine, rate, bitrate, channels', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'SET_ENGINE',
      engine: RecorderEngine.AUDIO_RECORD,
    });
    s = consoleReducer(s, {type: 'SET_SAMPLE_RATE', sampleRate: 16000});
    s = consoleReducer(s, {type: 'SET_BIT_RATE', bitRate: 64000});
    s = consoleReducer(s, {type: 'SET_CHANNELS', channelCount: 2});
    expect(s.config.engine).toBe(RecorderEngine.AUDIO_RECORD);
    expect(s.config.sampleRate).toBe(16000);
    expect(s.config.bitRate).toBe(64000);
    expect(s.config.channelCount).toBe(2);
  });

  it('carries public audio source and mode controls', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'SET_AUDIO_SOURCE',
      audioSource: CaptureAudioSource.VOICE_COMMUNICATION,
    });
    s = consoleReducer(s, {
      type: 'SET_AUDIO_MODE',
      audioMode: CaptureAudioMode.NORMAL,
    });
    const config = buildRecorderConfig(s);
    expect(config.audioSource).toBe(CaptureAudioSource.VOICE_COMMUNICATION);
    expect(config.audioMode).toBe(CaptureAudioMode.NORMAL);
  });

  it('toggles effects and same-device resume', () => {
    let s = consoleReducer(initialConsoleState, {type: 'TOGGLE_EFFECT', effect: 'ns'});
    s = consoleReducer(s, {type: 'TOGGLE_EFFECT', effect: 'aec'});
    s = consoleReducer(s, {type: 'TOGGLE_EFFECT', effect: 'agc'});
    expect(s.config.enableNoiseSuppressor).toBe(true);
    expect(s.config.enableAcousticEchoCanceler).toBe(true);
    expect(s.config.enableAutomaticGainControl).toBe(true);

    expect(DEFAULT_CONFIG.allowSameDeviceResume).toBe(true);
    s = consoleReducer(s, {type: 'TOGGLE_SAME_DEVICE_RESUME'});
    expect(s.config.allowSameDeviceResume).toBe(false);
  });
});

describe('buildRecorderConfig: effects only apply to AudioRecord (decision 10)', () => {
  function enableAllEffects(base: ConsoleState): ConsoleState {
    let s = consoleReducer(base, {type: 'TOGGLE_EFFECT', effect: 'ns'});
    s = consoleReducer(s, {type: 'TOGGLE_EFFECT', effect: 'aec'});
    s = consoleReducer(s, {type: 'TOGGLE_EFFECT', effect: 'agc'});
    return s;
  }

  it('nulls effects out under MediaRecorder even when toggled on', () => {
    const s = enableAllEffects(initialConsoleState); // engine defaults to MEDIA_RECORDER
    const cfg = buildRecorderConfig(s);
    expect(cfg.engine).toBe(RecorderEngine.MEDIA_RECORDER);
    expect(cfg.enableNoiseSuppressor).toBe(false);
    expect(cfg.enableAcousticEchoCanceler).toBe(false);
    expect(cfg.enableAutomaticGainControl).toBe(false);
  });

  it('applies effects under AudioRecord', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'SET_ENGINE',
      engine: RecorderEngine.AUDIO_RECORD,
    });
    s = enableAllEffects(s);
    const cfg = buildRecorderConfig(s);
    expect(cfg.enableNoiseSuppressor).toBe(true);
    expect(cfg.enableAcousticEchoCanceler).toBe(true);
    expect(cfg.enableAutomaticGainControl).toBe(true);
  });

  it('carries the selected device id through unchanged (decision 15)', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco],
      input: [sco],
    });
    s = consoleReducer(s, {type: 'SELECT_DEVICE', stableId: sco.stableId});
    expect(buildRecorderConfig(s).selectedStableId).toBe(sco.stableId);
  });
});

describe('routeVerdict: honest labelling (decisions 5, 8, 16)', () => {
  it('is unknown before any native state', () => {
    expect(routeVerdict(null).verified).toBe(false);
  });

  it('reports awaiting confirmation (request Boolean is not confirmation)', () => {
    const v = routeVerdict(
      stateWith({route: route({awaitingCommunicationConfirmation: true})}),
    );
    expect(v.verified).toBe(false);
    expect(v.label).toMatch(/awaiting/);
  });

  it('is VERIFIED only when all three stages match', () => {
    const v = routeVerdict(
      stateWith({
        phase: RecorderStatePhase.RECORDING,
        route: route({
          requestedStableId: sco.stableId,
          communicationStableId: sco.stableId,
          recorderRoutedStableId: sco.stableId,
          verifiedOnRequestedDevice: true,
        }),
      }),
    );
    expect(v.verified).toBe(true);
    expect(v.label).toContain(sco.stableId);
  });

  it('is NOT verified when recorder routed to the phone mic despite Bluetooth request', () => {
    const v = routeVerdict(
      stateWith({
        phase: RecorderStatePhase.RECORDING,
        route: route({
          requestedStableId: sco.stableId,
          communicationStableId: sco.stableId,
          recorderRoutedStableId: 'BUILTIN_MIC:0',
          verifiedOnRequestedDevice: false,
        }),
      }),
    );
    expect(v.verified).toBe(false);
  });

  it('surfaces ERROR phase honestly (no silent fallback, decision 9)', () => {
    const v = routeVerdict(
      stateWith({phase: RecorderStatePhase.ERROR, errorCode: 'ROUTE_NOT_VERIFIED'}),
    );
    expect(v.verified).toBe(false);
    expect(v.label).toMatch(/ERROR/);
  });
});

describe('logs & diagnostic export', () => {
  it('appends timestamped logs and caps them at LOG_LIMIT', () => {
    let s: ConsoleState = initialConsoleState;
    for (let i = 0; i < LOG_LIMIT + 50; i++) {
      s = consoleReducer(s, {type: 'LOG', level: 'info', message: `m${i}`, ts: i});
    }
    expect(s.logs.length).toBe(LOG_LIMIT);
    // Oldest entries dropped; newest kept.
    expect(s.logs[s.logs.length - 1]?.message).toBe(`m${LOG_LIMIT + 49}`);
  });

  it('clears logs', () => {
    let s = consoleReducer(initialConsoleState, {type: 'LOG', level: 'warn', message: 'x', ts: 1});
    s = consoleReducer(s, {type: 'CLEAR_LOGS'});
    expect(s.logs).toHaveLength(0);
  });

  it('produces valid JSON with ISO timestamps and config', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DIAGNOSTICS_UPDATED',
      diagnostics: {
        audioMode: 'MODE_IN_COMMUNICATION',
        activeRecordingConfigCount: 1,
        availableCommunicationDeviceIds: [sco.stableId],
        effects: {
          noiseSuppressorAvailable: true,
          acousticEchoCancelerAvailable: true,
          automaticGainControlAvailable: false,
          noiseSuppressorEnabled: false,
          acousticEchoCancelerEnabled: false,
          automaticGainControlEnabled: false,
        },
        bluetoothConnectPermissionGranted: true,
        recordAudioPermissionGranted: true,
      },
    });
    s = consoleReducer(s, {type: 'LOG', level: 'info', message: 'hello', ts: 0});
    const json = buildDiagnosticExport(s);
    const parsed = JSON.parse(json);
    expect(parsed.diagnostics.audioMode).toBe('MODE_IN_COMMUNICATION');
    expect(parsed.config).toEqual(DEFAULT_CONFIG);
    expect(parsed.logs[0].ts).toBe(new Date(0).toISOString());
    expect(typeof parsed.exportedAt).toBe('string');
  });

  it('reports the live device selection, not the legacy console selection', () => {
    const json = buildDiagnosticExport(initialConsoleState, {
      selectedStableId: 'BLUETOOTH_SCO:AA:BB',
      origin: 'user',
    });
    const parsed = JSON.parse(json);
    expect(parsed.selectedStableId).toBe('BLUETOOTH_SCO:AA:BB');
    expect(parsed.selectionOrigin).toBe('user');
  });
});

describe('native link tracking', () => {
  it('marks linked on state/diagnostics updates and clears on NATIVE_LINKED false', () => {
    let s = consoleReducer(initialConsoleState, {type: 'STATE_UPDATED', state: stateWith()});
    expect(s.nativeLinked).toBe(true);
    s = consoleReducer(s, {type: 'NATIVE_LINKED', linked: false});
    expect(s.nativeLinked).toBe(false);
  });
});
