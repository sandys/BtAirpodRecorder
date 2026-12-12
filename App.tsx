import React, {useCallback, useEffect, useReducer, useState} from 'react';
import {
  Button,
  FlatList,
  Linking,
  Modal,
  Pressable,
  SafeAreaView,
  ScrollView,
  Share,
  StyleSheet,
  Text,
  TouchableOpacity,
  View,
} from 'react-native';
import {RobustBluetoothHeadsetVoiceNotes, RobustBluetoothHeadsetVoiceNotesEvents, RECORDER_EVENT} from './src/RobustBluetoothHeadsetVoiceNotes';
import {
  AudioDeviceKind,
  RecorderEngine,
  RecorderStatePhase,
} from './src/types';
import type {RecorderState, RecordingFile} from './src/types';
import {
  describeSelection,
  initialDeviceSelection,
  kindLabel,
  reduceDeviceSelection,
} from './src/deviceSelection';
import type {DeviceSelectionState} from './src/deviceSelection';
import {isLiveSession} from './src/switchDecision';
import {useLiveInputSwitch} from './src/useLiveInputSwitch';
import {EventLogScreen} from './src/EventLogScreen';
import {useEventLog} from './src/useEventLog';
import type {AudioDeviceIdentity} from './src/types';
import {
  AUDIO_MODE_CHOICES,
  AUDIO_SOURCE_CHOICES,
  BIT_RATE_CHOICES,
  CHANNEL_CHOICES,
  consoleReducer,
  ENGINE_CHOICES,
  initialConsoleState,
  SAMPLE_RATE_CHOICES,
  buildDiagnosticExport,
  buildRecorderConfig,
  routeVerdict,
} from './src/consoleReducer';

