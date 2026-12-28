// Client-side validation, normalization, and patch-staleness helpers for Android OS system update policies
// (`configurations.policies["systemUpdate"]`). Mirrors proto/vectors/system-update-policy.json, server
// UpdatePolicies.java, and Android SystemUpdateValidator.kt.
import type {
  Configuration,
  CorePoliciesMap,
  SystemUpdateFreezePeriod,
  SystemUpdatePolicyConfig,
  SystemUpdatePolicyMode,
} from '../api/configurations';
import { deepEqual } from './configFields';
import { MAX_MINUTE, MIN_MINUTE } from './timeWindow';

export const SYSTEM_UPDATE_POLICY_KEY = 'systemUpdate';
export const DEFAULT_UPDATE_WINDOW_START = 120; // 02:00
export const DEFAULT_UPDATE_WINDOW_END = 300; // 05:00
export const MAX_FREEZE_PERIODS = 10;
export const MAX_FREEZE_DAYS = 90;
export const MIN_FREEZE_SEPARATION_DAYS = 60;

const VALID_MODES: ReadonlySet<string> = new Set<SystemUpdatePolicyMode>(['automatic', 'windowed', 'postpone']);
const ALLOWED_TOP_KEYS: ReadonlySet<string> = new Set(['policy', 'windowStart', 'windowEnd', 'freezePeriods']);
const ALLOWED_FREEZE_KEYS: ReadonlySet<string> = new Set(['start', 'end']);
const MONTH_DAY_RE = /^(\d{2})-(\d{2})$/;
// Days per month in a leap year (for calendar validation: 02-29 is valid, 02-30 and 04-31 are not).
const LEAP_MONTH_DAYS = [0, 31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
// Cumulative days before each 1-indexed month in a non-leap year (2001), matching AOSP FreezePeriod.
const NON_LEAP_CUMULATIVE = [0, 0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334];
const DAYS_IN_YEAR = 365;

export interface ParsedMonthDay {
  month: number;
  day: number;
  /** 1..365 day-of-year in a non-leap year (02-29 maps to day 59 = 02-28, matching Android FreezePeriod). */
  dayOfYear: number;
}

/** Parses strict MM-DD (no surrounding whitespace, including 02-29); returns null on malformed or impossible dates. */
export function parseMonthDay(raw: unknown): ParsedMonthDay | null {
  if (typeof raw !== 'string') return null;
  const match = MONTH_DAY_RE.exec(raw);
  if (!match) return null;
  const month = Number(match[1]);
  const day = Number(match[2]);
  if (month < 1 || month > 12) return null;
  if (day < 1 || day > LEAP_MONTH_DAYS[month]) return null;
  const nonLeapDay = month === 2 && day === 29 ? 28 : day;
  return {
    month,
    day,
    dayOfYear: NON_LEAP_CUMULATIVE[month] + nonLeapDay,
  };
}

function isAfterMonthDay(a: ParsedMonthDay, b: ParsedMonthDay): boolean {
  return a.month > b.month || (a.month === b.month && a.day > b.day);
}

function formatMonthDay(md: ParsedMonthDay): string {
  return `${String(md.month).padStart(2, '0')}-${String(md.day).padStart(2, '0')}`;
}

export type FreezePeriodProblem = 'invalid' | 'tooLong';

export interface SystemUpdateValidation {
  valid: boolean;
  policyInvalid?: boolean;
  windowProblem?: 'sameTime' | 'invalid' | 'forbidden';
  freezeInvalid?: boolean;
  freezeCountExceeded?: boolean;
  periodProblems: Array<FreezePeriodProblem | null>;
  separationProblem?: boolean;
  /** Normalized payload ready to send to the server, or null when unmanaged / invalid. */
  normalized: SystemUpdatePolicyConfig | null;
}

interface ParsedFreeze {
  startDay: number;
  endDay: number;
  wraps: boolean;
}

function isPlainObject(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

function isIntMinute(v: unknown): v is number {
  return typeof v === 'number' && Number.isInteger(v) && v >= MIN_MINUTE && v <= MAX_MINUTE;
}

function hasSeparationViolation(periods: ParsedFreeze[]): boolean {
  if (periods.length <= 1) return false;
  let wrapping: ParsedFreeze | null = null;
  const normal: ParsedFreeze[] = [];
  for (const p of periods) {
    if (p.wraps) {
      if (wrapping != null) return true;
      wrapping = p;
    } else {
      normal.push(p);
    }
  }
  normal.sort((a, b) => a.startDay - b.startDay || a.endDay - b.endDay);
  for (let i = 0; i < normal.length - 1; i++) {
    const gap = normal[i + 1].startDay - normal[i].endDay - 1;
    if (gap < MIN_FREEZE_SEPARATION_DAYS) return true;
  }
  const first = normal[0];
  const last = normal[normal.length - 1];
  if (wrapping != null) {
    const afterWrap = first.startDay - wrapping.endDay - 1;
    const beforeWrap = wrapping.startDay - last.endDay - 1;
    return afterWrap < MIN_FREEZE_SEPARATION_DAYS || beforeWrap < MIN_FREEZE_SEPARATION_DAYS;
  }
  const wrapGap = DAYS_IN_YEAR - last.endDay + (first.startDay - 1);
  return wrapGap < MIN_FREEZE_SEPARATION_DAYS;
}

/**
 * Strictly validates an untrusted JSON value against the `policies.systemUpdate` schema
 * (`proto/vectors/system-update-policy.json`). Unlike [validateSystemUpdatePolicy], `null` is rejected.
 */
export function validateSystemUpdateInput(raw: unknown): SystemUpdateValidation {
  if (!isPlainObject(raw)) {
    return { valid: false, policyInvalid: true, periodProblems: [], normalized: null };
  }
  for (const key of Object.keys(raw)) {
    if (!ALLOWED_TOP_KEYS.has(key)) {
      return { valid: false, policyInvalid: true, periodProblems: [], normalized: null };
    }
  }
  if (typeof raw.policy !== 'string' || !VALID_MODES.has(raw.policy)) {
    return { valid: false, policyInvalid: true, periodProblems: [], normalized: null };
  }
  const policy = raw.policy as SystemUpdatePolicyMode;

  let windowProblem: 'sameTime' | 'invalid' | 'forbidden' | undefined;
  let windowStart: number | undefined;
  let windowEnd: number | undefined;
  const hasStart = raw.windowStart !== undefined && raw.windowStart !== null;
  const hasEnd = raw.windowEnd !== undefined && raw.windowEnd !== null;
  if (policy === 'windowed') {
    if (!isIntMinute(raw.windowStart) || !isIntMinute(raw.windowEnd)) {
      windowProblem = 'invalid';
    } else if (raw.windowStart === raw.windowEnd) {
      windowProblem = 'sameTime';
    } else {
      windowStart = raw.windowStart;
      windowEnd = raw.windowEnd;
    }
  } else if (hasStart || hasEnd) {
    windowProblem = 'forbidden';
  }

  let freezeInvalid = false;
  let rawPeriods: unknown[] = [];
  if (raw.freezePeriods !== undefined && raw.freezePeriods !== null) {
    if (!Array.isArray(raw.freezePeriods)) {
      freezeInvalid = true;
    } else {
      rawPeriods = raw.freezePeriods;
    }
  }

  const freezeCountExceeded = !freezeInvalid && rawPeriods.length > MAX_FREEZE_PERIODS;
  const periodProblems: Array<FreezePeriodProblem | null> = [];
  const parsed: ParsedFreeze[] = [];
  const normalizedPeriods: SystemUpdateFreezePeriod[] = [];

  for (const item of rawPeriods) {
    if (!isPlainObject(item) || Object.keys(item).some((k) => !ALLOWED_FREEZE_KEYS.has(k))) {
      periodProblems.push('invalid');
      continue;
    }
    const startMd = parseMonthDay(item.start);
    const endMd = parseMonthDay(item.end);
    if (!startMd || !endMd) {
      periodProblems.push('invalid');
      continue;
    }
    const wraps = isAfterMonthDay(startMd, endMd);
    const length = wraps
      ? DAYS_IN_YEAR - startMd.dayOfYear + 1 + endMd.dayOfYear
      : endMd.dayOfYear - startMd.dayOfYear + 1;
    if (length > MAX_FREEZE_DAYS) {
      periodProblems.push('tooLong');
      continue;
    }
    periodProblems.push(null);
    parsed.push({ startDay: startMd.dayOfYear, endDay: endMd.dayOfYear, wraps });
    normalizedPeriods.push({ start: formatMonthDay(startMd), end: formatMonthDay(endMd) });
  }

  const hasPeriodProblem = periodProblems.some((p) => p !== null);
  const separationProblem =
    !freezeInvalid && !hasPeriodProblem && !freezeCountExceeded && hasSeparationViolation(parsed);

  const valid =
    !windowProblem && !freezeInvalid && !freezeCountExceeded && !hasPeriodProblem && !separationProblem;
  if (!valid) {
    return {
      valid: false,
      windowProblem,
      freezeInvalid: freezeInvalid || undefined,
      freezeCountExceeded: freezeCountExceeded || undefined,
      periodProblems,
      separationProblem: separationProblem || undefined,
      normalized: null,
    };
  }

  const normalized: SystemUpdatePolicyConfig = { policy };
  if (policy === 'windowed' && windowStart != null && windowEnd != null) {
    normalized.windowStart = windowStart;
    normalized.windowEnd = windowEnd;
  }
  if (normalizedPeriods.length > 0) {
    normalized.freezePeriods = normalizedPeriods;
  }
  return { valid: true, periodProblems, normalized };
}

/** Validates and canonicalizes a `policies.systemUpdate` draft. `null` / `undefined` means unmanaged (valid). */
export function validateSystemUpdatePolicy(value: SystemUpdatePolicyConfig | null | undefined): SystemUpdateValidation {
  if (value == null) {
    return { valid: true, periodProblems: [], normalized: null };
  }
  return validateSystemUpdateInput(value);
}

/** Reads `config.policies.systemUpdate`, returning null when absent or not a plain object. */
export function readSystemUpdatePolicy(config: Pick<Configuration, 'policies'>): SystemUpdatePolicyConfig | null {
  const raw = config.policies?.[SYSTEM_UPDATE_POLICY_KEY];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  return raw as SystemUpdatePolicyConfig;
}

/** Writes or removes `policies.systemUpdate` on a cloned configuration. */
export function writeSystemUpdatePolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: SystemUpdatePolicyConfig | null,
): T {
  const policies: CorePoliciesMap = { ...(config.policies ?? {}) };
  if (next == null) {
    delete policies[SYSTEM_UPDATE_POLICY_KEY];
  } else {
    policies[SYSTEM_UPDATE_POLICY_KEY] = next;
  }
  return { ...config, policies };
}

/** Canonical value used for editor dirty detection (empty freezePeriods == omitted). */
function canonicalForDiff(value: SystemUpdatePolicyConfig | null): unknown {
  if (value == null) return null;
  const validated = validateSystemUpdatePolicy(value);
  return validated.valid ? validated.normalized : value;
}

export function systemUpdateChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  return !deepEqual(
    canonicalForDiff(readSystemUpdatePolicy(before)),
    canonicalForDiff(readSystemUpdatePolicy(after)),
  );
}

export type PatchStalenessLevel = 'current' | 'stale' | 'overdue';

export interface PatchStaleness {
  level: PatchStalenessLevel;
  tone: 'ok' | 'warn' | 'alert';
}

/** Classifies Android security patch age in days: < 90d Current, 90..179d Stale, >= 180d Overdue. */
export function patchStaleness(days: number | null | undefined): PatchStaleness | null {
  if (typeof days !== 'number' || !Number.isFinite(days) || days < 0) return null;
  if (days < 90) return { level: 'current', tone: 'ok' };
  if (days < 180) return { level: 'stale', tone: 'warn' };
  return { level: 'overdue', tone: 'alert' };
}
