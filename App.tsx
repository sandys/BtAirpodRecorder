import React, {useCallback, useEffect, useReducer, useState} from 'react';
import {FlatList, Linking, ScrollView, Share, StyleSheet, View} from 'react-native';
import {
  Appbar,
  Badge,
  Banner,
  Button,
  Card,
  Chip,
  List,
  Modal,
  RadioButton,
  SegmentedButtons,
  Switch,
  Text,
  TouchableRipple,
  useTheme,
} from 'react-native-paper';
import {SafeAreaView, useSafeAreaInsets} from 'react-native-safe-area-context';
import {AppProviders} from './src/AppProviders';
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

/** App root: providers (safe area, Material 3 theme, portal host) around the screen. */
function App(): React.JSX.Element {
  return (
    <AppProviders>
      <AppScreen />
    </AppProviders>
  );
}

function AppScreen(): React.JSX.Element {
  const theme = useTheme();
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

  const mono = [styles.mono, {color: theme.colors.onSurfaceVariant}];
  const phase = rec?.phase ?? RecorderStatePhase.IDLE;

  return (
    <View style={[styles.root, {backgroundColor: theme.colors.background}]}>
      <Appbar.Header elevated>
        <Appbar.Content title="Voice Notes" subtitle="Bluetooth headset recorder · expert console" />
        <Appbar.Action icon="refresh" accessibilityLabel="Refresh devices" onPress={() => refresh(true)} />
      </Appbar.Header>
      <SafeAreaView edges={['left', 'right', 'bottom']} style={styles.flex}>
        <View style={styles.pinned}>
          <DeviceSelector
            selection={selection}
            recordingActive={recordingActive}
            pendingNextDevice={pendingNextDevice}
            onOpen={() => setSheetOpen(true)}
          />
          <EventLogEntry unseenPauses={eventLog.unseenPauses} total={eventLog.events.length} onOpen={openEventLog} />
        </View>
        <ScrollView style={styles.flex} contentContainerStyle={styles.content}>
          <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
            Public Android APIs only. A route is shown as verified only after both
            AudioManager and the active recorder report the selected identity.
          </Text>
          <Banner visible={!state.nativeLinked} icon="alert">
            Native module unavailable until an Android build is installed.
          </Banner>

          <Section title="Recorder" icon="microphone">
            <View style={styles.row}>
              <Chip icon="record-rec" compact>{`phase: ${phase}`}</Chip>
              <Chip icon={verdict.verified ? 'check-circle' : 'alert-circle-outline'} compact>
                {verdict.verified ? 'Route verified' : 'Route not verified'}
              </Chip>
            </View>
            <Text variant="bodySmall" style={verdict.verified ? {color: theme.colors.primary} : {color: theme.colors.error}}>
              {verdict.label}
            </Text>
            {rec?.errorCode && (
              <Text variant="bodySmall" style={{color: theme.colors.error}}>{rec.errorCode}: {rec.errorMessage}</Text>
            )}
            <View style={styles.row}>
              <Button mode="contained" icon="microphone" onPress={onStart}>Record</Button>
              <Button mode="contained-tonal" icon="pause"
                onPress={() => runControl('pause', RobustBluetoothHeadsetVoiceNotes.pauseRecording)}>Pause</Button>
              <Button mode="contained-tonal" icon="play"
                onPress={() => runControl('resume', RobustBluetoothHeadsetVoiceNotes.resumeRecording)}>Resume</Button>
              <Button mode="contained-tonal" icon="stop"
                onPress={() => runControl('stop', RobustBluetoothHeadsetVoiceNotes.stopRecording)}>Stop &amp; save</Button>
            </View>
            <View style={styles.row}>
              <Button mode="outlined" icon="microphone-outline"
                onPress={() => requestScopedPermissions(false).catch(error => log('error', messageOf(error)))}>
                Request microphone
              </Button>
              <Button mode="outlined" icon="bluetooth"
                onPress={() => requestScopedPermissions(true).then(() => refresh()).catch(error => log('error', messageOf(error)))}>
                Enable Bluetooth inputs
              </Button>
              <Button mode="text" icon="cog" onPress={() => Linking.openSettings()}>Open app settings</Button>
            </View>
          </Section>

          <Section title="Three-stage route truth" icon="routes" padded={false}>
            <KeyValue label="requested" value={route?.requestedStableId ?? 'phone mic'} />
            <KeyValue label="communication" value={route?.communicationStableId ?? '-'} />
            <KeyValue label="recorder-routed" value={route?.recorderRoutedStableId ?? '-'} />
            <KeyValue label="phase / engine" value={`${phase} / ${rec?.engine ?? '-'}`} />
            <KeyValue label="file" value={rec?.outputFilePath ?? '-'} />
          </Section>

          <Section title="Settings" icon="tune" padded={false}>
            <ChoiceAccordion title="Engine" icon="engine" values={ENGINE_CHOICES} active={state.config.engine}
              choose={engine => dispatch({type: 'SET_ENGINE', engine})} />
            <ChoiceAccordion title="Public audio source (processing policy, not device selection)" icon="tune-variant"
              values={AUDIO_SOURCE_CHOICES} active={state.config.audioSource}
              choose={audioSource => dispatch({type: 'SET_AUDIO_SOURCE', audioSource})} />
            <ChoiceAccordion title="Audio mode" icon="volume-source" values={AUDIO_MODE_CHOICES}
              active={state.config.audioMode}
              choose={audioMode => dispatch({type: 'SET_AUDIO_MODE', audioMode})} />
            <ChoiceAccordion title="Sample rate (Hz)" icon="sine-wave" values={SAMPLE_RATE_CHOICES}
              active={state.config.sampleRate}
              choose={sampleRate => dispatch({type: 'SET_SAMPLE_RATE', sampleRate})} />
            <ChoiceAccordion title="AAC bitrate (bps)" icon="speedometer" values={BIT_RATE_CHOICES}
              active={state.config.bitRate}
              choose={bitRate => dispatch({type: 'SET_BIT_RATE', bitRate})} />
            <List.Accordion title="Channels" description={String(state.config.channelCount)}
              left={props => <List.Icon {...props} icon="surround-sound" />}>
              <View style={styles.accordionBody}>
                <SegmentedButtons
                  value={String(state.config.channelCount)}
                  onValueChange={value => {
                    const channelCount = CHANNEL_CHOICES.find(c => String(c) === value);
                    if (channelCount !== undefined) {
                      dispatch({type: 'SET_CHANNELS', channelCount});
                    }
                  }}
                  buttons={CHANNEL_CHOICES.map(c => ({value: String(c), label: c === 1 ? '1 (mono)' : '2 (stereo)'}))}
                />
              </View>
            </List.Accordion>
            <List.Accordion title="AudioRecord effects"
              description={effectsApply ? 'applied by AudioRecord' : 'not applied by MediaRecorder'}
              left={props => <List.Icon {...props} icon="creation" />}>
              {!effectsApply && (
                <Text variant="bodySmall" style={[styles.accordionBody, {color: theme.colors.onSurfaceVariant}]}>
                  Not applied by MediaRecorder.
                </Text>
              )}
              <SwitchItem label="NoiseSuppressor" value={state.config.enableNoiseSuppressor}
                onToggle={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'ns'})} />
              <SwitchItem label="AEC" value={state.config.enableAcousticEchoCanceler}
                onToggle={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'aec'})} />
              <SwitchItem label="AGC" value={state.config.enableAutomaticGainControl}
                onToggle={() => dispatch({type: 'TOGGLE_EFFECT', effect: 'agc'})} />
            </List.Accordion>
            <List.Accordion title="Route-loss policy"
              description={`verified same-device resume ${state.config.allowSameDeviceResume ? 'ON' : 'OFF'}`}
              left={props => <List.Icon {...props} icon="link-variant" />}>
              <SwitchItem
                label={`verified same-device resume ${state.config.allowSameDeviceResume ? 'ON' : 'OFF'}`}
                value={state.config.allowSameDeviceResume}
                onToggle={() => dispatch({type: 'TOGGLE_SAME_DEVICE_RESUME'})} />
            </List.Accordion>
          </Section>

          <Section title={`Saved M4A recordings (${recordings.length})`} icon="folder-music" padded={false}>
            {recordings.map(file => (
              <List.Item
                key={file.path}
                title={file.name}
                description={`${file.sizeBytes} bytes — ${new Date(file.modifiedAtMs).toISOString()}`}
                descriptionNumberOfLines={2}
                left={props => <List.Icon {...props} icon="file-music" />}
                right={props => <List.Icon {...props} icon="play-circle-outline" />}
                accessibilityLabel={`Play ${file.name}`}
                onPress={() => RobustBluetoothHeadsetVoiceNotes.playRecording(file.path).catch(error => log('error', `playback: ${messageOf(error)}`))}
              />
            ))}
            {recordings.length === 0 && <List.Item title="none" titleStyle={mono} />}
            <View style={styles.sectionActions}>
              <Button mode="outlined" icon="stop-circle-outline"
                onPress={() => RobustBluetoothHeadsetVoiceNotes.stopPlayback().catch(error => log('warn', messageOf(error)))}>
                Stop playback
              </Button>
            </View>
          </Section>

          <Section title="Live diagnostics" icon="stethoscope" padded={false}>
            <KeyValue label="audioMode" value={String(diagnostics?.audioMode ?? '-')} />
            <KeyValue label="activeRecordingConfigs" value={String(diagnostics?.activeRecordingConfigCount ?? '-')} />
            <KeyValue label="RECORD_AUDIO" value={String(diagnostics?.recordAudioPermissionGranted ?? false)} />
            <KeyValue label="BLUETOOTH_CONNECT" value={String(diagnostics?.bluetoothConnectPermissionGranted ?? false)} />
            <KeyValue label="lastPermissionResults" value={JSON.stringify(diagnostics?.permissionRequestResults ?? {})} />
            <KeyValue label="NoiseSuppressor available/enabled" value={`${String(diagnostics?.effects.noiseSuppressorAvailable ?? false)}/${String(diagnostics?.effects.noiseSuppressorEnabled ?? false)}`} />
            <KeyValue label="AEC available/enabled" value={`${String(diagnostics?.effects.acousticEchoCancelerAvailable ?? false)}/${String(diagnostics?.effects.acousticEchoCancelerEnabled ?? false)}`} />
            <KeyValue label="AGC available/enabled" value={`${String(diagnostics?.effects.automaticGainControlAvailable ?? false)}/${String(diagnostics?.effects.automaticGainControlEnabled ?? false)}`} />
          </Section>

          <Section title="All inputs (diagnostic)" icon="microphone-message" padded={false}>
            {state.inputDevices.map(device => <DeviceLine key={device.stableId} device={device} />)}
            {state.inputDevices.length === 0 && <List.Item title="none visible" titleStyle={mono} />}
          </Section>

          <Section title="All outputs (A2DP is output-only)" icon="speaker" padded={false}>
            {state.outputDevices.map(device => <DeviceLine key={device.stableId} device={device} />)}
            {state.outputDevices.length === 0 && <List.Item title="none visible" titleStyle={mono} />}
          </Section>

          <Section title={`Timestamped log (${state.logs.length})`} icon="text-box-outline">
            <View style={styles.row}>
              <Button mode="outlined" icon="export-variant"
                onPress={() => Share.share({message: buildDiagnosticExport(state, selection, eventLog.events)})}>
                Export JSON
              </Button>
              <Button mode="text" icon="delete-outline" onPress={() => dispatch({type: 'CLEAR_LOGS'})}>Clear</Button>
            </View>
            {state.logs.slice().reverse().map((entry, index) => (
              <Text
                key={`${entry.ts}-${index}`}
                variant="bodySmall"
                style={[styles.mono, {color: entry.level === 'info' ? theme.colors.onSurfaceVariant : theme.colors.error}]}>
                {new Date(entry.ts).toISOString()} [{entry.level}] {entry.message}
              </Text>
            ))}
          </Section>
        </ScrollView>
      </SafeAreaView>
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
    </View>
  );
}

