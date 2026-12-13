import React, {useCallback, useMemo, useState} from 'react';
import {FlatList, Share, StyleSheet, View} from 'react-native';
import {
  Appbar,
  Button,
  Card,
  Chip,
  Dialog,
  List,
  Modal,
  Text,
  useTheme,
} from 'react-native-paper';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {
  buildEventLogExport,
  eventAccessibilityLabel,
  eventDetails,
  EVENT_FILTERS,
  EVENT_FILTER_LABELS,
  filterEvents,
  formatClockTime,
  formatEventMessage,
} from './eventLogFormat';
import type {EventFilter} from './eventLogFormat';
import {severityIconName, severityTone} from './theme';
import type {RecorderEvent} from './types';

interface Props {
  visible: boolean;
  /** Newest first. */
  events: readonly RecorderEvent[];
  onClose: () => void;
  onClear: () => Promise<void> | void;
}

/**
 * Full-screen recorder event log: why the recorder paused/resumed, and which
 * devices connected/disconnected. Newest first, filterable, live-updating
 * (the parent feeds `events` from the `eventLogged` native event).
 * Rendered in a Paper Portal; the app bar handles the status-bar inset and the
 * list/footer the navigation-bar inset.
 */
export function EventLogScreen({visible, events, onClose, onClear}: Props): React.JSX.Element {
  const theme = useTheme();
  const insets = useSafeAreaInsets();
  const [filter, setFilter] = useState<EventFilter>('all');
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(new Set());
  const [confirmClear, setConfirmClear] = useState(false);
  const visibleEvents = useMemo(() => filterEvents(events, filter), [events, filter]);

  const toggle = useCallback((id: string) => {
    setExpanded(current => {
      const next = new Set(current);
      if (next.has(id)) {
        next.delete(id);
      } else {
        next.add(id);
      }
      return next;
    });
  }, []);

  const close = useCallback(() => {
    setConfirmClear(false);
    onClose();
  }, [onClose]);

  const share = useCallback(() => {
    Share.share({message: buildEventLogExport(events, Date.now()), title: 'Recorder event log'}).catch(
      () => undefined,
    );
  }, [events]);

  const doClear = useCallback(async () => {
    setConfirmClear(false);
    setExpanded(new Set());
    await onClear();
  }, [onClear]);

  return (
    <>
      <Modal
        visible={visible}
        onDismiss={close}
        dismissable
        dismissableBackButton
        style={styles.modal}
        // The app bar below handles the top inset and the list the bottom inset.
        contentContainerStyle={[styles.content, {backgroundColor: theme.colors.background}]}>
        <Appbar.Header mode="small" elevated>
          <Appbar.Action icon="close" accessibilityLabel="Close event log" onPress={close} />
          <Appbar.Content title="Event log" />
          <Appbar.Action
            icon="share-variant"
            accessibilityLabel="Share event log as JSON"
            onPress={share}
          />
          <Appbar.Action
            icon="delete-sweep"
            accessibilityLabel="Clear event log"
            disabled={events.length === 0}
            onPress={() => setConfirmClear(true)}
          />
        </Appbar.Header>

        <View style={styles.filters} accessibilityRole="tablist">
          {EVENT_FILTERS.map(key => (
            <Chip
              key={key}
              mode="outlined"
              showSelectedCheck
              selected={key === filter}
              accessibilityRole="tab"
              accessibilityLabel={`${EVENT_FILTER_LABELS[key]} filter`}
              onPress={() => setFilter(key)}>
              {EVENT_FILTER_LABELS[key]}
            </Chip>
          ))}
        </View>

        <Text
          variant="labelMedium"
          style={[styles.count, {color: theme.colors.onSurfaceVariant}]}
          accessibilityLiveRegion="polite">
          {`${visibleEvents.length} of ${events.length} events, newest first`}
        </Text>

        <FlatList
          style={styles.list}
          contentContainerStyle={{paddingBottom: insets.bottom + 16, paddingLeft: insets.left, paddingRight: insets.right}}
          data={visibleEvents}
          keyExtractor={item => item.id}
          initialNumToRender={20}
          ListEmptyComponent={
            <Text variant="bodyMedium" style={[styles.empty, {color: theme.colors.onSurfaceVariant}]}>
              {events.length === 0 ? 'No events recorded yet.' : 'No events match this filter.'}
            </Text>
          }
          renderItem={({item}) => (
            <EventRow event={item} expanded={expanded.has(item.id)} onToggle={toggle} />
          )}
        />

      </Modal>
      {/* Both Modal and Dialog render through the Paper portal host; the dialog mounts later, so it stacks on top. */}
      <Dialog visible={confirmClear} onDismiss={() => setConfirmClear(false)}>
        <Dialog.Title>Clear event log?</Dialog.Title>
        <Dialog.Content>
          <Text variant="bodyMedium">
            {`Delete all ${events.length} ${events.length === 1 ? 'event' : 'events'}? This cannot be undone.`}
          </Text>
        </Dialog.Content>
        <Dialog.Actions>
          <Button
            accessibilityLabel="Cancel clearing the event log"
            onPress={() => setConfirmClear(false)}>
            Cancel
          </Button>
          <Button
            accessibilityLabel="Confirm clear event log"
            textColor={theme.colors.error}
            onPress={doClear}>
            Delete all
          </Button>
        </Dialog.Actions>
      </Dialog>
    </>
  );
}

function EventRow({event, expanded, onToggle}: {
  event: RecorderEvent;
  expanded: boolean;
  onToggle: (id: string) => void;
}): React.JSX.Element {
  const theme = useTheme();
  const color = severityTone(theme, event.severity);
  return (
    <Card mode="outlined" style={[styles.row, {borderLeftColor: color}]}>
      <List.Accordion
        testID={`event-row-${event.id}`}
        title={formatEventMessage(event)}
        titleNumberOfLines={4}
        description={formatClockTime(event.timeMs)}
        left={props => <List.Icon {...props} icon={severityIconName(event.severity)} color={color} />}
        expanded={expanded}
        onPress={() => onToggle(event.id)}
        accessibilityLabel={eventAccessibilityLabel(event)}
        style={styles.accordion}>
        <View style={styles.details}>
          {eventDetails(event).map(row => (
            <Text key={row.label} variant="bodySmall" style={styles.detail} selectable>
              {`${row.label}: ${row.value}`}
            </Text>
          ))}
        </View>
      </List.Accordion>
    </Card>
  );
}

const styles = StyleSheet.create({
  modal: {margin: 0, justifyContent: 'flex-start'},
  content: {flex: 1, marginTop: 0, marginBottom: 0},
  filters: {flexDirection: 'row', flexWrap: 'wrap', gap: 8, paddingHorizontal: 16, paddingTop: 12},
  count: {paddingHorizontal: 16, paddingTop: 12},
  list: {flex: 1, marginTop: 4},
  empty: {padding: 24, textAlign: 'center'},
  row: {marginHorizontal: 12, marginTop: 8, borderLeftWidth: 4, overflow: 'hidden'},
  accordion: {backgroundColor: 'transparent'},
  details: {paddingHorizontal: 16, paddingBottom: 12, gap: 4},
  detail: {fontFamily: 'monospace'},
});