function App(): React.JSX.Element {
  const [state, dispatch] = useReducer(consoleReducer, initialConsoleState);
  const [selection, selectionDispatch] = useReducer(reduceDeviceSelection, initialDeviceSelection);
  const [sheetOpen, setSheetOpen] = useState(false);
  const [eventLogOpen, setEventLogOpen] = useState(false);
  const eventLog = useEventLog();
  const [recordings, setRecordings] = useState<RecordingFile[]>([]);
  const log = useCallback((level: 'info' | 'warn' | 'error', message: string) => {
    dispatch({type: 'LOG', level, message, ts: Date.now()});
  }, []);

  // syncSelection is true only for the initial load and the manual Refresh
  // button. Live changes arrive via DEVICES_CHANGED; syncing from every async
  // refresh could apply a stale list and fake a disconnect/reconnect.
  const refresh = useCallback(async (syncSelection = false) => {
    try {
      const [comm, input, output, diagnostics, recorderState, saved] = await Promise.all([
        RobustBluetoothHeadsetVoiceNotes.listCommunicationDevices(),
        RobustBluetoothHeadsetVoiceNotes.listInputDevices(),
        RobustBluetoothHeadsetVoiceNotes.listOutputDevices(),
        RobustBluetoothHeadsetVoiceNotes.getDiagnostics(),
        RobustBluetoothHeadsetVoiceNotes.getState(),
        RobustBluetoothHeadsetVoiceNotes.listRecordings(),
      ]);
      dispatch({type: 'DEVICES_LOADED', comm, input, output});
      if (syncSelection) {
        selectionDispatch({type: 'DEVICES_UPDATED', devices: comm, nowMs: Date.now()});
        // A live native session outlives the UI: adopt its device instead of
        // treating the JS-side initial pick as a mid-recording change.
        if (isLiveSession(recorderState.phase)) {
          selectionDispatch({
            type: 'ADOPT_SESSION_DEVICE',
            stableId: recorderState.route.requestedStableId,
          });
        }
      }
      setRecordings(saved);
      dispatch({type: 'DIAGNOSTICS_UPDATED', diagnostics});
      dispatch({type: 'STATE_UPDATED', state: recorderState});
      log('info', `registry: ${comm.length} communication, ${input.length} input, ${output.length} output`);
    } catch (error) {
      dispatch({type: 'NATIVE_LINKED', linked: false});
      log('warn', `refresh failed: ${messageOf(error)}`);
    }
  }, [log]);

  useEffect(() => {
    // Deliberately do not request permissions on launch. They are requested by
    // explicit Record/Request actions and Bluetooth is requested only if used.
    refresh(true);
    const subscription = RobustBluetoothHeadsetVoiceNotesEvents?.addListener(
      RECORDER_EVENT.STATE_CHANGED,
      (next: RecorderState) => {
        dispatch({type: 'STATE_UPDATED', state: next});
        refresh();
      },
    );
    const devicesSubscription = RobustBluetoothHeadsetVoiceNotesEvents?.addListener(
      RECORDER_EVENT.DEVICES_CHANGED,
      (devices: AudioDeviceIdentity[]) => {
        selectionDispatch({type: 'DEVICES_UPDATED', devices, nowMs: Date.now()});
        refresh();
      },
    );
    return () => {
      subscription?.remove();
      devicesSubscription?.remove();
    };
  }, [refresh]);

  const requestScopedPermissions = useCallback(async (forceBluetooth = false) => {
    const selected = selection.available.find(device => device.stableId === selection.selectedStableId);
    const includeBluetooth = forceBluetooth ||
      selected?.kind === AudioDeviceKind.BLUETOOTH_SCO ||
      selected?.kind === AudioDeviceKind.BLE_HEADSET;
    const diagnostics = await RobustBluetoothHeadsetVoiceNotes.requestPermissions(includeBluetooth);
    dispatch({type: 'DIAGNOSTICS_UPDATED', diagnostics});
    log(
      'info',
      `permissions: microphone=${diagnostics.recordAudioPermissionGranted}, ` +
        `bluetooth=${diagnostics.bluetoothConnectPermissionGranted}, requestedBluetooth=${includeBluetooth}`,
    );
    return diagnostics;
  }, [selection, log]);

  const onStart = useCallback(async () => {
    try {
      const permissions = await requestScopedPermissions();
      if (!permissions.recordAudioPermissionGranted) {
        log('error', 'microphone permission denied; recording not started');
        return;
      }
      const selected = selection.available.find(device => device.stableId === selection.selectedStableId);
      const needsBluetooth = selected?.kind === AudioDeviceKind.BLUETOOTH_SCO ||
        selected?.kind === AudioDeviceKind.BLE_HEADSET;
      if (needsBluetooth && !permissions.bluetoothConnectPermissionGranted) {
        log('error', 'Nearby Devices denied; Bluetooth recording not started (phone mic remains available)');
        return;
      }
      const config = buildRecorderConfig(state, selection);
      log('info', `start: ${JSON.stringify(config)}`);
      const next = await RobustBluetoothHeadsetVoiceNotes.startRecording(config);
      dispatch({type: 'STATE_UPDATED', state: next});
      log(
        next.phase === RecorderStatePhase.ERROR ? 'error' : 'info',
        `start result=${next.phase}, routeVerified=${next.route.verifiedOnRequestedDevice}`,
      );
    } catch (error) {
      log('error', `start failed: ${messageOf(error)}`);
    }
  }, [state, selection, requestScopedPermissions, log]);

  const runControl = useCallback(async (
    name: string,
    call: () => Promise<RecorderState>,
  ) => {
    try {
      const next = await call();
      dispatch({type: 'STATE_UPDATED', state: next});
      if (next.errorCode) {
        log('error', `${name}: ${next.phase} ${next.errorCode}: ${next.errorMessage ?? ''}`);
      } else {
        log('info', `${name}: ${next.phase}`);
      }
      if (name === 'stop') {
        await refresh();
      }
    } catch (error) {
      log('error', `${name} failed: ${messageOf(error)}`);
    }
  }, [log, refresh]);

  const rec = state.recorderState;
  const route = rec?.route;
  const diagnostics = state.diagnostics;
  const verdict = routeVerdict(rec);
  const effectsApply = state.config.engine === RecorderEngine.AUDIO_RECORD;

  const recordingActive = rec !== null && rec.phase !== RecorderStatePhase.IDLE &&
    rec.phase !== RecorderStatePhase.ERROR;
  const activeStableId = route?.requestedStableId ?? null;
  const pendingNextDevice = recordingActive && selection.selectedStableId !== activeStableId;

  // D1: a selection change during a live session re-routes it via the native
  // coordinator (pause -> route -> verify -> resume into the same file). The
  // rule lives in decideSelectionSwitch; changeSeq de-duplicates events.
  // A change made while the session is still PREPARING/AWAITING_ROUTE stays
  // pending and is applied once the session is live (useLiveInputSwitch).
  const performSwitch = useCallback((stableId: string | null, reason: 'user' | 'new-connection') => {
    log('info', `switch input (${reason}): ${stableId ?? 'phone mic'}`);
    return runControl('switch', () => RobustBluetoothHeadsetVoiceNotes.switchInput(stableId, reason));
  }, [log, runControl]);
  useLiveInputSwitch({
    selection,
    phase: rec?.phase ?? null,
    sessionStableId: route?.requestedStableId ?? null,
    perform: performSwitch,
  });

  const openEventLog = useCallback(() => {
    eventLog.markViewed();
    eventLog.reload();
    setEventLogOpen(true);
  }, [eventLog]);
  const closeEventLog = useCallback(() => {
    eventLog.markViewed();
    setEventLogOpen(false);
  }, [eventLog]);

  const onChooseDevice = useCallback((stableId: string | null) => {
    selectionDispatch({type: 'USER_SELECT', stableId});
    setSheetOpen(false);
  }, []);

  return (
    <SafeAreaView style={styles.root}>
      <DeviceSelector
        selection={selection}
        recordingActive={recordingActive}
        pendingNextDevice={pendingNextDevice}
        onOpen={() => setSheetOpen(true)}
      />
      <EventLogEntry unseenPauses={eventLog.unseenPauses} total={eventLog.events.length} onOpen={openEventLog} />
      <EventLogScreen
        visible={eventLogOpen}
        events={eventLog.events}
        onClose={closeEventLog}
        onClear={eventLog.clear}
      />
      <DeviceSheet
        visible={sheetOpen}
        selection={selection}
        onChoose={onChooseDevice}
        onClose={() => setSheetOpen(false)}
      />
      <ScrollView contentContainerStyle={styles.content}>
        <Text style={styles.h1}>Robust-Bluetooth-Headset-VoiceNotes — Expert Console</Text>
        <Text style={styles.note}>
          Public Android APIs only. A route is shown as verified only after both
          AudioManager and the active recorder report the selected identity.
        </Text>
        {!state.nativeLinked && <Text style={styles.warn}>Native module unavailable until an Android build is installed.</Text>}

        <Section title="All inputs (diagnostic)">
          {state.inputDevices.map(device => <DeviceLine key={device.stableId} device={device} />)}
          {state.inputDevices.length === 0 && <Text style={styles.mono}>none visible</Text>}
        </Section>

        <Section title="All outputs (A2DP is output-only)">
          {state.outputDevices.map(device => <DeviceLine key={device.stableId} device={device} />)}
          {state.outputDevices.length === 0 && <Text style={styles.mono}>none visible</Text>}
        </Section>

        <ChoiceSection title="Engine" values={ENGINE_CHOICES} active={state.config.engine}
          choose={engine => dispatch({type: 'SET_ENGINE', engine})} />
        <ChoiceSection title="Public audio source (processing policy, not device selection)"
          values={AUDIO_SOURCE_CHOICES} active={state.config.audioSource}
          choose={audioSource => dispatch({type: 'SET_AUDIO_SOURCE', audioSource})} />
        <ChoiceSection title="Audio mode" values={AUDIO_MODE_CHOICES}
          active={state.config.audioMode}
          choose={audioMode => dispatch({type: 'SET_AUDIO_MODE', audioMode})} />
        <ChoiceSection title="Sample rate (Hz)" values={SAMPLE_RATE_CHOICES}
          active={state.config.sampleRate}
          choose={sampleRate => dispatch({type: 'SET_SAMPLE_RATE', sampleRate})} />
        <ChoiceSection title="AAC bitrate (bps)" values={BIT_RATE_CHOICES}
          active={state.config.bitRate}
          choose={bitRate => dispatch({type: 'SET_BIT_RATE', bitRate})} />
        <ChoiceSection title="Channels" values={CHANNEL_CHOICES}
          active={state.config.channelCount}
          choose={channelCount => dispatch({type: 'SET_CHANNELS', channelCount})} />

        <Section title="AudioRecord effects">
          {!effectsApply && <Text style={styles.note}>Not applied by MediaRecorder.</Text>}
          <View style={styles.row}>
            <Chip label="NoiseSuppressor" active={state.config.enableNoiseSuppressor}
              onPress={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'ns'})} />
            <Chip label="AEC" active={state.config.enableAcousticEchoCanceler}
              onPress={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'aec'})} />
            <Chip label="AGC" active={state.config.enableAutomaticGainControl}
              onPress={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'agc'})} />
          </View>
        </Section>

        <Section title="Route-loss policy">
          <Chip
            label={`verified same-device resume ${state.config.allowSameDeviceResume ? 'ON' : 'OFF'}`}
            active={state.config.allowSameDeviceResume}
            onPress={() => dispatch({type: 'TOGGLE_SAME_DEVICE_RESUME'})}
          />
        </Section>

        <Section title="Controls">
          <View style={styles.row}>
            <Button title="Refresh" onPress={() => refresh(true)} />
            <Button title="Record" onPress={onStart} />
            <Button title="Pause" onPress={() => runControl('pause', RobustBluetoothHeadsetVoiceNotes.pauseRecording)} />
            <Button title="Resume" onPress={() => runControl('resume', RobustBluetoothHeadsetVoiceNotes.resumeRecording)} />
            <Button title="Stop & save" onPress={() => runControl('stop', RobustBluetoothHeadsetVoiceNotes.stopRecording)} />
          </View>
          <View style={styles.row}>
            <Button title="Request microphone" onPress={() => requestScopedPermissions(false).catch(error => log('error', messageOf(error)))} />
            <Button title="Enable Bluetooth inputs" onPress={() => requestScopedPermissions(true).then(() => refresh()).catch(error => log('error', messageOf(error)))} />
            <Button title="Open app settings" onPress={() => Linking.openSettings()} />
          </View>
        </Section>

        <Section title="Recorder state">
          <Text style={styles.mono}>phase={rec?.phase ?? RecorderStatePhase.IDLE}</Text>
          <Text style={styles.mono}>engine={rec?.engine ?? '-'}</Text>
          <Text style={styles.mono}>file={rec?.outputFilePath ?? '-'}</Text>
          {rec?.errorCode && <Text style={styles.warn}>{rec.errorCode}: {rec.errorMessage}</Text>}
        </Section>

        <Section title="Three-stage route truth">
          <Text style={styles.mono}>requested={route?.requestedStableId ?? 'phone mic'}</Text>
          <Text style={styles.mono}>communication={route?.communicationStableId ?? '-'}</Text>
          <Text style={styles.mono}>recorder-routed={route?.recorderRoutedStableId ?? '-'}</Text>
          <Text style={verdict.verified ? styles.ok : styles.warn}>{verdict.label}</Text>
        </Section>

        <Section title="Live diagnostics">
          <Text style={styles.mono}>audioMode={diagnostics?.audioMode ?? '-'}</Text>
          <Text style={styles.mono}>activeRecordingConfigs={diagnostics?.activeRecordingConfigCount ?? '-'}</Text>
          <Text style={styles.mono}>RECORD_AUDIO={String(diagnostics?.recordAudioPermissionGranted ?? false)}</Text>
          <Text style={styles.mono}>BLUETOOTH_CONNECT={String(diagnostics?.bluetoothConnectPermissionGranted ?? false)}</Text>
          <Text style={styles.mono}>lastPermissionResults={JSON.stringify(diagnostics?.permissionRequestResults ?? {})}</Text>
          <Text style={styles.mono}>NS available/enabled={String(diagnostics?.effects.noiseSuppressorAvailable ?? false)}/{String(diagnostics?.effects.noiseSuppressorEnabled ?? false)}</Text>
          <Text style={styles.mono}>AEC available/enabled={String(diagnostics?.effects.acousticEchoCancelerAvailable ?? false)}/{String(diagnostics?.effects.acousticEchoCancelerEnabled ?? false)}</Text>
          <Text style={styles.mono}>AGC available/enabled={String(diagnostics?.effects.automaticGainControlAvailable ?? false)}/{String(diagnostics?.effects.automaticGainControlEnabled ?? false)}</Text>
        </Section>

        <Section title={`Saved M4A recordings (${recordings.length})`}>
          <View style={styles.row}>
            <Button title="Stop playback" onPress={() => RobustBluetoothHeadsetVoiceNotes.stopPlayback().catch(error => log('warn', messageOf(error)))} />
          </View>
          {recordings.map(file => (
            <TouchableOpacity
              key={file.path}
              style={styles.device}
              onPress={() => RobustBluetoothHeadsetVoiceNotes.playRecording(file.path).catch(error => log('error', `playback: ${messageOf(error)}`))}>
              <Text style={styles.deviceName}>{file.name}</Text>
              <Text style={styles.mono}>{file.sizeBytes} bytes — {new Date(file.modifiedAtMs).toISOString()}</Text>
            </TouchableOpacity>
          ))}
          {recordings.length === 0 && <Text style={styles.mono}>none</Text>}
        </Section>

        <Section title={`Timestamped log (${state.logs.length})`}>
          <View style={styles.row}>
            <Button title="Export JSON" onPress={() => Share.share({message: buildDiagnosticExport(state, selection, eventLog.events)})} />
            <Button title="Clear" onPress={() => dispatch({type: 'CLEAR_LOGS'})} />
          </View>
          {state.logs.slice().reverse().map((entry, index) => (
            <Text key={`${entry.ts}-${index}`} style={entry.level === 'info' ? styles.mono : styles.warn}>
              {new Date(entry.ts).toISOString()} [{entry.level}] {entry.message}
            </Text>
          ))}
        </Section>
      </ScrollView>
    </SafeAreaView>
  );
}