function iconForKind(kind: string): string {
  switch (kind) {
    case 'Built-in':
      return 'cellphone';
    case 'Bluetooth':
    case 'Bluetooth LE':
      return 'bluetooth-audio';
    case 'USB':
      return 'usb';
    default:
      return 'headset';
  }
}

function DeviceSelector({selection, recordingActive, pendingNextDevice, onOpen}: {
  selection: DeviceSelectionState;
  recordingActive: boolean;
  pendingNextDevice: boolean;
  onOpen: () => void;
}): React.JSX.Element {
  const theme = useTheme();
  const {name, kind} = describeSelection(selection);
  const label = `Audio input: ${name}, ${kind}.` +
    (pendingNextDevice ? ' The live recording uses a different input.' : '') + ' Double tap to change.';
  return (
    <Card mode="outlined" style={{borderColor: theme.colors.primary}}>
      <TouchableRipple
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityHint="Opens a list of audio input devices"
        onPress={onOpen}
        borderless>
        <View style={styles.selector}>
          <List.Icon icon={iconForKind(kind)} color={theme.colors.primary} />
          <View style={styles.flex}>
            <Text variant="labelSmall" style={{color: theme.colors.primary}}>
              {recordingActive && pendingNextDevice ? 'Selected input (recording uses another)' : 'Input'}
            </Text>
            <Text variant="titleMedium" numberOfLines={1}>{name}</Text>
            <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
              {kind}{selection.origin === 'auto' && selection.selectedStableId !== null ? ' · auto-selected' : ''}
            </Text>
          </View>
          <List.Icon icon="chevron-up" color={theme.colors.primary} />
        </View>
      </TouchableRipple>
    </Card>
  );
}

