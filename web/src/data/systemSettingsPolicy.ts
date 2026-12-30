// Client-side validation, normalization, and dirty-checking helpers for device system & display
// settings (`configurations.policies["system"]`). Mirrors server SystemPolicies.java and Android
// SystemSettingsControl.kt.
import type { Configuration } from '../api/configurations';
import { deepEqual } from './configFields';

export const SYSTEM_SETTINGS_POLICY_KEY = 'system';
export const MIN_SCREEN_TIMEOUT_SECONDS = 15;
export const MAX_SCREEN_TIMEOUT_SECONDS = 3600;
export const MIN_BRIGHTNESS_PERCENT = 0;
export const MAX_BRIGHTNESS_PERCENT = 100;

export interface SystemSettingsPolicyConfig {
  /** Screen off timeout in seconds (15..3600, Android 9+). */
  screenTimeout?: number;
  /** IANA timezone ID (e.g. UTC, America/New_York; Android 9+). */
  timeZone?: string;
  /** Automatic network date & time (Android 7.0+). */
  autoTime?: boolean;
  /** Adaptive/automatic screen brightness (Android 9+). */
  autoBrightness?: boolean;
  /** Manual screen brightness percentage (0..100, Android 9+). */
  brightness?: number;
  /** Keep screen awake while plugged in (AC|USB|WIRELESS, Android 7.0+). */
  keepScreenOn?: boolean;
}

export interface SystemSettingsProblems {
  screenTimeout?: boolean;
  timeZone?: boolean;
  autoTime?: boolean;
  autoBrightness?: boolean;
  brightness?: boolean;
  keepScreenOn?: boolean;
}

export interface SystemSettingsValidation {
  valid: boolean;
  problems: SystemSettingsProblems;
  /** Normalized object ready to save, or null when empty / unmanaged / invalid. */
  normalized: SystemSettingsPolicyConfig | null;
}

const IANA_ZONE_SYNTAX = /^[A-Za-z0-9_+.-]+(?:\/[A-Za-z0-9_+.-]+)*$/;
const FALLBACK_ZONES = [
  'UTC',
  'America/New_York',
  'America/Chicago',
  'America/Denver',
  'America/Los_Angeles',
  'Europe/London',
  'Europe/Berlin',
  'Europe/Paris',
  'Asia/Tokyo',
  'Asia/Singapore',
  'Australia/Sydney',
];

let cachedZones: readonly string[] | null = null;
let cachedZoneSet: ReadonlySet<string> | null = null;

/** Sorted list of IANA timezone IDs supported by this browser/runtime, always including UTC. */
export function supportedTimeZones(): readonly string[] {
  if (cachedZones) return cachedZones;
  try {
    const intl = Intl as unknown as { supportedValuesOf?: (key: string) => string[] };
    const values = typeof intl.supportedValuesOf === 'function' ? intl.supportedValuesOf('timeZone') : FALLBACK_ZONES;
    const set = new Set<string>(values);
    set.add('UTC');
    cachedZones = Array.from(set).sort((a, b) => a.localeCompare(b));
  } catch {
    cachedZones = [...FALLBACK_ZONES];
  }
  return cachedZones;
}

function supportedTimeZoneSet(): ReadonlySet<string> {
  if (!cachedZoneSet) {
    cachedZoneSet = new Set(supportedTimeZones());
  }
  return cachedZoneSet;
}

/** Validates a case-sensitive IANA timezone ID without leading/trailing whitespace. */
export function isValidTimeZone(raw: unknown): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || !IANA_ZONE_SYNTAX.test(raw)) return false;
  if (raw === 'UTC' || raw === 'Etc/UTC' || raw === 'GMT') return true;
  if (supportedTimeZoneSet().has(raw)) return true;
  try {
    const resolved = new Intl.DateTimeFormat('en-US', { timeZone: raw }).resolvedOptions().timeZone;
    return resolved === raw;
  } catch {
    return false;
  }
}

const ALLOWED_KEYS: ReadonlySet<string> = new Set([
  'screenTimeout',
  'timeZone',
  'autoTime',
  'autoBrightness',
  'brightness',
  'keepScreenOn',
]);

function isIntInRange(value: unknown, min: number, max: number): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max;
}

/**
 * Validates and canonicalizes a `policies.system` draft.
 * `null`, `undefined`, or an empty object `{}` is valid and normalizes to `null` (omitted) so zero revision drift.
 */
