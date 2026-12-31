import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  CHECK_IN_SCHEDULE_ERRORS,
  isValidCheckInSchedulePolicy,
  validateCheckInSchedulePolicy,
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