function DeviceSelector({selection, recordingActive, pendingNextDevice, onOpen}: {
  selection: DeviceSelectionState;
  recordingActive: boolean;
  pendingNextDevice: boolean;
  onOpen: () => void;
}): React.JSX.Element {
  const {name, kind} = describeSelection(selection);
  const label = `Audio input: ${name}, ${kind}.` +
    (pendingNextDevice ? ' The live recording uses a different input.' : '') + ' Double tap to change.';
  return (
    <View style={styles.selectorWrap}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityHint="Opens a list of audio input devices"
        onPress={onOpen}
        style={({pressed}) => [styles.selector, pressed && styles.selectorPressed]}>
        <View style={styles.selectorText}>
          <Text style={styles.selectorCaption}>
            {recordingActive && pendingNextDevice ? 'Selected input (recording uses another)' : 'Input'}
          </Text>
          <Text style={styles.selectorName} numberOfLines={1}>{name}</Text>
          <Text style={styles.note}>
            {kind}{selection.origin === 'auto' && selection.selectedStableId !== null ? ' · auto-selected' : ''}
          </Text>
        </View>
        <Text style={styles.selectorChevron}>▲</Text>
      </Pressable>
    </View>
  );
}

/** Always-visible entry point to the recorder event log, with an unseen-pause badge. */
function EventLogEntry({unseenPauses, total, onOpen}: {
  unseenPauses: number;
  total: number;
  onOpen: () => void;
}): React.JSX.Element {
  const label = 'Event log. ' +
    (unseenPauses > 0
      ? `${unseenPauses} automatic ${unseenPauses === 1 ? 'pause' : 'pauses'} since you last looked. `
      : 'No new automatic pauses. ') +
    `${total} ${total === 1 ? 'event' : 'events'} recorded.`;
  return (
    <View style={styles.selectorWrap}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityHint="Opens the list of why the recorder paused, resumed or lost a device"
        onPress={onOpen}
        style={({pressed}) => [styles.logEntry, pressed && styles.selectorPressed]}>
        <Text style={styles.selectorName}>Event log</Text>
        <Text style={styles.note}>why it paused or resumed</Text>
        {unseenPauses > 0 && (
          <View style={styles.badge} testID="event-log-badge">
            <Text style={styles.badgeText}>{unseenPauses > 99 ? '99+' : String(unseenPauses)}</Text>
          </View>
        )}
      </Pressable>
    </View>
  );
}

