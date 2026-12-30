// Validation, canonicalization, and conflict checks for `policies.passwordPolicy` (#153).
// Mirrors common/src/main/java/com/hmdm/policy/PasswordPolicies.java so the console
// catches invalid values and keyguard conflicts before saving.
import type { Configuration } from '../api/configurations';
import { deepEqual } from './configFields';

export type PasswordComplexity = 'none' | 'low' | 'medium' | 'high';

export const PASSWORD_COMPLEXITY_VALUES = ['none', 'low', 'medium', 'high'] as const;
export const MIN_MAX_TIME_TO_LOCK_SEC = 15;
export const MAX_MAX_TIME_TO_LOCK_SEC = 86400;

export interface PasswordPolicyConfig {
  complexity?: PasswordComplexity;
  maxTimeToLockSec?: number;
}

export type PasswordPolicyErrorKey =
  | 'error.policies.passwordPolicy.invalid'
  | 'error.policies.passwordPolicy.complexity.invalid'
  | 'error.policies.passwordPolicy.maxTimeToLockSec.invalid';

export interface PasswordPolicyValidation {
  valid: boolean;
  errorKey?: PasswordPolicyErrorKey;
  complexityError?: boolean;
  maxTimeToLockError?: boolean;
  normalized: PasswordPolicyConfig | null;
}

const VALID_COMPLEXITIES: ReadonlySet<string> = new Set(PASSWORD_COMPLEXITY_VALUES);
const ALLOWED_KEYS: ReadonlySet<string> = new Set(['complexity', 'maxTimeToLockSec']);

/** Returns true if the given complexity level requires an active device lock screen. */
export function requiresLockScreen(complexity: PasswordComplexity | undefined): boolean {
  return complexity === 'low' || complexity === 'medium' || complexity === 'high';
}

/**
 * Validates any raw `policies.passwordPolicy` value (JSON or editor draft) and returns its
 * canonical form. Empty `{}` or `{ maxTimeToLockSec: 0 }` normalizes to `null` (omitted)
 * for zero revision drift.
 */
export function validatePasswordPolicyInput(raw: unknown): PasswordPolicyValidation {
  if (raw === null || raw === undefined) {
    return { valid: true, normalized: null };
  }
  if (typeof raw !== 'object' || Array.isArray(raw)) {
    return { valid: false, errorKey: 'error.policies.passwordPolicy.invalid', normalized: null };
  }
  const obj = raw as Record<string, unknown>;
  for (const key of Object.keys(obj)) {
    if (!ALLOWED_KEYS.has(key)) {
      return { valid: false, errorKey: 'error.policies.passwordPolicy.invalid', normalized: null };
    }
  }

  let complexity: PasswordComplexity | undefined;
  if (obj.complexity !== undefined && obj.complexity !== null) {
    if (typeof obj.complexity !== 'string' || !VALID_COMPLEXITIES.has(obj.complexity)) {
      return {
        valid: false,
        errorKey: 'error.policies.passwordPolicy.complexity.invalid',
        complexityError: true,
        normalized: null,
      };
    }
    complexity = obj.complexity as PasswordComplexity;
  }

  let maxTimeToLockSec: number | undefined;
  if (obj.maxTimeToLockSec !== undefined && obj.maxTimeToLockSec !== null) {
    if (
      typeof obj.maxTimeToLockSec !== 'number' ||
      !Number.isInteger(obj.maxTimeToLockSec) ||
      (obj.maxTimeToLockSec !== 0 &&
        (obj.maxTimeToLockSec < MIN_MAX_TIME_TO_LOCK_SEC || obj.maxTimeToLockSec > MAX_MAX_TIME_TO_LOCK_SEC))
    ) {
      return {
        valid: false,
        errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
        maxTimeToLockError: true,
        normalized: null,
      };
    }
    if (obj.maxTimeToLockSec !== 0) {
      maxTimeToLockSec = obj.maxTimeToLockSec;
    }
  }

  if (complexity === undefined && maxTimeToLockSec === undefined) {
    return { valid: true, normalized: null };
  }

  const normalized: PasswordPolicyConfig = {};
  if (complexity !== undefined) normalized.complexity = complexity;
  if (maxTimeToLockSec !== undefined) normalized.maxTimeToLockSec = maxTimeToLockSec;
  return { valid: true, normalized };
}

/**
 * Counts how many `policies.passwordPolicy` rules are currently valid and enforced.
 * Invalid values (out-of-range/non-integer timeouts, `0` = no limit, unknown keys, or a complexity
 * conflicting with a blocked lock screen) are never counted as active.
 */
export function countActivePasswordPolicyFields(raw: unknown, keyguardConflict = false): number {
  if (raw === null || raw === undefined || typeof raw !== 'object' || Array.isArray(raw)) {
    return 0;
  }
  const obj = raw as Record<string, unknown>;
  for (const key of Object.keys(obj)) {
    if (!ALLOWED_KEYS.has(key)) return 0;
  }
  const hasValidComplexity =
    typeof obj.complexity === 'string' && VALID_COMPLEXITIES.has(obj.complexity) && !keyguardConflict;
  const timeout = obj.maxTimeToLockSec;
  const hasValidTimeout =
    typeof timeout === 'number' &&
    Number.isInteger(timeout) &&
    timeout >= MIN_MAX_TIME_TO_LOCK_SEC &&
    timeout <= MAX_MAX_TIME_TO_LOCK_SEC;
  return (hasValidComplexity ? 1 : 0) + (hasValidTimeout ? 1 : 0);
}

/** Reads `policies.passwordPolicy` from a Configuration object without mutating it. */
export function readPasswordPolicy(
  config: Pick<Configuration, 'policies'> | null | undefined,
): PasswordPolicyConfig | null {
  const raw = config?.policies?.passwordPolicy;
  if (raw == null || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const out: PasswordPolicyConfig = {};
  if (typeof obj.complexity === 'string' && VALID_COMPLEXITIES.has(obj.complexity)) {
    out.complexity = obj.complexity as PasswordComplexity;
  }
  if (typeof obj.maxTimeToLockSec === 'number') {
    out.maxTimeToLockSec = obj.maxTimeToLockSec;
  }
  return out;
}

/**
 * Returns a copy of `config` with `policies.passwordPolicy` updated. Passing `null` or an empty
 * object deletes the key from `policies` so untouched configurations produce zero revision drift.
 */
export function writePasswordPolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: PasswordPolicyConfig | null,
): T {
  const nextPolicies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next == null || (next.complexity === undefined && next.maxTimeToLockSec === undefined)) {
    delete nextPolicies.passwordPolicy;
  } else {
    nextPolicies.passwordPolicy = next;
  }
  return { ...config, policies: nextPolicies };
}

/** True when `policies.keyguard === false` conflicts with a non-none required password complexity. */
export function hasPasswordKeyguardConflict(
  config: Pick<Configuration, 'policies'> | null | undefined,
): boolean {
  if (!config?.policies || config.policies.keyguard !== false) return false;
  const policy = readPasswordPolicy(config);
  return requiresLockScreen(policy?.complexity);
}

/** Compares `policies.passwordPolicy` between baseline and draft for dirty detection. */
export function passwordPolicyChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  const a = validatePasswordPolicyInput(before.policies?.passwordPolicy);
  const b = validatePasswordPolicyInput(after.policies?.passwordPolicy);
  if (a.valid && b.valid) {
    return !deepEqual(a.normalized, b.normalized);
  }
  return !deepEqual(before.policies?.passwordPolicy ?? null, after.policies?.passwordPolicy ?? null);
}
