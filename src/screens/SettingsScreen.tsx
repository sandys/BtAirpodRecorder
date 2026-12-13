import React from 'react';
import {Linking, ScrollView, Share, StyleSheet, View} from 'react-native';
import {Button, Chip, List, SegmentedButtons, Switch, Text, useTheme} from 'react-native-paper';
import {
  AUDIO_MODE_CHOICES,
  AUDIO_SOURCE_CHOICES,
  BIT_RATE_CHOICES,
  buildDiagnosticExport,
  CHANNEL_CHOICES,
  ENGINE_CHOICES,
  routeVerdict,
  SAMPLE_RATE_CHOICES,
} from '../consoleReducer';
import type {ConsoleAction, ConsoleState} from '../consoleReducer';
import type {DeviceSelectionState} from '../deviceSelection';
import {
  ChoiceAccordion,
  DeviceLine,
  KeyValue,
  messageOf,
  Section,
  shared,
  SwitchItem,
} from '../components/common';
import {RecorderEngine, RecorderStatePhase} from '../types';
import type {RecorderEvent} from '../types';

export const AUTO_RECORD_LABEL = 'Start recording when the app opens';

export interface SettingsScreenProps {
  state: ConsoleState;
  dispatch: React.Dispatch<ConsoleAction>;
  selection: DeviceSelectionState;
  events: readonly RecorderEvent[];
  autoRecordOnOpen: boolean;
  onToggleAutoRecord: (value: boolean) => void;
  onRequestPermissions: (includeBluetooth: boolean) => Promise<unknown>;
  onLog: (level: 'info' | 'warn' | 'error', message: string) => void;
}

export function SettingsScreen(props: SettingsScreenProps): React.JSX.Element {
  const {state, dispatch} = props;
  const theme = useTheme();
  const rec = state.recorderState;
  const route = rec?.route;
  const diagnostics = state.diagnostics;
  const verdict = routeVerdict(rec);
  const phase = rec?.phase ?? RecorderStatePhase.IDLE;
  const effectsApply = state.config.engine === RecorderEngine.AUDIO_RECORD;
  const mono = [shared.mono, {color: theme.colors.onSurfaceVariant}];

  return (
    <ScrollView style={shared.flex} contentContainerStyle={styles.content}>
      <Section title="Opening the app" icon="gesture-tap" padded={false}>
        <List.Item
          title={AUTO_RECORD_LABEL}
          description="Off by default. When on, the Record screen becomes one big button and recording starts by itself each time you open the app, if microphone access is already allowed."
          descriptionNumberOfLines={5}
          onPress={() => props.onToggleAutoRecord(!props.autoRecordOnOpen)}
          right={() => (
            <Switch
              value={props.autoRecordOnOpen}
              onValueChange={props.onToggleAutoRecord}
              accessibilityLabel={AUTO_RECORD_LABEL}
            />
          )}
        />
      </Section>

      <Section title="Recording options" icon="tune" padded={false}>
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
          left={p => <List.Icon {...p} icon="surround-sound" />}>
          <View style={shared.accordionBody}>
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
          left={p => <List.Icon {...p} icon="creation" />}>
          {!effectsApply && (
            <Text variant="bodySmall" style={[shared.accordionBody, {color: theme.colors.onSurfaceVariant}]}>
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
          left={p => <List.Icon {...p} icon="link-variant" />}>
          <SwitchItem
            label={`verified same-device resume ${state.config.allowSameDeviceResume ? 'ON' : 'OFF'}`}
            value={state.config.allowSameDeviceResume}
            onToggle={() => dispatch({type: 'TOGGLE_SAME_DEVICE_RESUME'})} />
        </List.Accordion>
      </Section>

      <Text variant="titleLarge" accessibilityRole="header" style={styles.heading}>Diagnostics</Text>
      <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>
        Public Android APIs only. A route is shown as verified only after both
        AudioManager and the active recorder report the selected identity.
      </Text>

      <Section title="Recorder" icon="microphone">
        <View style={shared.row}>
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
        <View style={shared.row}>
          <Button mode="outlined" icon="microphone-outline"
            onPress={() => props.onRequestPermissions(false).catch(error => props.onLog('error', messageOf(error)))}>
            Request microphone
          </Button>
          <Button mode="outlined" icon="bluetooth"
            onPress={() => props.onRequestPermissions(true).catch(error => props.onLog('error', messageOf(error)))}>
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
        <View style={shared.row}>
          <Button mode="outlined" icon="export-variant"
            onPress={() => Share.share({message: buildDiagnosticExport(state, props.selection, props.events)})}>
            Export JSON
          </Button>
          <Button mode="text" icon="delete-outline" onPress={() => dispatch({type: 'CLEAR_LOGS'})}>Clear</Button>
        </View>
        {state.logs.slice().reverse().map((entry, index) => (
          <Text
            key={`${entry.ts}-${index}`}
            variant="bodySmall"
            style={[shared.mono, {color: entry.level === 'info' ? theme.colors.onSurfaceVariant : theme.colors.error}]}>
            {new Date(entry.ts).toISOString()} [{entry.level}] {entry.message}
          </Text>
        ))}
      </Section>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  content: {padding: 16, paddingBottom: 32, gap: 12},
  heading: {marginTop: 8},
});