function DeviceSheet({visible, selection, onChoose, onClose}: {
  visible: boolean;
  selection: DeviceSelectionState;
  onChoose: (stableId: string | null) => void;
  onClose: () => void;
}): React.JSX.Element {
  const rows: Array<{stableId: string | null; name: string; kind: string}> = [
    {stableId: null, name: 'Phone microphone', kind: 'Built-in'},
    ...selection.available.map(device => ({
      stableId: device.stableId,
      name: device.productName,
      kind: kindLabel(device.kind),
    })),
  ];
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose}>
      <Pressable
        style={styles.backdrop}
        accessibilityRole="button"
        accessibilityLabel="Close input device list"
        onPress={onClose}
      />
      <View style={styles.sheet} accessibilityViewIsModal>
        <Text style={styles.sheetTitle} accessibilityRole="header">Select audio input</Text>
        <FlatList
          data={rows}
          keyExtractor={row => row.stableId ?? 'builtin'}
          renderItem={({item}) => {
            const selected = item.stableId === selection.selectedStableId;
            return (
              <Pressable
                accessibilityRole="radio"
                accessibilityLabel={`${item.name}, ${item.kind}`}
                accessibilityState={{selected, checked: selected}}
                onPress={() => onChoose(item.stableId)}
                style={[styles.sheetRow, selected && styles.deviceSelected]}>
                <View style={styles.selectorText}>
                  <Text style={styles.selectorName}>{item.name}</Text>
                  <Text style={styles.note}>{item.kind}</Text>
                </View>
                <Text style={styles.selectorName}>{selected ? '✓' : ''}</Text>
              </Pressable>
            );
          }}
        />
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="Cancel"
          onPress={onClose}
          style={styles.sheetCancel}>
          <Text style={styles.selectorName}>Cancel</Text>
        </Pressable>
      </View>
    </Modal>
  );
}

