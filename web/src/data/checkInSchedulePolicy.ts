// Connectivity schedule wrapper validator and canonicalizer shared with server
// (ConnectivitySchedulePolicies.java) and Android agent (CheckInScheduleValidator.kt),
// pinned by proto/vectors/checkin-schedule.json.
//
// Enforces wrapper-only rules without tightening the shared DailyTimeWindow primitive in timeWindow.ts.

import type { Configuration } from '../api/configurations';
import { deepEqual } from './configFields';
import {
  isValidTimeWindow,
  MAX_MINUTE,
  MIN_MINUTE,
  type DailyTimeWindow,
} from './timeWindow';

export interface CheckInScheduleWindow extends DailyTimeWindow {
  days: number[];
}

export interface CheckInSchedulePolicy {
  window: CheckInScheduleWindow;
}

/** Editable draft shape (may hold intermediate invalid states such as 0 days or <60m duration). */
export interface CheckInScheduleDraft {
  window: {
    days: number[];
    startMinute: number;
    endMinute: number;
  };
}

export interface CheckInScheduleValidation {
  valid: boolean;
  errorKey?: string;
  normalized: CheckInSchedulePolicy | null;
}

export interface ScheduleTimelineSegment {
  /** Left offset percentage (0..100). */
  startPct: number;
  /** Width percentage (0..100). */
  widthPct: number;
}

/** Default schedule when first enabled: Mon–Fri 07:15–15:45 (device local time). */
export const DEFAULT_CHECK_IN_SCHEDULE: CheckInSchedulePolicy = {
  window: {
    days: [1, 2, 3, 4, 5],
    startMinute: 7 * 60 + 15,
    endMinute: 15 * 60 + 45,
  },
};

export const CHECK_IN_SCHEDULE_MIN_DURATION_MIN = 60;
export const CHECK_IN_SCHEDULE_MAX_DURATION_MIN = 1380;
export const MINUTES_PER_DAY = 1440;

export const CHECK_IN_SCHEDULE_ERRORS = {
  invalid: 'error.policies.checkInSchedule.invalid',
  windowRequired: 'error.policies.checkInSchedule.window.required',
  windowInvalid: 'error.policies.checkInSchedule.window.invalid',
  daysRequired: 'error.policies.checkInSchedule.days.required',
  durationInvalid: 'error.policies.checkInSchedule.duration.invalid',
} as const;

export type CheckInScheduleValidationResult =
  | { ok: true; value: CheckInSchedulePolicy }
  | { ok: false; errorKey: string };

/** Computes nominal open duration in minutes (1..1439) for a valid DailyTimeWindow. */
export function checkInScheduleDurationMinutes(startMinute: number, endMinute: number): number {
  return (endMinute - startMinute + MINUTES_PER_DAY) % MINUTES_PER_DAY;
}

/**
 * Validates and canonicalizes a `checkInSchedule` policy wrapper.
 * Canonical form sorts `window.days` ascending to match server/agent hashing and vectors.
 */
export function validateCheckInSchedulePolicy(value: unknown): CheckInScheduleValidationResult {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.invalid };
  }
  const obj = value as Record<string, unknown>;
  for (const key of Object.keys(obj)) {
    if (key !== 'window') {
      return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.invalid };
    }
  }
  const windowValue = obj.window;
  if (windowValue === undefined || windowValue === null) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.windowRequired };
  }
  if (typeof windowValue !== 'object' || Array.isArray(windowValue)) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.windowInvalid };
  }
  const rawWindow = windowValue as Record<string, unknown>;
  if (rawWindow.days === undefined || rawWindow.days === null) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.daysRequired };
  }
  if (Array.isArray(rawWindow.days) && rawWindow.days.length === 0) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.daysRequired };
  }
  if (!isValidTimeWindow(windowValue) || !Array.isArray(windowValue.days) || windowValue.days.length === 0) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.windowInvalid };
  }
  const duration = checkInScheduleDurationMinutes(windowValue.startMinute, windowValue.endMinute);
  if (duration < CHECK_IN_SCHEDULE_MIN_DURATION_MIN || duration > CHECK_IN_SCHEDULE_MAX_DURATION_MIN) {
    return { ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.durationInvalid };
  }
  const sortedDays = [...windowValue.days].sort((a, b) => a - b);
  return {
    ok: true,
    value: {
      window: {
        days: sortedDays,
        startMinute: windowValue.startMinute,
        endMinute: windowValue.endMinute,
      },
    },
  };
}

export function isValidCheckInSchedulePolicy(value: unknown): value is CheckInSchedulePolicy {
  return validateCheckInSchedulePolicy(value).ok;
}

/** True when `policies.checkInSchedule` is explicitly stored (neither absent nor null). */
export function hasStoredCheckInSchedule(raw: unknown): boolean {
  return raw !== null && raw !== undefined;
}

/**
 * True when a stored `policies.checkInSchedule` value is structurally malformed (e.g. a primitive like `42`,
 * an array, unknown wrapper keys, missing/non-object `window`, or uneditable field types/ranges) rather than
 * a valid or user-editable draft. Used by the editor to surface an explicit alert and Clear/Replace recovery.
 */
