import {formatClock, formatRecordingDetails, formatRecordingName, formatSizeMb} from '../src/recordingFormat';

const at = (y: number, mo: number, d: number, h: number, mi: number) => new Date(y, mo - 1, d, h, mi).getTime();
const NOW = at(2025, 12, 12, 16, 30);

describe('formatRecordingName', () => {
  it('uses Today / Yesterday / date', () => {
    expect(formatRecordingName(at(2025, 12, 12, 14, 5), NOW)).toBe('Today 14:05');
    expect(formatRecordingName(at(2025, 12, 12, 0, 0), NOW)).toBe('Today 00:00');
    expect(formatRecordingName(at(2025, 12, 11, 9, 12), NOW)).toBe('Yesterday 09:12');
    expect(formatRecordingName(at(2025, 12, 11, 23, 59), NOW)).toBe('Yesterday 23:59');
    expect(formatRecordingName(at(2025, 12, 10, 23, 59), NOW)).toBe('10 Dec 23:59');
    expect(formatRecordingName(at(2025, 1, 3, 7, 0), NOW)).toBe('3 Jan 07:00');
  });

  it('uses the date form for a timestamp in the future', () => {
    expect(formatRecordingName(at(2025, 12, 13, 8, 0), NOW)).toBe('13 Dec 08:00');
  });

  it('treats just after midnight as Today and just before as Yesterday', () => {
    const early = at(2025, 12, 12, 0, 10);
    expect(formatRecordingName(at(2025, 12, 11, 23, 50), early)).toBe('Yesterday 23:50');
  });
});

describe('sizes, clock and details', () => {
  it('formats MB with one decimal', () => {
    expect(formatSizeMb(1_234_567)).toBe('1.2 MB');
    expect(formatSizeMb(0)).toBe('0.0 MB');
    expect(formatSizeMb(-5)).toBe('0.0 MB');
  });

  it('formats mm:ss and h:mm:ss', () => {
    expect(formatClock(0)).toBe('00:00');
    expect(formatClock(999)).toBe('00:00');
    expect(formatClock(65_000)).toBe('01:05');
    expect(formatClock(3_599_000)).toBe('59:59');
    expect(formatClock(3_661_000)).toBe('1:01:01');
    expect(formatClock(-1)).toBe('00:00');
    expect(formatClock(Number.NaN)).toBe('00:00');
  });

  it('omits an unknown duration', () => {
    expect(formatRecordingDetails(1_500_000, 125_000)).toBe('02:05 \u00B7 1.5 MB');
    expect(formatRecordingDetails(1_500_000)).toBe('1.5 MB');
    expect(formatRecordingDetails(1_500_000, 0)).toBe('1.5 MB');
  });
});
