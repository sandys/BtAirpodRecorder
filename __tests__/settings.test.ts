import {DEFAULT_CONFIG} from '../src/consoleReducer';
import {DEFAULT_SETTINGS, parseSettings, serializeSettings} from '../src/settings';
import {CaptureAudioMode, CaptureAudioSource, RecorderEngine} from '../src/types';

describe('settings (de)serialization', () => {
  it('defaults: auto-record is OFF and the recording options are the console defaults', () => {
    expect(DEFAULT_SETTINGS.autoRecordOnOpen).toBe(false);
    expect(DEFAULT_SETTINGS.recording).toEqual(DEFAULT_CONFIG);
    for (const input of [null, undefined, '', 'not json', '[]', '42', 'null']) {
      expect(parseSettings(input)).toEqual(DEFAULT_SETTINGS);
    }
  });

  it('round-trips every field', () => {
    const settings = {
      autoRecordOnOpen: true,
      recording: {
        engine: RecorderEngine.AUDIO_RECORD,
        audioSource: CaptureAudioSource.VOICE_RECOGNITION,
        audioMode: CaptureAudioMode.NORMAL,
        sampleRate: 16000,
        bitRate: 64000,
        channelCount: 2,
        enableNoiseSuppressor: true,
        enableAcousticEchoCanceler: true,
        enableAutomaticGainControl: true,
        allowSameDeviceResume: false,
      },
    };
    const json = serializeSettings(settings);
    expect(JSON.parse(json).version).toBe(1);
    expect(parseSettings(json)).toEqual(settings);
  });

  it('fills missing keys with defaults', () => {
    expect(parseSettings('{}')).toEqual(DEFAULT_SETTINGS);
    expect(parseSettings('{"autoRecordOnOpen":true}')).toEqual({...DEFAULT_SETTINGS, autoRecordOnOpen: true});
    const partial = parseSettings('{"recording":{"sampleRate":16000,"allowSameDeviceResume":false}}');
    expect(partial.recording).toEqual({...DEFAULT_CONFIG, sampleRate: 16000, allowSameDeviceResume: false});
    expect(partial.autoRecordOnOpen).toBe(false);
  });

  it('ignores values of the wrong type or outside the allowed choices', () => {
    const parsed = parseSettings(JSON.stringify({
      autoRecordOnOpen: 'yes',
      recording: {
        engine: 'NOPE', audioSource: 3, audioMode: null, sampleRate: 12345, bitRate: '128000',
        channelCount: 7, enableNoiseSuppressor: 1, allowSameDeviceResume: 'false',
      },
    }));
    expect(parsed).toEqual(DEFAULT_SETTINGS);
  });

  it('tolerates a non-object recording section and unknown keys', () => {
    expect(parseSettings('{"recording":5,"extra":1}')).toEqual(DEFAULT_SETTINGS);
  });
});
