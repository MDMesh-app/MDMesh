import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { Configuration } from '../api/configurations';
import {
  parseMonthDay,
  patchStaleness,
  readSystemUpdatePolicy,
  systemUpdateChanged,
  validateSystemUpdateInput,
  validateSystemUpdatePolicy,
  writeSystemUpdatePolicy,
} from './systemUpdatePolicy';

interface VectorFile {
  version: number;
  valid: Array<{ name: string; input: unknown }>;
  invalid: Array<{ name: string; input: unknown }>;
}

const VECTORS = JSON.parse(
  readFileSync(resolve(__dirname, '../../../proto/vectors/system-update-policy.json'), 'utf8'),
) as VectorFile;

describe('parseMonthDay', () => {
  it('accepts valid MM-DD calendar dates including 02-29', () => {
    expect(parseMonthDay('01-01')).toEqual({ month: 1, day: 1, dayOfYear: 1 });
    expect(parseMonthDay('02-28')).toEqual({ month: 2, day: 28, dayOfYear: 59 });
    expect(parseMonthDay('02-29')).toEqual({ month: 2, day: 29, dayOfYear: 59 });
    expect(parseMonthDay('12-31')).toEqual({ month: 12, day: 31, dayOfYear: 365 });
  });

  it('rejects malformed or impossible dates', () => {
    expect(parseMonthDay('2-1')).toBeNull();
    expect(parseMonthDay('02-30')).toBeNull();
    expect(parseMonthDay('04-31')).toBeNull();
    expect(parseMonthDay('13-01')).toBeNull();
    expect(parseMonthDay('00-10')).toBeNull();
    expect(parseMonthDay(' 11-20')).toBeNull();
    expect(parseMonthDay('11-20 ')).toBeNull();
    expect(parseMonthDay('')).toBeNull();
  });
});

describe('proto/vectors/system-update-policy.json parity', () => {
  it('accepts every valid vector and round-trips its normalized form', () => {
    expect(VECTORS.valid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.valid) {
      const res = validateSystemUpdateInput(entry.input);
      expect(res.valid, `expected valid: ${entry.name}`).toBe(true);
      expect(res.normalized, `expected normalized: ${entry.name}`).not.toBeNull();
      expect(validateSystemUpdateInput(res.normalized).valid, `round-trip: ${entry.name}`).toBe(true);
    }
  });

  it('rejects every invalid vector', () => {
    expect(VECTORS.invalid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.invalid) {
      const res = validateSystemUpdateInput(entry.input);
      expect(res.valid, `expected invalid: ${entry.name}`).toBe(false);
    }
  });
});

describe('validateSystemUpdatePolicy', () => {
  it('accepts unmanaged null/undefined and automatic/postpone policies', () => {
    expect(validateSystemUpdatePolicy(null)).toMatchObject({ valid: true, normalized: null });
    expect(validateSystemUpdatePolicy({ policy: 'automatic', freezePeriods: [] })).toMatchObject({
      valid: true,
      normalized: { policy: 'automatic' },
    });
    expect(validateSystemUpdatePolicy({ policy: 'postpone' })).toMatchObject({
      valid: true,
      normalized: { policy: 'postpone' },
    });
  });

  it('validates windowed bounds including overnight wrap and rejects equal or out-of-range times', () => {
    expect(
      validateSystemUpdatePolicy({ policy: 'windowed', windowStart: 1380, windowEnd: 120 }),
    ).toMatchObject({
      valid: true,
      normalized: { policy: 'windowed', windowStart: 1380, windowEnd: 120 },
    });
    expect(
      validateSystemUpdatePolicy({ policy: 'windowed', windowStart: 120, windowEnd: 120 }),
    ).toMatchObject({ valid: false, windowProblem: 'sameTime' });
    expect(
      validateSystemUpdatePolicy({ policy: 'windowed', windowStart: -1, windowEnd: 120 }),
    ).toMatchObject({ valid: false, windowProblem: 'invalid' });
  });

  it('enforces freeze period length <= 90 days inclusive including year-wrap', () => {
    // 01-01 to 03-31 is 90 days in a non-leap year.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [{ start: '01-01', end: '03-31' }],
      }),
    ).toMatchObject({
      valid: true,
      normalized: { policy: 'automatic', freezePeriods: [{ start: '01-01', end: '03-31' }] },
    });

    // 01-01 to 04-01 is 91 days.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [{ start: '01-01', end: '04-01' }],
      }),
    ).toMatchObject({ valid: false, periodProblems: ['tooLong'] });

    // Year-wrap: 12-01..02-28 is 90 days; 11-30..02-28 is 91 days.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [{ start: '12-01', end: '02-28' }],
      }).valid,
    ).toBe(true);
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [{ start: '11-30', end: '02-28' }],
      }),
    ).toMatchObject({ valid: false, periodProblems: ['tooLong'] });
  });

  it('enforces >= 60 days separation including across year-end and max 10 periods', () => {
    // 01-01..01-10 (end=10) and 03-12..03-20 (start=71) -> gap = 71 - 10 - 1 = 60 days.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [
          { start: '01-01', end: '01-10' },
          { start: '03-12', end: '03-20' },
        ],
      }).valid,
    ).toBe(true);

    // 59 days gap -> rejected.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [
          { start: '01-01', end: '01-10' },
          { start: '03-11', end: '03-20' },
        ],
      }),
    ).toMatchObject({ valid: false, separationProblem: true });

    // Year-end wrap gap < 60 days: 11-20..12-31 and 01-15..01-31 -> gap = 14 days.
    expect(
      validateSystemUpdatePolicy({
        policy: 'automatic',
        freezePeriods: [
          { start: '11-20', end: '12-31' },
          { start: '01-15', end: '01-31' },
        ],
      }),
    ).toMatchObject({ valid: false, separationProblem: true });

    // More than 10 periods rejected.
    const eleven = Array.from({ length: 11 }, () => ({ start: '01-01', end: '01-02' }));
    expect(
      validateSystemUpdatePolicy({ policy: 'automatic', freezePeriods: eleven }),
    ).toMatchObject({ valid: false, freezeCountExceeded: true });
  });
});

describe('read/write/diff helpers and patchStaleness', () => {
  it('treats empty freezePeriods as equivalent to omitted in dirty detection', () => {
    const a: Configuration = { name: 'A', policies: { systemUpdate: { policy: 'automatic' } } };
    const b: Configuration = { name: 'A', policies: { systemUpdate: { policy: 'automatic', freezePeriods: [] } } };
    expect(systemUpdateChanged(a, b)).toBe(false);

    const cleared = writeSystemUpdatePolicy(a, null);
    expect(readSystemUpdatePolicy(cleared)).toBeNull();
    expect(systemUpdateChanged(a, cleared)).toBe(true);
  });

  it('classifies security patch staleness thresholds accurately', () => {
    expect(patchStaleness(null)).toBeNull();
    expect(patchStaleness(undefined)).toBeNull();
    expect(patchStaleness(-1)).toBeNull();
    expect(patchStaleness(0)).toEqual({ level: 'current', tone: 'ok' });
    expect(patchStaleness(89)).toEqual({ level: 'current', tone: 'ok' });
    expect(patchStaleness(90)).toEqual({ level: 'stale', tone: 'warn' });
    expect(patchStaleness(179)).toEqual({ level: 'stale', tone: 'warn' });
    expect(patchStaleness(180)).toEqual({ level: 'overdue', tone: 'alert' });
    expect(patchStaleness(365)).toEqual({ level: 'overdue', tone: 'alert' });
  });
});