/** Always-visible entry point to the recorder event log, with an unseen-pause badge. */
function EventLogEntry({unseenPauses, total, onOpen}: {
  unseenPauses: number;
  total: number;
  onOpen: () => void;
}): React.JSX.Element {
  const theme = useTheme();
  const label = 'Event log. ' +
    (unseenPauses > 0
      ? `${unseenPauses} automatic ${unseenPauses === 1 ? 'pause' : 'pauses'} since you last looked. `
      : 'No new automatic pauses. ') +
    `${total} ${total === 1 ? 'event' : 'events'} recorded.`;
  return (
    <Card mode="outlined">
      <TouchableRipple
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityHint="Opens the list of why the recorder paused, resumed or lost a device"
        onPress={onOpen}
        borderless>
        <View style={styles.logEntry}>
          <List.Icon icon="history" color={theme.colors.primary} />
          <View style={styles.flex}>
            <Text variant="titleSmall">Event log</Text>
            <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>why it paused or resumed</Text>
          </View>
          {unseenPauses > 0 && (
            <Badge size={24} testID="event-log-badge">{unseenPauses > 99 ? '99+' : String(unseenPauses)}</Badge>
          )}
        </View>
      </TouchableRipple>
    </Card>
  );
}

/** Bottom-sheet-like selection surface: a Paper Modal anchored to the bottom edge. */
function DeviceSheet({visible, selection, onChoose, onClose}: {
  visible: boolean;
  selection: DeviceSelectionState;
  onChoose: (stableId: string | null) => void;
  onClose: () => void;
}): React.JSX.Element {
  const theme = useTheme();
  const insets = useSafeAreaInsets();
  const rows: Array<{stableId: string | null; name: string; kind: string}> = [
    {stableId: null, name: 'Phone microphone', kind: 'Built-in'},
    ...selection.available.map(device => ({
      stableId: device.stableId,
      name: device.productName,
      kind: kindLabel(device.kind),
    })),
  ];
  return (
    <Modal
      visible={visible}
      onDismiss={onClose}
      overlayAccessibilityLabel="Close input device list"
      style={styles.sheetWrapper}
      contentContainerStyle={[
        styles.sheet,
        {backgroundColor: theme.colors.elevation.level3, paddingBottom: insets.bottom + 8},
      ]}>
      <Text variant="titleLarge" style={styles.sheetTitle} accessibilityRole="header">Select audio input</Text>
      <FlatList
        data={rows}
        keyExtractor={row => row.stableId ?? 'builtin'}
        renderItem={({item}) => {
          const selected = item.stableId === selection.selectedStableId;
          return (
            <List.Item
              title={item.name}
              description={item.kind}
              accessibilityRole="radio"
              accessibilityLabel={`${item.name}, ${item.kind}`}
              accessibilityState={{selected, checked: selected}}
              left={props => (
                <List.Icon {...props} icon={selected ? 'radiobox-marked' : 'radiobox-blank'}
                  color={selected ? theme.colors.primary : props.color} />
              )}
              right={props => <List.Icon {...props} icon={iconForKind(item.kind)} />}
              onPress={() => onChoose(item.stableId)}
            />
          );
        }}
      />
      <Button accessibilityLabel="Cancel" onPress={onClose}>Cancel</Button>
    </Modal>
  );
}

