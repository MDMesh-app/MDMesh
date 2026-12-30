import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  countActiveSystemSettings,
  isValidTimeZone,
  readSystemSettingsPolicy,
  supportedTimeZones,
  systemSettingsChanged,
  validateSystemSettingsInput,
  validateSystemSettingsPolicy,
  writeSystemSettingsPolicy,
} from './systemSettingsPolicy';

interface VectorFile {
  version: number;
  valid: Array<{ name: string; input: unknown; empty?: boolean }>;
  invalid: Array<{ name: string; input: unknown; errorKey: string }>;
}

const VECTORS = JSON.parse(
  readFileSync(resolve(__dirname, '../../../proto/vectors/system-settings.json'), 'utf8'),
) as VectorFile;

describe('systemSettingsPolicy', () => {
  it('lists supported IANA time zones including UTC', () => {
    const zones = supportedTimeZones();
    expect(zones.length).toBeGreaterThan(10);
    expect(zones).toContain('UTC');
  });

  it('validates IANA time zone IDs strictly and case-sensitively', () => {
    expect(isValidTimeZone('UTC')).toBe(true);
    expect(isValidTimeZone('America/New_York')).toBe(true);
    expect(isValidTimeZone('Europe/Berlin')).toBe(true);
    expect(isValidTimeZone('')).toBe(false);
    expect(isValidTimeZone(' UTC ')).toBe(false);
    expect(isValidTimeZone('utc')).toBe(false);
    expect(isValidTimeZone('america/new_york')).toBe(false);
    expect(isValidTimeZone('Not/A_Zone')).toBe(false);
  });

  it('matches proto/vectors/system-settings.json parity across valid and invalid vectors', () => {
    expect(VECTORS.valid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.valid) {
      const res = validateSystemSettingsInput(entry.input);
      expect(res.valid, `expected valid: ${entry.name}`).toBe(true);
      if (entry.empty) {
        expect(res.normalized, `expected null normalized: ${entry.name}`).toBeNull();
      } else {
        expect(res.normalized, `expected non-null normalized: ${entry.name}`).not.toBeNull();
        expect(validateSystemSettingsInput(res.normalized).valid, `round-trip: ${entry.name}`).toBe(true);
      }
    }

    expect(VECTORS.invalid.length).toBeGreaterThan(0);
    for (const entry of VECTORS.invalid) {
      const res = validateSystemSettingsInput(entry.input);
      expect(res.valid, `expected invalid: ${entry.name}`).toBe(false);
    }
  });

  it('normalizes null and empty objects to null for zero revision drift', () => {
    expect(validateSystemSettingsPolicy(null)).toEqual({ valid: true, problems: {}, normalized: null });
    expect(validateSystemSettingsPolicy({})).toEqual({ valid: true, problems: {}, normalized: null });
    expect(
      validateSystemSettingsPolicy({
        screenTimeout: undefined,
        timeZone: undefined,
      }),
    ).toEqual({ valid: true, problems: {}, normalized: null });
  });

  it('validates valid sub-keys and rejects out-of-range or invalid values', () => {
    const ok = validateSystemSettingsPolicy({
      screenTimeout: 120,
      timeZone: 'UTC',
      autoTime: true,
      autoBrightness: false,
      brightness: 75,
      keepScreenOn: true,
    });
    expect(ok.valid).toBe(true);
    expect(ok.normalized).toEqual({
      screenTimeout: 120,
      timeZone: 'UTC',
      autoTime: true,
      autoBrightness: false,
      brightness: 75,
      keepScreenOn: true,
    });

    const bad = validateSystemSettingsPolicy({
      screenTimeout: 10,
      timeZone: 'Invalid/Zone',
      brightness: 105,
    });
    expect(bad.valid).toBe(false);
    expect(bad.problems.screenTimeout).toBe(true);
    expect(bad.problems.timeZone).toBe(true);
    expect(bad.problems.brightness).toBe(true);
    expect(bad.normalized).toBeNull();
  });

  it('reads, writes, deletes empty objects, and detects changes cleanly', () => {
    const base = { policies: {} as Record<string, unknown> };
    expect(readSystemSettingsPolicy(base)).toBeNull();

    const updated = writeSystemSettingsPolicy(base, { screenTimeout: 60, keepScreenOn: true });
    expect(readSystemSettingsPolicy(updated)).toEqual({ screenTimeout: 60, keepScreenOn: true });
    expect(systemSettingsChanged(base, updated)).toBe(true);

    const cleared = writeSystemSettingsPolicy(updated, {});
    expect(cleared.policies).toEqual({});
    expect(readSystemSettingsPolicy(cleared)).toBeNull();
    expect(systemSettingsChanged(base, cleared)).toBe(false);
  });

  it('counts only validated system settings in each band', () => {
    expect(countActiveSystemSettings(null)).toEqual({ dateTime: 0, display: 0 });
    expect(
      countActiveSystemSettings({
        timeZone: 'Invalid/Zone',
        screenTimeout: 5,
        brightness: 150,
      }),
    ).toEqual({ dateTime: 0, display: 0 });
    expect(
      countActiveSystemSettings({
        screenTimeout: Number.NaN,
        brightness: Number.NaN,
      }),
    ).toEqual({ dateTime: 0, display: 0 });
    expect(
      countActiveSystemSettings({
        autoTime: true,
        timeZone: 'UTC',
        screenTimeout: 60,
        keepScreenOn: true,
        autoBrightness: false,
        brightness: 80,
      }),
    ).toEqual({ dateTime: 2, display: 4 });
    expect(
      countActiveSystemSettings({
        autoTime: true,
        timeZone: 'Invalid/Zone',
        screenTimeout: 5,
        brightness: 50,
      }),
    ).toEqual({ dateTime: 1, display: 1 });
  });
});
