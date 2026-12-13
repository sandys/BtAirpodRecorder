/** Human formatting for recordings and the recording timer (pure). */

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

function two(value: number): string {
  return String(value).padStart(2, '0');
}

function startOfDay(ms: number): number {
  const d = new Date(ms);
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}

/**
 * "Today 14:05", "Yesterday 09:12", otherwise "12 Dec 14:05" (device local time).
 * A timestamp in the future (clock change) uses the date form.
 */
export function formatRecordingName(modifiedAtMs: number, nowMs: number): string {
  const d = new Date(modifiedAtMs);
  const time = `${two(d.getHours())}:${two(d.getMinutes())}`;
  const today = startOfDay(nowMs);
  const day = startOfDay(modifiedAtMs);
  if (day === today) {
    return `Today ${time}`;
  }
  const yesterday = startOfDay(today - 12 * 3600 * 1000);
  if (day === yesterday) {
    return `Yesterday ${time}`;
  }
  return `${d.getDate()} ${MONTHS[d.getMonth()]} ${time}`;
}

/** Size in MB with one decimal: "1.2 MB" (MB = 1,000,000 bytes, as phones show it). */
export function formatSizeMb(bytes: number): string {
  return `${(Math.max(0, bytes) / 1_000_000).toFixed(1)} MB`;
}

/** Timer text: "mm:ss", or "h:mm:ss" from one hour on. Negative/NaN -> "00:00". */
export function formatClock(ms: number): string {
  const total = Number.isFinite(ms) ? Math.max(0, Math.floor(ms / 1000)) : 0;
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  return h > 0 ? `${h}:${two(m)}:${two(s)}` : `${two(m)}:${two(s)}`;
}

/** Subtitle of a recordings row: "2:05 · 1.2 MB" (duration omitted when unknown). */
export function formatRecordingDetails(sizeBytes: number, durationMs?: number | null): string {
  const size = formatSizeMb(sizeBytes);
  return typeof durationMs === 'number' && durationMs > 0
    ? `${formatClock(durationMs)} \u00B7 ${size}`
    : size;
}
