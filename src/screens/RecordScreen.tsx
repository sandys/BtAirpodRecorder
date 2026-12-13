import React, {useEffect, useRef} from 'react';
import {Animated, Pressable, ScrollView, StyleSheet, View} from 'react-native';
import {Badge, Banner, Button, Card, Icon, List, Text, TouchableRipple, useTheme} from 'react-native-paper';
import {describeSelection} from '../deviceSelection';
import type {DeviceSelectionState} from '../deviceSelection';
import {iconForKind} from '../components/common';
import {controlStates, describeStatus} from '../recordStatus';
import {formatClock} from '../recordingFormat';
import {useElapsed} from '../useElapsed';
import {useReduceMotion} from '../useReduceMotion';
import {RecorderStatePhase} from '../types';
import type {RecorderEvent, RecorderState} from '../types';

export type RecordMode = 'standard' | 'auto';

export interface RecordScreenProps {
  mode: RecordMode;
  selection: DeviceSelectionState;
  recorderState: RecorderState | null;
  events: readonly RecorderEvent[];
  unseenPauses: number;
  nativeLinked: boolean;
  /** Human name of the recording just saved ("Today 14:05"), shown until the next start. */
  savedName: string | null;
  /** UI-level problem such as a denied permission. */
  notice: string | null;
  /** A start request is in flight. */
  starting: boolean;
  /** Auto-record could not start because of these missing permissions (null = no prompt). */
  permissionPrompt: string[] | null;
  onOpenSelector: () => void;
  onOpenEventLog: () => void;
  onStart: () => void;
  onPause: () => void;
  onResume: () => void;
  onFinish: () => void;
}

export function RecordScreen(props: RecordScreenProps): React.JSX.Element {
  const {mode, selection, recorderState: rec} = props;
  const theme = useTheme();
  const phase = rec?.phase ?? null;
  const states = controlStates(phase, props.starting);
  const recordingActive = phase !== null && phase !== RecorderStatePhase.IDLE &&
    phase !== RecorderStatePhase.ERROR;
  const pendingNextDevice = recordingActive && selection.selectedStableId !== (rec?.route.requestedStableId ?? null);
  const elapsed = useElapsed(rec);
  const status = describeStatus({
    state: rec,
    available: selection.available,
    events: props.events,
    savedName: props.savedName,
    notice: props.notice,
  });

  const selector = (
    <DeviceSelector
      selection={selection}
      recordingActive={recordingActive}
      pendingNextDevice={pendingNextDevice}
      onOpen={props.onOpenSelector}
    />
  );
  const statusLine = (
    <View style={styles.statusBlock}>
      <Text
        variant={mode === 'auto' ? 'displayLarge' : 'displayMedium'}
        style={styles.timer}
        accessibilityLabel={`Elapsed time ${formatClock(elapsed)}`}>
        {formatClock(elapsed)}
      </Text>
      <Text
        variant="titleMedium"
        accessibilityLiveRegion="polite"
        style={[styles.statusText, {color: status.tone === 'error' ? theme.colors.error : theme.colors.onSurface}]}>
        {status.text}
      </Text>
    </View>
  );
  const prompt = props.permissionPrompt && props.permissionPrompt.length > 0 ? (
    <Card mode="outlined" style={{borderColor: theme.colors.error}}>
      <Card.Content style={styles.promptBody}>
        <Text variant="titleSmall">Permission needed to start recording automatically</Text>
        <Text variant="bodyMedium">
          Allow {props.permissionPrompt.join(' and ')} access, then recording starts.
        </Text>
        <Button mode="contained" icon="shield-check" onPress={props.onStart}
          accessibilityLabel="Allow access and start recording">
          Allow and record
        </Button>
      </Card.Content>
    </Card>
  ) : null;
  const eventLogEntry = (
    <EventLogEntry unseenPauses={props.unseenPauses} total={props.events.length} onOpen={props.onOpenEventLog} />
  );

  return (
    <ScrollView
      style={styles.flex}
      contentContainerStyle={[styles.content, mode === 'auto' && styles.contentAuto]}>
      <Banner visible={!props.nativeLinked} icon="alert">
        Native module unavailable until an Android build is installed.
      </Banner>
      {selector}
      {prompt}
      {mode === 'standard' ? (
        <>
          <View style={styles.controls}>
            <ControlButton
              mode="contained"
              icon="record"
              label="Record"
              accessibilityLabel="Start recording"
              disabled={!states.canStart}
              onPress={props.onStart}
            />
            <ControlButton
              mode="contained-tonal"
              icon={states.showResume ? 'play' : 'pause'}
              label={states.showResume ? 'Resume' : 'Pause'}
              accessibilityLabel={states.showResume ? 'Resume recording' : 'Pause recording'}
              disabled={states.showResume ? !states.canResume : !states.canPause}
              onPress={states.showResume ? props.onResume : props.onPause}
            />
            <ControlButton
              mode="contained-tonal"
              icon="stop"
              label="Finish recording"
              accessibilityLabel="Finish recording"
              disabled={!states.canFinish}
              onPress={props.onFinish}
            />
          </View>
          {statusLine}
        </>
      ) : (
        <>
          <View style={styles.autoCenter}>
            <BigRecordButton
              recording={phase === RecorderStatePhase.RECORDING}
              live={states.canFinish}
              disabled={!states.canStart}
              onPress={props.onStart}
            />
            {statusLine}
          </View>
          <View style={styles.controls}>
            <ControlButton
              mode="contained-tonal"
              icon={states.showResume ? 'play' : 'pause'}
              label={states.showResume ? 'Resume' : 'Pause'}
              accessibilityLabel={states.showResume ? 'Resume recording' : 'Pause recording'}
              disabled={states.showResume ? !states.canResume : !states.canPause}
              onPress={states.showResume ? props.onResume : props.onPause}
            />
            <ControlButton
              mode="contained-tonal"
              icon="stop"
              label="Finish recording"
              accessibilityLabel="Finish recording"
              disabled={!states.canFinish}
              onPress={props.onFinish}
            />
          </View>
        </>
      )}
      {eventLogEntry}
    </ScrollView>
  );
}

