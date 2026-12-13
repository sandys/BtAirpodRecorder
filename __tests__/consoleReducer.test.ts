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

const NO_SELECTION = {selectedStableId: null};

describe('consoleReducer: device loading', () => {
  it('stores the loaded device lists and has no selection state of its own', () => {
    const s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED',
      comm: [sco],
      input: [sco, a2dp],
      output: [a2dp],
    });
    expect(s.commDevices).toEqual([sco]);
    expect(s.inputDevices).toEqual([sco, a2dp]);
    expect(s.outputDevices).toEqual([a2dp]);
    expect('selectedStableId' in s).toBe(false);
  });

  it('keeps previous outputs when a load omits them', () => {
    let s = consoleReducer(initialConsoleState, {
      type: 'DEVICES_LOADED', comm: [], input: [], output: [a2dp],
    });
    s = consoleReducer(s, {type: 'DEVICES_LOADED', comm: [], input: []});
    expect(s.outputDevices).toEqual([a2dp]);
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
    const config = buildRecorderConfig(s, NO_SELECTION);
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
    const cfg = buildRecorderConfig(s, NO_SELECTION);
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
    const cfg = buildRecorderConfig(s, NO_SELECTION);
    expect(cfg.enableNoiseSuppressor).toBe(true);
    expect(cfg.enableAcousticEchoCanceler).toBe(true);
    expect(cfg.enableAutomaticGainControl).toBe(true);
  });

  it('takes selectedStableId from the live selection (decision 15)', () => {
    const cfg = buildRecorderConfig(initialConsoleState, {selectedStableId: sco.stableId});
    expect(cfg.selectedStableId).toBe(sco.stableId);
    expect(buildRecorderConfig(initialConsoleState, NO_SELECTION).selectedStableId).toBeNull();
  });

  it('forces mono for an external device and keeps the chosen channels for the phone mic', () => {
    const stereo = consoleReducer(initialConsoleState, {type: 'SET_CHANNELS', channelCount: 2});
    expect(buildRecorderConfig(stereo, {selectedStableId: sco.stableId}).channelCount).toBe(1);
    expect(buildRecorderConfig(stereo, NO_SELECTION).channelCount).toBe(2);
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
    const json = buildDiagnosticExport(s, {selectedStableId: null, origin: 'auto'});
    const parsed = JSON.parse(json);
    expect(parsed.diagnostics.audioMode).toBe('MODE_IN_COMMUNICATION');
    expect(parsed.config).toEqual(DEFAULT_CONFIG);
    expect(parsed.logs[0].ts).toBe(new Date(0).toISOString());
    expect(typeof parsed.exportedAt).toBe('string');
  });

  it('reports the live device selection', () => {
    const json = buildDiagnosticExport(initialConsoleState, {
      selectedStableId: 'BLUETOOTH_SCO:AA:BB',
      origin: 'user',
    });
    const parsed = JSON.parse(json);
    expect(parsed.selectedStableId).toBe('BLUETOOTH_SCO:AA:BB');
    expect(parsed.selectionOrigin).toBe('user');
    expect(parsed.eventLog).toEqual([]);
  });

  it('includes at most the last 200 native events, newest first, with formatted text', () => {
    const events = Array.from({length: 250}, (_, i) => ({
      id: `e${i}`,
      timeMs: 1_700_000_000_000 - i,
      uptimeMs: 1000 - i,
      type: 'PAUSE' as const,
      severity: 'info' as const,
      reason: 'USER_PAUSE',
      message: 'Paused by user',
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
    }));
    const parsed = JSON.parse(
      buildDiagnosticExport(initialConsoleState, {selectedStableId: null, origin: 'auto'}, events),
    );
    expect(parsed.eventLog).toHaveLength(200);
    expect(parsed.eventLog[0].id).toBe('e0');
    expect(parsed.eventLog[0].text).toBe('Paused by user');
    expect(parsed.eventLog[0].time).toBe(new Date(1_700_000_000_000).toISOString());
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

describe('CONFIG_LOADED', () => {
  it('replaces the recording options (persisted settings load) without touching other state', () => {
    const loaded = {...DEFAULT_CONFIG, sampleRate: 16000, allowSameDeviceResume: false};
    const next = consoleReducer(initialConsoleState, {type: 'CONFIG_LOADED', config: loaded});
    expect(next.config).toEqual(loaded);
    expect(next.logs).toEqual(initialConsoleState.logs);
    expect(next.recorderState).toBeNull();
  });
});
