/**
 * JS-side tests. The native module is unavailable under Jest, so these verify
 * the typed wrapper throws a clear linking error and the event constants exist.
 */
import {RobustBluetoothHeadsetVoiceNotes, RECORDER_EVENT} from '../src/RobustBluetoothHeadsetVoiceNotes';
import {AudioDeviceKind, RecorderStatePhase} from '../src/types';

describe('RobustBluetoothHeadsetVoiceNotes bridge (JS-only env)', () => {
  it('exposes the strict public API surface', () => {
    expect(typeof RobustBluetoothHeadsetVoiceNotes.startRecording).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.stopRecording).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.pauseRecording).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.resumeRecording).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.listCommunicationDevices).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.getDiagnostics).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.listRecordings).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.playRecording).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.stopPlayback).toBe('function');
  });

  it('rejects/throws with a clear message when native module absent', async () => {
    await expect(RobustBluetoothHeadsetVoiceNotes.getState()).rejects.toThrow(/not linked/);
  });

  it('exposes the event-log API and rejects with the linking error without the native module', async () => {
    expect(typeof RobustBluetoothHeadsetVoiceNotes.getEventLog).toBe('function');
    expect(typeof RobustBluetoothHeadsetVoiceNotes.clearEventLog).toBe('function');
    await expect(RobustBluetoothHeadsetVoiceNotes.getEventLog(10)).rejects.toThrow(/not linked/);
    await expect(RobustBluetoothHeadsetVoiceNotes.clearEventLog()).rejects.toThrow(/not linked/);
    await expect(RobustBluetoothHeadsetVoiceNotes.switchInput(null, 'user')).rejects.toThrow(/not linked/);
    expect(RECORDER_EVENT.EVENT_LOGGED).toBe('RobustBluetoothHeadsetVoiceNotes:eventLogged');
  });

  it('exposes settings and delete wrappers that reject with the linking error', async () => {
    await expect(RobustBluetoothHeadsetVoiceNotes.getSettings()).rejects.toThrow(/not linked/);
    await expect(RobustBluetoothHeadsetVoiceNotes.setSettings('{}')).rejects.toThrow(/not linked/);
    await expect(RobustBluetoothHeadsetVoiceNotes.deleteRecording('/x.m4a')).rejects.toThrow(/not linked/);
    expect(RECORDER_EVENT.PLAYBACK_ENDED).toBe('RobustBluetoothHeadsetVoiceNotes:playbackEnded');
  });

  it('defines route/event constants', () => {
    expect(RECORDER_EVENT.STATE_CHANGED).toBe('RobustBluetoothHeadsetVoiceNotes:stateChanged');
    expect(AudioDeviceKind.BLUETOOTH_A2DP).toBe('BLUETOOTH_A2DP');
    expect(RecorderStatePhase.PAUSED_ROUTE_LOST).toBe('PAUSED_ROUTE_LOST');
  });
});