function Section({title, icon, children, padded = true}: {
  title: string;
  icon: string;
  children: React.ReactNode;
  padded?: boolean;
}): React.JSX.Element {
  return (
    <Card mode="contained">
      <Card.Title
        title={title}
        titleVariant="titleMedium"
        titleNumberOfLines={2}
        left={props => <List.Icon {...props} icon={icon} />}
      />
      {padded ? <Card.Content style={styles.sectionBody}>{children}</Card.Content> : <View>{children}</View>}
    </Card>
  );
}

function KeyValue({label, value}: {label: string; value: string}): React.JSX.Element {
  return (
    <List.Item
      title={label}
      description={value}
      descriptionNumberOfLines={4}
      descriptionStyle={styles.mono}
      style={styles.compactItem}
    />
  );
}

function SwitchItem({label, value, onToggle}: {label: string; value: boolean; onToggle: () => void}): React.JSX.Element {
  return (
    <List.Item
      title={label}
      onPress={onToggle}
      right={() => <Switch value={value} onValueChange={onToggle} accessibilityLabel={label} />}
    />
  );
}

function ChoiceAccordion<T extends string | number>({title, icon, values, active, choose}: {
  title: string;
  icon: string;
  values: readonly T[];
  active: T;
  choose: (value: T) => void;
}): React.JSX.Element {
  return (
    <List.Accordion
      title={title}
      titleNumberOfLines={2}
      description={String(active)}
      left={props => <List.Icon {...props} icon={icon} />}>
      <RadioButton.Group
        value={String(active)}
        onValueChange={next => {
          const match = values.find(value => String(value) === next);
          if (match !== undefined) {
            choose(match);
          }
        }}>
        {values.map(value => (
          <RadioButton.Item key={String(value)} label={String(value)} value={String(value)} />
        ))}
      </RadioButton.Group>
    </List.Accordion>
  );
}