function ControlButton({mode, icon, label, accessibilityLabel, disabled, onPress}: {
  mode: 'contained' | 'contained-tonal';
  icon: string;
  label: string;
  accessibilityLabel: string;
  disabled: boolean;
  onPress: () => void;
}): React.JSX.Element {
  return (
    <Button
      mode={mode}
      icon={icon}
      style={styles.controlButton}
      contentStyle={styles.controlContent}
      labelStyle={styles.controlLabel}
      accessibilityLabel={accessibilityLabel}
      disabled={disabled}
      onPress={onPress}>
      {label}
    </Button>
  );
}

/**
 * Shazam-style button. Idle: a big pressable "Start recording". During a session it
 * is a non-interactive pulsing indicator (Pause/Finish are the buttons below);
 * the pulse is skipped when the system asks to reduce motion.
 */
function BigRecordButton({recording, live, disabled, onPress}: {
  recording: boolean;
  live: boolean;
  disabled: boolean;
  onPress: () => void;
}): React.JSX.Element {
  const theme = useTheme();
  const reduceMotion = useReduceMotion();
  const scale = useRef(new Animated.Value(1)).current;
  useEffect(() => {
    if (!recording || reduceMotion) {
      scale.setValue(1);
      return undefined;
    }
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(scale, {toValue: 1.18, duration: 800, useNativeDriver: true}),
        Animated.timing(scale, {toValue: 1, duration: 800, useNativeDriver: true}),
      ]),
    );
    loop.start();
    return () => loop.stop();
  }, [recording, reduceMotion, scale]);

  const fill = live ? theme.colors.error : theme.colors.primary;
  const face = (
    <View style={[styles.bigFace, {backgroundColor: disabled && !live ? theme.colors.surfaceDisabled : fill}]}>
      <Icon source={live ? 'microphone' : 'record'} size={72} color={theme.colors.onPrimary} />
    </View>
  );
  return (
    <View style={styles.bigWrap}>
      <Animated.View
        testID="pulse-ring"
        style={[styles.bigRing, live ? styles.ringLive : styles.ringIdle, {backgroundColor: fill, transform: [{scale}]}]}
      />
      {live ? (
        <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">{face}</View>
      ) : (
        <Pressable
          testID="big-record-button"
          accessibilityRole="button"
          accessibilityLabel="Start recording"
          accessibilityState={{disabled}}
          disabled={disabled}
          onPress={onPress}>
          {face}
        </Pressable>
      )}
    </View>
  );
}

export function DeviceSelector({selection, recordingActive, pendingNextDevice, onOpen}: {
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
              {kind}{selection.origin === 'auto' && selection.selectedStableId !== null ? ' \u00B7 auto-selected' : ''}
            </Text>
          </View>
          <List.Icon icon="chevron-up" color={theme.colors.primary} />
        </View>
      </TouchableRipple>
    </Card>
  );
}

/** Always-visible entry point to the recorder event log, with an unseen-pause badge. */
export function EventLogEntry({unseenPauses, total, onOpen}: {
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

const styles = StyleSheet.create({
  flex: {flex: 1},
  content: {padding: 16, gap: 12},
  contentAuto: {flexGrow: 1},
  selector: {flexDirection: 'row', alignItems: 'center', minHeight: 64, paddingHorizontal: 12, paddingVertical: 8, gap: 8},
  logEntry: {flexDirection: 'row', alignItems: 'center', minHeight: 56, paddingHorizontal: 12, gap: 8},
  controls: {flexDirection: 'row', gap: 8},
  controlButton: {flex: 1, minWidth: 0},
  controlContent: {flexDirection: 'column', height: 84, paddingHorizontal: 0},
  controlLabel: {fontSize: 14, lineHeight: 18, textAlign: 'center', marginHorizontal: 4},
  statusBlock: {alignItems: 'center', gap: 4, paddingVertical: 8},
  timer: {fontVariant: ['tabular-nums'], textAlign: 'center'},
  statusText: {textAlign: 'center'},
  promptBody: {gap: 8},
  autoCenter: {flex: 1, alignItems: 'center', justifyContent: 'center', gap: 8, minHeight: 360},
  bigWrap: {width: 240, height: 240, alignItems: 'center', justifyContent: 'center'},
  bigRing: {position: 'absolute', width: 208, height: 208, borderRadius: 104},
  ringLive: {opacity: 0.25},
  ringIdle: {opacity: 0.12},
  bigFace: {width: 176, height: 176, borderRadius: 88, alignItems: 'center', justifyContent: 'center', elevation: 4},
});
