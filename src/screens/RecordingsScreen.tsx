import React, {useState} from 'react';
import {FlatList, StyleSheet, View} from 'react-native';
import {Button, Dialog, IconButton, List, Portal, Text, useTheme} from 'react-native-paper';
import {formatRecordingDetails, formatRecordingName} from '../recordingFormat';
import type {RecordingFile} from '../types';

export interface RecordingsScreenProps {
  recordings: readonly RecordingFile[];
  /** Path of the file the active recording session is writing (cannot be played/deleted). */
  inProgressPath: string | null;
  /** Path currently playing, if any. */
  playingPath: string | null;
  nowMs: number;
  onPlay: (path: string) => void;
  onStop: () => void;
  onDelete: (path: string) => void;
}

export function RecordingsScreen(props: RecordingsScreenProps): React.JSX.Element {
  const theme = useTheme();
  const [pendingDelete, setPendingDelete] = useState<RecordingFile | null>(null);
  const sorted = props.recordings.slice().sort((a, b) => b.modifiedAtMs - a.modifiedAtMs);
  const nameOf = (file: RecordingFile) => formatRecordingName(file.modifiedAtMs, props.nowMs);

  return (
    <View style={styles.flex}>
      <FlatList
        data={sorted}
        keyExtractor={file => file.path}
        contentContainerStyle={sorted.length === 0 ? styles.emptyWrap : undefined}
        ListEmptyComponent={
          <View style={styles.empty}>
            <Text variant="titleMedium" style={styles.center}>No recordings yet</Text>
            <Text variant="bodyMedium" style={[styles.center, {color: theme.colors.onSurfaceVariant}]}>
              Open the Record tab and tap Record. Your recordings will appear here.
            </Text>
          </View>
        }
        renderItem={({item}) => {
          const name = nameOf(item);
          const inProgress = item.path === props.inProgressPath;
          const playing = item.path === props.playingPath;
          return (
            <List.Item
              title={name}
              description={inProgress ? 'Recording in progress' : formatRecordingDetails(item.sizeBytes, item.durationMs)}
              left={leftProps => <List.Icon {...leftProps} icon="microphone" />}
              right={() => (
                <View style={styles.actions}>
                  <IconButton
                    icon={playing ? 'stop' : 'play'}
                    mode="contained-tonal"
                    accessibilityLabel={playing ? `Stop playing ${name}` : `Play recording ${name}`}
                    disabled={inProgress}
                    onPress={() => (playing ? props.onStop() : props.onPlay(item.path))}
                  />
                  <IconButton
                    icon="delete-outline"
                    accessibilityLabel={`Delete recording ${name}`}
                    disabled={inProgress}
                    onPress={() => setPendingDelete(item)}
                  />
                </View>
              )}
            />
          );
        }}
      />
      <Portal>
        <Dialog visible={pendingDelete !== null} onDismiss={() => setPendingDelete(null)}>
          <Dialog.Title>Delete recording?</Dialog.Title>
          <Dialog.Content>
            <Text variant="bodyMedium">
              {pendingDelete ? `${nameOf(pendingDelete)} will be deleted permanently.` : ''}
            </Text>
          </Dialog.Content>
          <Dialog.Actions>
            <Button accessibilityLabel="Cancel delete" onPress={() => setPendingDelete(null)}>Cancel</Button>
            <Button
              accessibilityLabel="Confirm delete recording"
              textColor={theme.colors.error}
              onPress={() => {
                const file = pendingDelete;
                setPendingDelete(null);
                if (file) {
                  props.onDelete(file.path);
                }
              }}>
              Delete
            </Button>
          </Dialog.Actions>
        </Dialog>
      </Portal>
    </View>
  );
}

const styles = StyleSheet.create({
  flex: {flex: 1},
  emptyWrap: {flexGrow: 1, justifyContent: 'center'},
  empty: {padding: 32, gap: 8},
  center: {textAlign: 'center'},
  actions: {flexDirection: 'row', alignItems: 'center'},
});