export function isMalformedCheckInSchedule(raw: unknown): boolean {
  if (!hasStoredCheckInSchedule(raw)) return false;
  if (typeof raw !== 'object' || Array.isArray(raw)) return true;
  const obj = raw as Record<string, unknown>;
  for (const key of Object.keys(obj)) {
    if (key !== 'window') return true;
  }
  const win = obj.window;
  if (win == null || typeof win !== 'object' || Array.isArray(win)) return true;
  const w = win as Record<string, unknown>;
  for (const key of Object.keys(w)) {
    if (key !== 'days' && key !== 'startMinute' && key !== 'endMinute') return true;
  }
  if (!Array.isArray(w.days)) return true;
  const seenDays = new Set<number>();
  for (const d of w.days) {
    if (typeof d !== 'number' || !Number.isInteger(d) || d < 1 || d > 7 || seenDays.has(d)) return true;
    seenDays.add(d);
  }
  if (typeof w.startMinute !== 'number' || !Number.isInteger(w.startMinute) || w.startMinute < MIN_MINUTE || w.startMinute > MAX_MINUTE) {
    return true;
  }
  if (typeof w.endMinute !== 'number' || !Number.isInteger(w.endMinute) || w.endMinute < MIN_MINUTE || w.endMinute > MAX_MINUTE) {
    return true;
  }
  return false;
}

/**
 * Validates an optional `policies.checkInSchedule` value (`null`/`undefined` = no schedule).
 */
export function validateCheckInScheduleOptional(raw: unknown): CheckInScheduleValidation {
  if (raw === null || raw === undefined) {
    return { valid: true, normalized: null };
  }
  const res = validateCheckInSchedulePolicy(raw);
  if (res.ok) {
    return { valid: true, normalized: res.value };
  }
  return { valid: false, errorKey: res.errorKey, normalized: null };
}

/**
 * Reads `policies.checkInSchedule` from a Configuration without mutating or discarding invalid drafts
 * so the editor can highlight and fix them.
 */
export function readCheckInSchedulePolicy(
  config: Pick<Configuration, 'policies'> | null | undefined,
): CheckInScheduleDraft | null {
  const raw = config?.policies?.checkInSchedule;
  if (raw == null || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const win = obj.window;
  if (win == null || typeof win !== 'object' || Array.isArray(win)) {
    return {
      window: {
        days: [],
        startMinute: DEFAULT_CHECK_IN_SCHEDULE.window.startMinute,
        endMinute: DEFAULT_CHECK_IN_SCHEDULE.window.endMinute,
      },
    };
  }
  const w = win as Record<string, unknown>;
  const days = Array.isArray(w.days)
    ? w.days.filter((d): d is number => typeof d === 'number' && Number.isInteger(d))
    : [];
  const startMinute =
    typeof w.startMinute === 'number' && Number.isInteger(w.startMinute)
      ? w.startMinute
      : DEFAULT_CHECK_IN_SCHEDULE.window.startMinute;
  const endMinute =
    typeof w.endMinute === 'number' && Number.isInteger(w.endMinute)
      ? w.endMinute
      : DEFAULT_CHECK_IN_SCHEDULE.window.endMinute;
  return { window: { days, startMinute, endMinute } };
}

/**
 * Returns a copy of `config` with `policies.checkInSchedule` updated. Passing `null` deletes the key
 * from `policies`, always preserving `policies: {}` when deleting the last key so the server clears it.
 */
export function writeCheckInSchedulePolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: CheckInScheduleDraft | null,
): T {
  const nextPolicies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next == null) {
    delete nextPolicies.checkInSchedule;
  } else {
    nextPolicies.checkInSchedule = next;
  }
  return { ...config, policies: nextPolicies };
}

/** Compares `policies.checkInSchedule` between baseline and draft for dirty detection. */
export function checkInScheduleChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  const a = validateCheckInScheduleOptional(before.policies?.checkInSchedule);
  const b = validateCheckInScheduleOptional(after.policies?.checkInSchedule);
  if (a.valid && b.valid) {
    return !deepEqual(a.normalized, b.normalized);
  }
  return !deepEqual(before.policies?.checkInSchedule ?? null, after.policies?.checkInSchedule ?? null);
}

/** Whether a window crosses midnight (e.g. 22:00–06:00). */
export function isOvernightWindow(startMinute: number, endMinute: number): boolean {
  return startMinute > endMinute;
}

/**
 * Computes percentage segments for the 24-hour visual timeline bar:
 * 1 segment for daytime (`start < end`), 2 split segments for overnight (`start > end`), or `[]` when invalid.
 */
export function scheduleTimelineSegments(startMinute: number, endMinute: number): ScheduleTimelineSegment[] {
  if (
    !Number.isInteger(startMinute) ||
    !Number.isInteger(endMinute) ||
    startMinute < MIN_MINUTE ||
    startMinute > MAX_MINUTE ||
    endMinute < MIN_MINUTE ||
    endMinute > MAX_MINUTE ||
    startMinute === endMinute
  ) {
    return [];
  }
  if (startMinute < endMinute) {
    return [
      {
        startPct: (startMinute / MINUTES_PER_DAY) * 100,
        widthPct: ((endMinute - startMinute) / MINUTES_PER_DAY) * 100,
      },
    ];
  }
  return [
    {
      startPct: (startMinute / MINUTES_PER_DAY) * 100,
      widthPct: ((MINUTES_PER_DAY - startMinute) / MINUTES_PER_DAY) * 100,
    },
    {
      startPct: 0,
      widthPct: (endMinute / MINUTES_PER_DAY) * 100,
    },
  ];
}

/** Splits a minute count into whole hours and remaining minutes for tabular duration readouts. */
export function splitDurationMinutes(totalMinutes: number): { hours: number; minutes: number } {
  const clamped = Math.max(0, Math.round(totalMinutes));
  return { hours: Math.floor(clamped / 60), minutes: clamped % 60 };
}