function Section({title, children}: {title: string; children: React.ReactNode}): React.JSX.Element {
  return <View><Text style={styles.h2}>{title}</Text>{children}</View>;
}

function ChoiceSection<T extends string | number>({title, values, active, choose}: {
  title: string;
  values: readonly T[];
  active: T;
  choose: (value: T) => void;
}): React.JSX.Element {
  return <Section title={title}><View style={styles.row}>{values.map(value => (
    <Chip key={String(value)} label={String(value)} active={active === value} onPress={() => choose(value)} />
  ))}</View></Section>;
}

function DeviceLine({device}: {device: import('./src/types').AudioDeviceIdentity}): React.JSX.Element {
  return <Text style={styles.mono}>{device.kind} — {device.productName} — {device.stableId}</Text>;
}

function Chip({label, active, onPress}: {label: string; active: boolean; onPress: () => void}): React.JSX.Element {
  return <TouchableOpacity style={[styles.chip, active && styles.chipActive]} onPress={onPress}>
    <Text style={[styles.chipText, active && styles.chipTextActive]}>{label}</Text>
  </TouchableOpacity>;
}

function messageOf(value: unknown): string {
  return value instanceof Error ? value.message : String(value);
}

const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: '#0b0b0d'},
  selectorWrap: {paddingHorizontal: 16, paddingTop: 8},
  selector: {flexDirection: 'row', alignItems: 'center', minHeight: 56, padding: 10, borderRadius: 12, backgroundColor: '#1a1a1f', borderWidth: 1, borderColor: '#8ab4f8'},
  selectorPressed: {backgroundColor: '#243b63'},
  selectorText: {flex: 1},
  selectorCaption: {color: '#8ab4f8', fontSize: 11},
  selectorName: {color: '#fff', fontSize: 16},
  logEntry: {flexDirection: 'row', alignItems: 'center', gap: 10, minHeight: 48, paddingHorizontal: 12, borderRadius: 12, backgroundColor: '#1a1a1f', borderWidth: 1, borderColor: '#333'},
  badge: {minWidth: 24, height: 24, borderRadius: 12, paddingHorizontal: 6, alignItems: 'center', justifyContent: 'center', backgroundColor: '#f28b82', marginLeft: 'auto'},
  badgeText: {color: '#000', fontSize: 12, fontWeight: '700'},
  selectorChevron: {color: '#8ab4f8', fontSize: 16, paddingHorizontal: 8},
  backdrop: {flex: 1, backgroundColor: 'rgba(0,0,0,0.5)'},
  sheet: {backgroundColor: '#121216', borderTopLeftRadius: 16, borderTopRightRadius: 16, padding: 16, maxHeight: '70%'},
  sheetTitle: {color: '#fff', fontSize: 18, fontWeight: '700', marginBottom: 8},
  sheetRow: {flexDirection: 'row', alignItems: 'center', minHeight: 56, padding: 10, borderRadius: 10, backgroundColor: '#1a1a1f', marginTop: 6},
  sheetCancel: {minHeight: 48, alignItems: 'center', justifyContent: 'center', marginTop: 8},
  content: {padding: 16, paddingBottom: 48},
  h1: {color: '#fff', fontSize: 18, fontWeight: '700'},
  h2: {color: '#8ab4f8', fontSize: 14, fontWeight: '600', marginTop: 16, marginBottom: 4},
  note: {color: '#9aa0a6', fontSize: 11, marginTop: 3},
  warn: {color: '#f28b82', fontSize: 12, marginTop: 3},
  ok: {color: '#81c995', fontSize: 12, marginTop: 3},
  mono: {color: '#ddd', fontFamily: 'monospace', fontSize: 11, marginTop: 3},
  row: {flexDirection: 'row', flexWrap: 'wrap', gap: 8, alignItems: 'center', marginTop: 6},
  device: {padding: 9, borderRadius: 8, backgroundColor: '#1a1a1f', marginTop: 6},
  deviceSelected: {backgroundColor: '#243b63'},
  deviceName: {color: '#fff', fontSize: 13},
  chip: {paddingVertical: 6, paddingHorizontal: 10, borderRadius: 16, backgroundColor: '#1a1a1f', borderWidth: 1, borderColor: '#333', marginTop: 4},
  chipActive: {backgroundColor: '#243b63', borderColor: '#8ab4f8'},
  chipText: {color: '#bbb', fontSize: 11},
  chipTextActive: {color: '#fff', fontWeight: '600'},
});

export default App;
