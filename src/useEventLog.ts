import {useCallback, useEffect, useState} from 'react';
import {
  RECORDER_EVENT,
  RobustBluetoothHeadsetVoiceNotes,
  RobustBluetoothHeadsetVoiceNotesEvents,
} from './RobustBluetoothHeadsetVoiceNotes';
import {
  countUnseenPauses,
  MAX_EVENTS_IN_MEMORY,
  mergeLiveEvent,
  mergeLoadedEvents,
} from './eventLogFormat';
import type {RecorderEvent} from './types';

export interface EventLogHandle {
  /** Newest first. */
  events: RecorderEvent[];
  /** Automatic (route) pauses since the log was last viewed (or since launch). */
  unseenPauses: number;
  reload: () => Promise<void>;
  clear: () => Promise<void>;
  markViewed: () => void;
}

/**
 * Keeps the native recorder event log in memory (initial load + live
 * `eventLogged` events). The badge counts route pauses newer than the last time the
 * log screen was opened; it starts at app launch so only pauses of this run count.
 */
export function useEventLog(): EventLogHandle {
  const [events, setEvents] = useState<RecorderEvent[]>([]);
  const [lastViewedMs, setLastViewedMs] = useState<number>(() => Date.now());

  const reload = useCallback(async () => {
    try {
      const loaded = await RobustBluetoothHeadsetVoiceNotes.getEventLog(MAX_EVENTS_IN_MEMORY);
      setEvents(current => mergeLoadedEvents(current, loaded));
    } catch {
      // Native module missing or log unavailable: the screen simply stays empty.
    }
  }, []);

  useEffect(() => {
    reload();
    const subscription = RobustBluetoothHeadsetVoiceNotesEvents?.addListener(
      RECORDER_EVENT.EVENT_LOGGED,
      (event: RecorderEvent) => setEvents(current => mergeLiveEvent(current, event)),
    );
    return () => subscription?.remove();
  }, [reload]);

  const clear = useCallback(async () => {
    await RobustBluetoothHeadsetVoiceNotes.clearEventLog();
    setEvents([]);
  }, []);

  const markViewed = useCallback(() => setLastViewedMs(Date.now()), []);

  return {
    events,
    unseenPauses: countUnseenPauses(events, lastViewedMs),
    reload,
    clear,
    markViewed,
  };
}
