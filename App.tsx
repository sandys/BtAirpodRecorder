import React, {useCallback, useEffect, useReducer, useRef, useState} from 'react';
import {FlatList, StyleSheet, View} from 'react-native';
import {
  Appbar,
  BottomNavigation,
  Button,
  Icon,
  List,
  Modal,
  Snackbar,
  Text,
  useTheme,
} from 'react-native-paper';
import {SafeAreaView, useSafeAreaInsets} from 'react-native-safe-area-context';
import {AppProviders} from './src/AppProviders';
import {RobustBluetoothHeadsetVoiceNotes, RobustBluetoothHeadsetVoiceNotesEvents, RECORDER_EVENT} from './src/RobustBluetoothHeadsetVoiceNotes';
import {AudioDeviceKind, RecorderStatePhase} from './src/types';
import type {AudioDeviceIdentity, RecorderState, RecordingFile} from './src/types';
import {
  initialDeviceSelection,
  kindLabel,
  reduceDeviceSelection,
  selectedDevice,
} from './src/deviceSelection';
import type {DeviceSelectionState} from './src/deviceSelection';
import {isLiveSession} from './src/switchDecision';
import {useLiveInputSwitch} from './src/useLiveInputSwitch';
import {EventLogScreen} from './src/EventLogScreen';
import {useEventLog} from './src/useEventLog';
import {buildRecorderConfig, consoleReducer, initialConsoleState} from './src/consoleReducer';
import {parseSettings, serializeSettings} from './src/settings';
import {useAutoRecordOnOpen} from './src/useAutoRecordOnOpen';
import {formatRecordingName} from './src/recordingFormat';
import {iconForKind, messageOf} from './src/components/common';
import {RecordScreen} from './src/screens/RecordScreen';
import {RecordingsScreen} from './src/screens/RecordingsScreen';
import {SettingsScreen} from './src/screens/SettingsScreen';

/** App root: providers (safe area, Material 3 theme, portal host) around the screen. */
function App(): React.JSX.Element {
  return (
    <AppProviders>
      <AppScreen />
    </AppProviders>
  );
}

const TABS = [
  {key: 'record', title: 'Record', focusedIcon: 'microphone', unfocusedIcon: 'microphone-outline'},
  {key: 'recordings', title: 'Recordings', focusedIcon: 'folder-music', unfocusedIcon: 'folder-music-outline'},
  {key: 'settings', title: 'Settings', focusedIcon: 'cog', unfocusedIcon: 'cog-outline'},
];