export function validateSystemSettingsPolicy(
  value: SystemSettingsPolicyConfig | null | undefined,
): SystemSettingsValidation {
  if (value == null) {
    return { valid: true, problems: {}, normalized: null };
  }
  const problems: SystemSettingsProblems = {};
  const normalized: SystemSettingsPolicyConfig = {};

  if (value.screenTimeout !== undefined && value.screenTimeout !== null) {
    if (isIntInRange(value.screenTimeout, MIN_SCREEN_TIMEOUT_SECONDS, MAX_SCREEN_TIMEOUT_SECONDS)) {
      normalized.screenTimeout = value.screenTimeout;
    } else {
      problems.screenTimeout = true;
    }
  }
  if (value.timeZone !== undefined && value.timeZone !== null) {
    if (isValidTimeZone(value.timeZone)) {
      normalized.timeZone = value.timeZone;
    } else {
      problems.timeZone = true;
    }
  }
  if (value.autoTime !== undefined && value.autoTime !== null) {
    if (typeof value.autoTime === 'boolean') {
      normalized.autoTime = value.autoTime;
    } else {
      problems.autoTime = true;
    }
  }
  if (value.autoBrightness !== undefined && value.autoBrightness !== null) {
    if (typeof value.autoBrightness === 'boolean') {
      normalized.autoBrightness = value.autoBrightness;
    } else {
      problems.autoBrightness = true;
    }
  }
  if (value.brightness !== undefined && value.brightness !== null) {
    if (isIntInRange(value.brightness, MIN_BRIGHTNESS_PERCENT, MAX_BRIGHTNESS_PERCENT)) {
      normalized.brightness = value.brightness;
    } else {
      problems.brightness = true;
    }
  }
  if (value.keepScreenOn !== undefined && value.keepScreenOn !== null) {
    if (typeof value.keepScreenOn === 'boolean') {
      normalized.keepScreenOn = value.keepScreenOn;
    } else {
      problems.keepScreenOn = true;
    }
  }

  const valid = Object.keys(problems).length === 0;
  if (!valid) {
    return { valid: false, problems, normalized: null };
  }
  return {
    valid: true,
    problems,
    normalized: Object.keys(normalized).length > 0 ? normalized : null,
  };
}

/**
 * Counts how many `policies.system` rules are currently valid and enforced in each band (`dateTime`, `display`).
 * Invalid values (out-of-range timeout/brightness, invalid timezone, non-integer/NaN) are excluded.
 */
export function countActiveSystemSettings(
  value: SystemSettingsPolicyConfig | null | undefined,
): { dateTime: number; display: number } {
  if (value == null) return { dateTime: 0, display: 0 };
  const { problems } = validateSystemSettingsPolicy(value);
  const dateTime =
    (typeof value.autoTime === 'boolean' && !problems.autoTime ? 1 : 0) +
    (value.timeZone !== undefined && value.timeZone !== null && !problems.timeZone ? 1 : 0);
  const display =
    (value.screenTimeout !== undefined && value.screenTimeout !== null && !problems.screenTimeout ? 1 : 0) +
    (typeof value.keepScreenOn === 'boolean' && !problems.keepScreenOn ? 1 : 0) +
    (typeof value.autoBrightness === 'boolean' && !problems.autoBrightness ? 1 : 0) +
    (value.brightness !== undefined && value.brightness !== null && !problems.brightness ? 1 : 0);
  return { dateTime, display };
}

/**
 * Strict wire-shape validator for raw untrusted JSON (`proto/vectors/system-settings.json`).
 * Rejects non-objects, arrays, and unknown sub-keys in addition to sub-key type/range checks.
 */
export function validateSystemSettingsInput(raw: unknown): SystemSettingsValidation {
  if (raw == null || typeof raw !== 'object' || Array.isArray(raw)) {
    return { valid: false, problems: {}, normalized: null };
  }
  for (const key of Object.keys(raw as Record<string, unknown>)) {
    if (!ALLOWED_KEYS.has(key)) {
      return { valid: false, problems: {}, normalized: null };
    }
  }
  return validateSystemSettingsPolicy(raw as SystemSettingsPolicyConfig);
}

/** Reads `config.policies.system`, returning null when absent or not a plain object. */
export function readSystemSettingsPolicy(
  config: Pick<Configuration, 'policies'>,
): SystemSettingsPolicyConfig | null {
  const raw = config.policies?.[SYSTEM_SETTINGS_POLICY_KEY];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as SystemSettingsPolicyConfig;
  return Object.keys(obj).length > 0 ? obj : null;
}

/** Writes or removes `policies.system` on a cloned configuration. Empty objects are removed cleanly. */
export function writeSystemSettingsPolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: SystemSettingsPolicyConfig | null,
): T {
  const policies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next == null || Object.keys(next).length === 0) {
    delete policies[SYSTEM_SETTINGS_POLICY_KEY];
  } else {
    policies[SYSTEM_SETTINGS_POLICY_KEY] = next;
  }
  return { ...config, policies };
}

function canonicalForDiff(value: SystemSettingsPolicyConfig | null): unknown {
  if (value == null) return null;
  const validated = validateSystemSettingsPolicy(value);
  return validated.valid ? validated.normalized : value;
}

/** True when `policies.system` differs meaningfully between `before` and `after` (empty `{}` == omitted). */
export function systemSettingsChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  return !deepEqual(
    canonicalForDiff(readSystemSettingsPolicy(before)),
    canonicalForDiff(readSystemSettingsPolicy(after)),
  );
}