function DeviceLine({device}: {device: AudioDeviceIdentity}): React.JSX.Element {
  return (
    <List.Item
      title={device.productName}
      description={`${device.kind} — ${device.stableId}`}
      descriptionNumberOfLines={2}
      descriptionStyle={styles.mono}
      left={props => <List.Icon {...props} icon={iconForKind(kindLabel(device.kind))} />}
    />
  );
}

function messageOf(value: unknown): string {
  return value instanceof Error ? value.message : String(value);
}

const styles = StyleSheet.create({
  root: {flex: 1},
  flex: {flex: 1},
  pinned: {paddingHorizontal: 16, paddingTop: 8, paddingBottom: 4, gap: 8},
  selector: {flexDirection: 'row', alignItems: 'center', minHeight: 64, paddingHorizontal: 12, paddingVertical: 8, gap: 8},
  logEntry: {flexDirection: 'row', alignItems: 'center', minHeight: 56, paddingHorizontal: 12, gap: 8},
  content: {padding: 16, paddingBottom: 32, gap: 12},
  row: {flexDirection: 'row', flexWrap: 'wrap', gap: 8, alignItems: 'center', marginTop: 8},
  sectionBody: {gap: 4},
  sectionActions: {padding: 12, flexDirection: 'row'},
  accordionBody: {paddingHorizontal: 16, paddingBottom: 12},
  compactItem: {paddingVertical: 2},
  mono: {fontFamily: 'monospace', fontSize: 12},
  sheetWrapper: {margin: 0, justifyContent: 'flex-end'},
  sheet: {borderTopLeftRadius: 28, borderTopRightRadius: 28, paddingTop: 16, paddingHorizontal: 8, maxHeight: '75%'},
  sheetTitle: {paddingHorizontal: 16, paddingBottom: 8},
});

export default App;
