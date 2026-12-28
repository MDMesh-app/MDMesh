import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  formatMinute,
  isValidTimeWindow,
  parseTimeValue,
  timeWindowContains,
  type DailyTimeWindow,
} from './timeWindow';

interface Vectors {
  version: number;
  valid: { name: string; input: unknown }[];
  invalid: { name: string; input: unknown }[];
  contains: {
    name: string;
    window: DailyTimeWindow;
    day: number;
    minute: number;
    expected: boolean;
  }[];
}

const VECTORS = JSON.parse(
  readFileSync(resolve(import.meta.dirname, '../../../proto/vectors/daily-time-window.json'), 'utf8'),
) as Vectors;

describe('daily time window shared vectors (proto/vectors/daily-time-window.json)', () => {
  it('uses vector version 1 with non-empty sections', () => {
    expect(VECTORS.version).toBe(1);
    expect(VECTORS.valid.length).toBeGreaterThan(0);
    expect(VECTORS.invalid.length).toBeGreaterThan(0);
    expect(VECTORS.contains.length).toBeGreaterThan(0);
  });

  it.each(VECTORS.valid.map((v) => [v.name, v.input] as const))('valid: %s', (_, input) => {
    expect(isValidTimeWindow(input)).toBe(true);
  });

  it.each(VECTORS.invalid.map((v) => [v.name, v.input] as const))('invalid: %s', (_, input) => {
    expect(isValidTimeWindow(input)).toBe(false);
  });

  it.each(VECTORS.contains.map((c) => [c.name, c] as const))('contains: %s', (_, c) => {
    expect(timeWindowContains(c.window, c.day, c.minute)).toBe(c.expected);
  });
});

describe('formatMinute and parseTimeValue', () => {
  it('formats boundary and standard minutes as HH:MM', () => {
    expect(formatMinute(0)).toBe('00:00');
    expect(formatMinute(5)).toBe('00:05');
    expect(formatMinute(480)).toBe('08:00');
    expect(formatMinute(1320)).toBe('22:00');
    expect(formatMinute(1439)).toBe('23:59');
  });

  it('returns empty string for out-of-range or non-integer minutes', () => {
    expect(formatMinute(-1)).toBe('');
    expect(formatMinute(1440)).toBe('');
    expect(formatMinute(12.5)).toBe('');
    expect(formatMinute(Number.NaN)).toBe('');
  });

  it('parses valid HH:MM values and rejects malformed or out-of-range strings', () => {
    expect(parseTimeValue('00:00')).toBe(0);
    expect(parseTimeValue('08:30')).toBe(510);
    expect(parseTimeValue('22:00')).toBe(1320);
    expect(parseTimeValue('23:59')).toBe(1439);
    expect(parseTimeValue(' 09:05 ')).toBe(545);

    expect(parseTimeValue('24:00')).toBeNull();
    expect(parseTimeValue('12:60')).toBeNull();
    expect(parseTimeValue('9:00')).toBeNull();
    expect(parseTimeValue('')).toBeNull();
    expect(parseTimeValue('ab:cd')).toBeNull();
  });
});
