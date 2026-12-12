import React, {useCallback, useMemo, useState} from 'react';
import {FlatList, Modal, Pressable, SafeAreaView, Share, StyleSheet, Text, View} from 'react-native';
import {
  buildEventLogExport,
  eventAccessibilityLabel,
  eventDetails,
  EVENT_FILTERS,
  EVENT_FILTER_LABELS,
  filterEvents,
  formatClockTime,
  formatEventMessage,
  severityColor,
  severityIcon,
} from './eventLogFormat';
import type {EventFilter} from './eventLogFormat';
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
 */
export function EventLogScreen({visible, events, onClose, onClear}: Props): React.JSX.Element {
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
    <Modal visible={visible} animationType="slide" onRequestClose={close}>
      <SafeAreaView style={styles.root} accessibilityViewIsModal>
        <View style={styles.header}>
          <Text style={styles.title} accessibilityRole="header">Event log</Text>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="Close event log"
            onPress={close}
            style={styles.action}>
            <Text style={styles.actionText}>Close</Text>
          </Pressable>
        </View>

        <View style={styles.filters} accessibilityRole="tablist">
          {EVENT_FILTERS.map(key => {
            const selected = key === filter;
            return (
              <Pressable
                key={key}
                accessibilityRole="tab"
                accessibilityLabel={`${EVENT_FILTER_LABELS[key]} filter`}
                accessibilityState={{selected}}
                onPress={() => setFilter(key)}
                style={[styles.filter, selected && styles.filterActive]}>
                <Text style={[styles.filterText, selected && styles.filterTextActive]}>
                  {EVENT_FILTER_LABELS[key]}
                </Text>
              </Pressable>
            );
          })}
        </View>

        <Text style={styles.count} accessibilityLiveRegion="polite">
          {`${visibleEvents.length} of ${events.length} events, newest first`}
        </Text>

        <FlatList
          style={styles.list}
          data={visibleEvents}
          keyExtractor={item => item.id}
          initialNumToRender={20}
          ListEmptyComponent={
            <Text style={styles.empty}>
              {events.length === 0 ? 'No events recorded yet.' : 'No events match this filter.'}
            </Text>
          }
          renderItem={({item}) => (
            <EventRow event={item} expanded={expanded.has(item.id)} onToggle={toggle} />
          )}
        />

        {confirmClear ? (
          <View style={styles.confirm} accessibilityLiveRegion="assertive">
            <Text style={styles.confirmText}>
              {`Delete all ${events.length} ${events.length === 1 ? 'event' : 'events'}? This cannot be undone.`}
            </Text>
            <View style={styles.footerRow}>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel="Cancel clearing the event log"
                onPress={() => setConfirmClear(false)}
                style={styles.action}>
                <Text style={styles.actionText}>Cancel</Text>
              </Pressable>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel="Confirm clear event log"
                onPress={doClear}
                style={[styles.action, styles.danger]}>
                <Text style={styles.actionText}>Delete all</Text>
              </Pressable>
            </View>
          </View>
        ) : (
          <View style={styles.footerRow}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="Share event log as JSON"
              onPress={share}
              style={styles.action}>
              <Text style={styles.actionText}>Share</Text>
            </Pressable>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="Clear event log"
              accessibilityState={{disabled: events.length === 0}}
              disabled={events.length === 0}
              onPress={() => setConfirmClear(true)}
              style={[styles.action, events.length === 0 && styles.disabled]}>
              <Text style={styles.actionText}>Clear</Text>
            </Pressable>
          </View>
        )}
      </SafeAreaView>
    </Modal>
  );
}

function EventRow({event, expanded, onToggle}: {
  event: RecorderEvent;
  expanded: boolean;
  onToggle: (id: string) => void;
}): React.JSX.Element {
  const color = severityColor(event.severity);
  return (
    <Pressable
      testID={`event-row-${event.id}`}
      accessibilityRole="button"
      accessibilityLabel={eventAccessibilityLabel(event)}
      accessibilityHint={expanded ? 'Double tap to hide details' : 'Double tap to show details'}
      accessibilityState={{expanded}}
      onPress={() => onToggle(event.id)}
      style={[styles.row, {borderLeftColor: color}]}>
      <View style={styles.rowTop}>
        <Text style={styles.time}>{formatClockTime(event.timeMs)}</Text>
        <Text style={[styles.icon, {color}]} accessible={false}>{severityIcon(event.severity)}</Text>
        <Text style={styles.message}>{formatEventMessage(event)}</Text>
      </View>
      {expanded && (
        <View style={styles.details}>
          {eventDetails(event).map(row => (
            <Text key={row.label} style={styles.detail} selectable>
              <Text style={styles.detailLabel}>{row.label}: </Text>
              {row.value}
            </Text>
          ))}
        </View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: '#0b0b0d'},
  header: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', paddingHorizontal: 16, paddingTop: 8},
  title: {color: '#fff', fontSize: 20, fontWeight: '700'},
  filters: {flexDirection: 'row', flexWrap: 'wrap', gap: 8, paddingHorizontal: 16, paddingTop: 8},
  filter: {minHeight: 48, minWidth: 48, paddingHorizontal: 14, justifyContent: 'center', borderRadius: 24, backgroundColor: '#1a1a1f', borderWidth: 1, borderColor: '#333'},
  filterActive: {backgroundColor: '#243b63', borderColor: '#8ab4f8'},
  filterText: {color: '#bbb', fontSize: 13},
  filterTextActive: {color: '#fff', fontWeight: '600'},
  count: {color: '#9aa0a6', fontSize: 12, paddingHorizontal: 16, paddingTop: 8},
  list: {flex: 1, marginTop: 4},
  empty: {color: '#9aa0a6', padding: 24, textAlign: 'center'},
  row: {minHeight: 48, marginHorizontal: 12, marginTop: 6, padding: 10, borderRadius: 8, backgroundColor: '#1a1a1f', borderLeftWidth: 4},
  rowTop: {flexDirection: 'row', alignItems: 'flex-start', gap: 8},
  time: {color: '#9aa0a6', fontFamily: 'monospace', fontSize: 11, marginTop: 2},
  icon: {fontSize: 14, width: 18, textAlign: 'center'},
  message: {color: '#fff', fontSize: 14, flex: 1},
  details: {marginTop: 8, paddingTop: 6, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: '#333'},
  detail: {color: '#ddd', fontFamily: 'monospace', fontSize: 11, marginTop: 3},
  detailLabel: {color: '#8ab4f8'},
  footerRow: {flexDirection: 'row', justifyContent: 'space-between', gap: 12, padding: 12},
  action: {minHeight: 48, minWidth: 96, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center', borderRadius: 24, backgroundColor: '#243b63', borderWidth: 1, borderColor: '#8ab4f8'},
  actionText: {color: '#fff', fontSize: 15, fontWeight: '600'},
  danger: {backgroundColor: '#7a1f1f', borderColor: '#f28b82'},
  disabled: {opacity: 0.4},
  confirm: {padding: 12, backgroundColor: '#2a1515'},
  confirmText: {color: '#fff', fontSize: 14},
});
