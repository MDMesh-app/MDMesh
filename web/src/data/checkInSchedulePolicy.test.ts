import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  CHECK_IN_SCHEDULE_ERRORS,
  checkInScheduleChanged,
  isOvernightWindow,
  isValidCheckInSchedulePolicy,
  readCheckInSchedulePolicy,
  scheduleTimelineSegments,
  splitDurationMinutes,
  validateCheckInScheduleOptional,
  validateCheckInSchedulePolicy,
  writeCheckInSchedulePolicy,
  type CheckInSchedulePolicy,
} from './checkInSchedulePolicy';

interface Vectors {
  version: number;
  valid: { name: string; input: unknown; expected: CheckInSchedulePolicy }[];
  invalid: { name: string; input: unknown }[];
}

const VECTORS = JSON.parse(
  readFileSync(resolve(import.meta.dirname, '../../../proto/vectors/checkin-schedule.json'), 'utf8'),
) as Vectors;

describe('checkInSchedule shared vectors (proto/vectors/checkin-schedule.json)', () => {
  it('uses vector version 1 with non-empty valid and invalid sets', () => {
    expect(VECTORS.version).toBe(1);
    expect(VECTORS.valid.length).toBeGreaterThan(0);
    expect(VECTORS.invalid.length).toBeGreaterThan(0);
  });

  it.each(VECTORS.valid.map((v) => [v.name, v.input, v.expected] as const))(
    'valid: %s',
    (_, input, expected) => {
      const result = validateCheckInSchedulePolicy(input);
      expect(result).toEqual({ ok: true, value: expected });
      expect(isValidCheckInSchedulePolicy(input)).toBe(true);
      if (result.ok) {
        expect(validateCheckInSchedulePolicy(result.value)).toEqual({ ok: true, value: expected });
      }
    },
  );

  it.each(VECTORS.invalid.map((v) => [v.name, v.input] as const))('invalid: %s', (_, input) => {
    const result = validateCheckInSchedulePolicy(input);
    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errorKey.startsWith('error.policies.checkInSchedule.')).toBe(true);
    }
    expect(isValidCheckInSchedulePolicy(input)).toBe(false);
  });

  it('returns specific error keys for wrapper failure classes', () => {
    expect(validateCheckInSchedulePolicy({})).toEqual({
      ok: false,
      errorKey: CHECK_IN_SCHEDULE_ERRORS.windowRequired,
    });
    expect(validateCheckInSchedulePolicy({ window: null })).toEqual({
      ok: false,
      errorKey: CHECK_IN_SCHEDULE_ERRORS.windowRequired,
    });
    expect(
      validateCheckInSchedulePolicy({
        window: { days: [1], startMinute: 420, endMinute: 480 },
        intervalMin: 15,
      }),
    ).toEqual({ ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.invalid });
    expect(validateCheckInSchedulePolicy({ window: { startMinute: 420, endMinute: 480 } })).toEqual({
      ok: false,
      errorKey: CHECK_IN_SCHEDULE_ERRORS.daysRequired,
    });
    expect(
      validateCheckInSchedulePolicy({ window: { days: [], startMinute: 420, endMinute: 480 } }),
    ).toEqual({ ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.daysRequired });
    expect(
      validateCheckInSchedulePolicy({ window: { days: [1], startMinute: 420, endMinute: 479 } }),
    ).toEqual({ ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.durationInvalid });
    expect(
      validateCheckInSchedulePolicy({ window: { days: [1], startMinute: 0, endMinute: 1381 } }),
    ).toEqual({ ok: false, errorKey: CHECK_IN_SCHEDULE_ERRORS.durationInvalid });
  });
});

describe('checkInSchedulePolicy editor helpers', () => {
  it('sends policies: {} when clearing checkInSchedule removes the last policy key (M3)', () => {
    const onlySchedule = {
      policies: { checkInSchedule: { window: { days: [1, 2, 3, 4, 5], startMinute: 435, endMinute: 945 } } },
    };
    const cleared = writeCheckInSchedulePolicy(onlySchedule, null);
    expect(cleared.policies).toEqual({});
    expect('policies' in cleared).toBe(true);

    // Sibling keys are preserved when present
    const withSibling = {
      policies: {
        privateDns: { mode: 'opportunistic' },
        checkInSchedule: { window: { days: [1, 2, 3, 4, 5], startMinute: 435, endMinute: 945 } },
      },
    };
    expect(writeCheckInSchedulePolicy(withSibling, null).policies).toEqual({
      privateDns: { mode: 'opportunistic' },
    });
  });

  it('computes 1 timeline segment for daytime and 2 split segments for overnight windows', () => {
    expect(isOvernightWindow(7 * 60 + 15, 15 * 60 + 45)).toBe(false);
    const day = scheduleTimelineSegments(7 * 60 + 15, 15 * 60 + 45);
    expect(day).toHaveLength(1);
    expect(day[0].startPct).toBeCloseTo(((7 * 60 + 15) / 1440) * 100, 4);
    expect(day[0].widthPct).toBeCloseTo((510 / 1440) * 100, 4);

    expect(isOvernightWindow(22 * 60, 6 * 60)).toBe(true);
    const overnight = scheduleTimelineSegments(22 * 60, 6 * 60);
    expect(overnight).toHaveLength(2);
    expect(overnight[0].startPct).toBeCloseTo((1320 / 1440) * 100, 4);
    expect(overnight[0].widthPct).toBeCloseTo((120 / 1440) * 100, 4);
    expect(overnight[1].startPct).toBe(0);
    expect(overnight[1].widthPct).toBeCloseTo((360 / 1440) * 100, 4);

    expect(scheduleTimelineSegments(420, 420)).toEqual([]);
    expect(splitDurationMinutes(510)).toEqual({ hours: 8, minutes: 30 });
  });

  it('reads drafts without dropping invalid state and compares canonical equality for dirty tracking', () => {
    const invalidDraft = { policies: { checkInSchedule: { window: { days: [], startMinute: 420, endMinute: 960 } } } };
    expect(readCheckInSchedulePolicy(invalidDraft)).toEqual({
      window: { days: [], startMinute: 420, endMinute: 960 },
    });
    expect(validateCheckInScheduleOptional(invalidDraft.policies.checkInSchedule)).toEqual({
      valid: false,
      errorKey: CHECK_IN_SCHEDULE_ERRORS.daysRequired,
      normalized: null,
    });
    expect(validateCheckInScheduleOptional(null)).toEqual({ valid: true, normalized: null });

    // Unsorted vs sorted identical days are not dirty
    const a = { policies: { checkInSchedule: { window: { days: [5, 1, 3], startMinute: 420, endMinute: 960 } } } };
    const b = { policies: { checkInSchedule: { window: { days: [1, 3, 5], startMinute: 420, endMinute: 960 } } } };
    expect(checkInScheduleChanged(a, b)).toBe(false);
    expect(
      checkInScheduleChanged(a, {
        policies: { checkInSchedule: { window: { days: [1, 3, 5], startMinute: 420, endMinute: 900 } } },
      }),
    ).toBe(true);
  });
});
