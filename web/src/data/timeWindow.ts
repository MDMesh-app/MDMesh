// Daily time window model and evaluation shared with server (TimeWindows.java) and Android agent
// (DailyTimeWindow.kt), pinned by proto/vectors/daily-time-window.json.

export interface DailyTimeWindow {
  /** Inclusive start minute of day, 0..1439. */
  startMinute: number;
  /** Exclusive end minute of day, 0..1439; must differ from startMinute. */
  endMinute: number;
  /** Optional unique ISO-8601 weekdays (1 = Monday .. 7 = Sunday). Omitted or null matches every day. */
  days?: number[] | null;
}

export const MIN_MINUTE = 0;
export const MAX_MINUTE = 1439;
export const ISO_WEEKDAYS = [1, 2, 3, 4, 5, 6, 7] as const;

const ALLOWED_KEYS: ReadonlySet<string> = new Set(['startMinute', 'endMinute', 'days']);

function isIntInRange(value: unknown, min: number, max: number): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max;
}

export function isValidTimeWindow(value: unknown): value is DailyTimeWindow {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false;
  const obj = value as Record<string, unknown>;
  for (const key of Object.keys(obj)) {
    if (!ALLOWED_KEYS.has(key)) return false;
  }
  const { startMinute, endMinute, days } = obj;
  if (!isIntInRange(startMinute, MIN_MINUTE, MAX_MINUTE)) return false;
  if (!isIntInRange(endMinute, MIN_MINUTE, MAX_MINUTE)) return false;
  if (startMinute === endMinute) return false;
  if (days !== undefined && days !== null) {
    if (!Array.isArray(days) || days.length === 0) return false;
    const seen = new Set<number>();
    for (const day of days) {
      if (!isIntInRange(day, 1, 7) || seen.has(day)) return false;
      seen.add(day);
    }
  }
  return true;
}

function previousIsoDay(isoDayOfWeek: number): number {
  return isoDayOfWeek === 1 ? 7 : isoDayOfWeek - 1;
}

export function timeWindowContains(
  window: DailyTimeWindow,
  isoDayOfWeek: number,
  minuteOfDay: number,
): boolean {
  if (!isValidTimeWindow(window)) return false;
  if (!isIntInRange(isoDayOfWeek, 1, 7) || !isIntInRange(minuteOfDay, MIN_MINUTE, MAX_MINUTE)) {
    return false;
  }
  const matchesDay = (day: number) => window.days == null || window.days.includes(day);
  if (window.startMinute < window.endMinute) {
    return minuteOfDay >= window.startMinute && minuteOfDay < window.endMinute && matchesDay(isoDayOfWeek);
  }
  if (minuteOfDay >= window.startMinute) {
    return matchesDay(isoDayOfWeek);
  }
  if (minuteOfDay < window.endMinute) {
    return matchesDay(previousIsoDay(isoDayOfWeek));
  }
  return false;
}

/** Formats a minute of day (0..1439) as HH:MM, or '' if out of range. */
export function formatMinute(minute: number): string {
  if (!isIntInRange(minute, MIN_MINUTE, MAX_MINUTE)) return '';
  const hh = String(Math.floor(minute / 60)).padStart(2, '0');
  const mm = String(minute % 60).padStart(2, '0');
  return `${hh}:${mm}`;
}

/** Parses an HH:MM string (00:00..23:59) into a minute of day (0..1439), or null if invalid. */
export function parseTimeValue(value: string): number | null {
  const match = /^(\d{2}):(\d{2})$/.exec(value.trim());
  if (!match) return null;
  const hours = Number(match[1]);
  const minutes = Number(match[2]);
  if (hours < 0 || hours > 23 || minutes < 0 || minutes > 59) return null;
  return hours * 60 + minutes;
}
