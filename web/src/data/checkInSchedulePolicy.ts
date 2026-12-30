// Connectivity schedule wrapper validator and canonicalizer shared with server
// (ConnectivitySchedulePolicies.java) and Android agent (CheckInScheduleValidator.kt),
// pinned by proto/vectors/checkin-schedule.json.
//
// Enforces wrapper-only rules without tightening the shared DailyTimeWindow primitive in timeWindow.ts.

import { isValidTimeWindow, type DailyTimeWindow } from './timeWindow';

export interface CheckInScheduleWindow extends DailyTimeWindow {
  days: number[];
}

export interface CheckInSchedulePolicy {
  window: CheckInScheduleWindow;
}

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
