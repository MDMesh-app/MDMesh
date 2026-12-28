import { describe, expect, it } from 'vitest';
import {
  isValidTimeZone,
  readSystemSettingsPolicy,
  supportedTimeZones,
  systemSettingsChanged,
  validateSystemSettingsPolicy,
  writeSystemSettingsPolicy,
} from './systemSettingsPolicy';

describe('systemSettingsPolicy', () => {
  it('lists supported IANA time zones including UTC', () => {
    const zones = supportedTimeZones();
    expect(zones.length).toBeGreaterThan(10);
    expect(zones).toContain('UTC');
  });

  it('validates IANA time zone IDs strictly', () => {
    expect(isValidTimeZone('UTC')).toBe(true);
    expect(isValidTimeZone('America/New_York')).toBe(true);
    expect(isValidTimeZone('Europe/Berlin')).toBe(true);
    expect(isValidTimeZone('')).toBe(false);
    expect(isValidTimeZone(' UTC ')).toBe(false);
    expect(isValidTimeZone('Not/A_Zone')).toBe(false);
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
});