function AppScreen(): React.JSX.Element {
  const theme = useTheme();
  const [state, dispatch] = useReducer(consoleReducer, initialConsoleState);
  const [selection, selectionDispatch] = useReducer(reduceDeviceSelection, initialDeviceSelection);
  const [tabIndex, setTabIndex] = useState(0);
  const [sheetOpen, setSheetOpen] = useState(false);
  const [eventLogOpen, setEventLogOpen] = useState(false);
  const eventLog = useEventLog();
  const [recordings, setRecordings] = useState<RecordingFile[]>([]);
  const [autoRecordOnOpen, setAutoRecordOnOpen] = useState(false);
  const [settingsLoaded, setSettingsLoaded] = useState(false);
  const [ready, setReady] = useState(false);
  const [starting, setStarting] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [savedName, setSavedName] = useState<string | null>(null);
  const [permissionPrompt, setPermissionPrompt] = useState<string[] | null>(null);
  const [playingPath, setPlayingPath] = useState<string | null>(null);
  const [snack, setSnack] = useState<string | null>(null);
  const permissionDialogOpen = useRef(false);
  const lastPersisted = useRef<string | null>(null);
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
      if (syncSelection) {
        setReady(true);
      }
    } catch (error) {
      dispatch({type: 'NATIVE_LINKED', linked: false});
      log('warn', `refresh failed: ${messageOf(error)}`);
    }
  }, [log]);

  // Persisted settings are read first; the auto-start decision waits for them.
  useEffect(() => {
    let alive = true;
    Promise.resolve()
      .then(() => RobustBluetoothHeadsetVoiceNotes.getSettings())
      .catch(() => null)
      .then(json => {
        if (!alive) {
          return;
        }
        const loaded = parseSettings(json);
        lastPersisted.current = serializeSettings(loaded);
        dispatch({type: 'CONFIG_LOADED', config: loaded.recording});
        setAutoRecordOnOpen(loaded.autoRecordOnOpen);
        setSettingsLoaded(true);
      });
    return () => {
      alive = false;
    };
  }, []);

  useEffect(() => {
    if (!settingsLoaded) {
      return;
    }
    const json = serializeSettings({autoRecordOnOpen, recording: state.config});
    if (json === lastPersisted.current) {
      return;
    }
    lastPersisted.current = json;
    Promise.resolve()
      .then(() => RobustBluetoothHeadsetVoiceNotes.setSettings(json))
      .catch(error => log('warn', `saving settings failed: ${messageOf(error)}`));
  }, [settingsLoaded, autoRecordOnOpen, state.config, log]);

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
    const playbackSubscription = RobustBluetoothHeadsetVoiceNotesEvents?.addListener(
      RECORDER_EVENT.PLAYBACK_ENDED,
      () => setPlayingPath(null),
    );
    return () => {
      subscription?.remove();
      devicesSubscription?.remove();
      playbackSubscription?.remove();
    };
  }, [refresh]);

  const selectionNeedsBluetooth = (() => {
    const kind = selectedDevice(selection)?.kind;
    return kind === AudioDeviceKind.BLUETOOTH_SCO || kind === AudioDeviceKind.BLE_HEADSET;
  })();

  const requestScopedPermissions = useCallback(async (forceBluetooth = false) => {
    const includeBluetooth = forceBluetooth || selectionNeedsBluetooth;
    permissionDialogOpen.current = true;
    try {
      const diagnostics = await RobustBluetoothHeadsetVoiceNotes.requestPermissions(includeBluetooth);
      dispatch({type: 'DIAGNOSTICS_UPDATED', diagnostics});
      log(
        'info',
        `permissions: microphone=${diagnostics.recordAudioPermissionGranted}, ` +
          `bluetooth=${diagnostics.bluetoothConnectPermissionGranted}, requestedBluetooth=${includeBluetooth}`,
      );
      return diagnostics;
    } finally {
      permissionDialogOpen.current = false;
    }
  }, [selectionNeedsBluetooth, log]);

  /** Starts with the current selection. Permissions must already be granted. */
  const beginRecording = useCallback(async () => {
    setStarting(true);
    setNotice(null);
    setSavedName(null);
    setPermissionPrompt(null);
    try {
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
      setNotice(`Could not start recording: ${messageOf(error)}`);
    } finally {
      setStarting(false);
    }
  }, [state, selection, log]);

  const onStart = useCallback(async () => {
    setNotice(null);
    try {
      const permissions = await requestScopedPermissions();
      if (!permissions.recordAudioPermissionGranted) {
        log('error', 'microphone permission denied; recording not started');
        setNotice('Microphone access is needed to record. Allow it in the app settings (Settings tab, Diagnostics).');
        return;
      }
      if (selectionNeedsBluetooth && !permissions.bluetoothConnectPermissionGranted) {
        log('error', 'Nearby Devices denied; Bluetooth recording not started (phone mic remains available)');
        setNotice('Nearby devices access is needed to record from a Bluetooth headset. Allow it, or choose the phone microphone.');
        return;
      }
      await beginRecording();
    } catch (error) {
      log('error', `start failed: ${messageOf(error)}`);
      setNotice(`Could not start recording: ${messageOf(error)}`);
    }
  }, [requestScopedPermissions, selectionNeedsBluetooth, beginRecording, log]);

  const runControl = useCallback(async (
    name: string,
    call: () => Promise<RecorderState>,
  ): Promise<RecorderState | null> => {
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
      return next;
    } catch (error) {
      log('error', `${name} failed: ${messageOf(error)}`);
      return null;
    }
  }, [log, refresh]);

  const onPause = useCallback(
    () => { runControl('pause', RobustBluetoothHeadsetVoiceNotes.pauseRecording); },
    [runControl],
  );
  const onResume = useCallback(
    () => { runControl('resume', RobustBluetoothHeadsetVoiceNotes.resumeRecording); },
    [runControl],
  );
  const onFinish = useCallback(async () => {
    const next = await runControl('stop', RobustBluetoothHeadsetVoiceNotes.stopRecording);
    if (next && next.phase === RecorderStatePhase.IDLE && !next.errorCode) {
      const now = Date.now();
      setSavedName(formatRecordingName(now, now));
    }
  }, [runControl]);

  const rec = state.recorderState;
  const route = rec?.route;
  const phase = rec?.phase ?? null;
  const recordingActive = phase !== null && phase !== RecorderStatePhase.IDLE &&
    phase !== RecorderStatePhase.ERROR;

  useAutoRecordOnOpen({
    enabled: autoRecordOnOpen,
    settingsLoaded,
    ready,
    phase,
    recordAudioGranted: state.diagnostics?.recordAudioPermissionGranted ?? null,
    bluetoothConnectGranted: state.diagnostics?.bluetoothConnectPermissionGranted ?? null,
    selectionNeedsBluetooth,
    onStart: beginRecording,
    onPrompt: setPermissionPrompt,
    refreshOnForeground: () => refresh(),
    isPermissionDialogOpen: () => permissionDialogOpen.current,
  });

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
    phase,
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

  const onPlay = useCallback((path: string) => {
    RobustBluetoothHeadsetVoiceNotes.playRecording(path)
      .then(() => setPlayingPath(path))
      .catch(error => {
        log('error', `playback: ${messageOf(error)}`);
        setSnack(`Could not play the recording: ${messageOf(error)}`);
      });
  }, [log]);
  const onStopPlayback = useCallback(() => {
    setPlayingPath(null);
    RobustBluetoothHeadsetVoiceNotes.stopPlayback().catch(error => log('warn', messageOf(error)));
  }, [log]);
  const onDelete = useCallback((path: string) => {
    RobustBluetoothHeadsetVoiceNotes.deleteRecording(path)
      .then(() => {
        setPlayingPath(current => (current === path ? null : current));
        return refresh();
      })
      .catch(error => {
        log('error', `delete: ${messageOf(error)}`);
        setSnack(`Could not delete the recording: ${messageOf(error)}`);
      });
  }, [log, refresh]);

  const onRequestPermissions = useCallback(
    (includeBluetooth: boolean) => requestScopedPermissions(includeBluetooth).then(() => refresh()),
    [requestScopedPermissions, refresh],
  );

  const tabKey = TABS[tabIndex]?.key ?? 'record';
  let scene: React.JSX.Element;
  if (tabKey === 'recordings') {
    scene = (
      <RecordingsScreen
        recordings={recordings}
        inProgressPath={recordingActive ? rec?.outputFilePath ?? null : null}
        playingPath={playingPath}
        nowMs={Date.now()}
        onPlay={onPlay}
        onStop={onStopPlayback}
        onDelete={onDelete}
      />
    );
  } else if (tabKey === 'settings') {
    scene = (
      <SettingsScreen
        state={state}
        dispatch={dispatch}
        selection={selection}
        events={eventLog.events}
        autoRecordOnOpen={autoRecordOnOpen}
        onToggleAutoRecord={setAutoRecordOnOpen}
        onRequestPermissions={onRequestPermissions}
        onLog={log}
      />
    );
  } else {
    scene = (
      <RecordScreen
        mode={autoRecordOnOpen ? 'auto' : 'standard'}
        selection={selection}
        recorderState={rec}
        events={eventLog.events}
        unseenPauses={eventLog.unseenPauses}
        nativeLinked={state.nativeLinked}
        savedName={savedName}
        notice={notice}
        starting={starting}
        permissionPrompt={permissionPrompt}
        onOpenSelector={() => setSheetOpen(true)}
        onOpenEventLog={openEventLog}
        onStart={onStart}
        onPause={onPause}
        onResume={onResume}
        onFinish={onFinish}
      />
    );
  }

  return (
    <View style={[styles.root, {backgroundColor: theme.colors.background}]}>
      <Appbar.Header elevated>
        <Appbar.Content title="Voice Notes" />
        <Appbar.Action icon="refresh" accessibilityLabel="Refresh devices" onPress={() => refresh(true)} />
      </Appbar.Header>
      <SafeAreaView edges={['left', 'right']} style={styles.flex}>
        {scene}
      </SafeAreaView>
      <BottomNavigation.Bar
        navigationState={{index: tabIndex, routes: TABS}}
        onTabPress={({route: tab}) => setTabIndex(TABS.findIndex(t => t.key === tab.key))}
        getLabelText={({route: tab}) => tab.title}
        getAccessibilityLabel={({route: tab}) => `${tab.title} tab`}
        renderIcon={({route: tab, focused, color}) => (
          <Icon source={focused ? tab.focusedIcon : tab.unfocusedIcon} size={24} color={color} />
        )}
      />
      <Snackbar visible={snack !== null} onDismiss={() => setSnack(null)} duration={5000}>
        {snack ?? ''}
      </Snackbar>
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

const styles = StyleSheet.create({
  root: {flex: 1},
  flex: {flex: 1},
  sheetWrapper: {margin: 0, justifyContent: 'flex-end'},
  sheet: {borderTopLeftRadius: 28, borderTopRightRadius: 28, paddingTop: 16, paddingHorizontal: 8, maxHeight: '75%'},
  sheetTitle: {paddingHorizontal: 16, paddingBottom: 8},
});

export default App;
