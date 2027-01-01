// Validation and canonicalization for `policies.privateDns` (#191).
// Shares exact grammar and test vectors with common/src/main/java/com/hmdm/policy/PrivateDnsPolicies.java
// and agent-android/policy/.../PrivateDnsValidator.kt via proto/vectors/private-dns.json.
import type { Configuration } from '../api/configurations';
import { deepEqual } from './configFields';

export type PrivateDnsMode = 'opportunistic' | 'hostname';

export interface PrivateDnsPolicyConfig {
  mode: PrivateDnsMode;
  host?: string;
  lock?: boolean;
}

export type PrivateDnsErrorKey =
  | 'error.policies.privateDns.invalid'
  | 'error.policies.privateDns.mode.invalid'
  | 'error.policies.privateDns.host.required'
  | 'error.policies.privateDns.host.forbidden'
  | 'error.policies.privateDns.host.invalid'
  | 'error.policies.privateDns.lock.invalid';

export interface PrivateDnsValidation {
  valid: boolean;
  errorKey?: PrivateDnsErrorKey;
  normalized: PrivateDnsPolicyConfig | null;
}

const MAX_HOST_LENGTH = 253;
const MAX_LABEL_LENGTH = 63;
const ALLOWED_KEYS: ReadonlySet<string> = new Set(['mode', 'host', 'lock']);

/**
 * Validates and canonicalizes an ASCII DNS-over-TLS hostname (RFC 1035/1123 FQDN):
 * - No whitespace, schemes, ports, paths, IPv4/IPv6 literals, or trailing/leading dot.
 * - Max 253 characters, at least 2 labels, each label 1..63 ASCII `[a-z0-9-]` with no leading/trailing `-`.
 * - Final label (TLD) must contain at least one ASCII letter (rejects numeric/hyphenated-numeric TLDs and IPv4).
 * - ASCII-only lowercase folding (locale-independent).
 */
export function normalizePrivateDnsHostname(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  if (raw.length === 0 || raw.length > MAX_HOST_LENGTH) return null;

  let lowered = '';
  for (let i = 0; i < raw.length; i++) {
    const c = raw.charCodeAt(i);
    if (c >= 0x41 && c <= 0x5a) {
      lowered += String.fromCharCode(c + 32);
    } else if ((c >= 0x61 && c <= 0x7a) || (c >= 0x30 && c <= 0x39) || c === 0x2d || c === 0x2e) {
      lowered += raw[i];
    } else {
      return null;
    }
  }

  const labels = lowered.split('.');
  if (labels.length < 2) return null;

  for (const label of labels) {
    if (label.length === 0 || label.length > MAX_LABEL_LENGTH) return null;
    if (label.startsWith('-') || label.endsWith('-')) return null;
  }

  const tld = labels[labels.length - 1];
  if (!/[a-z]/.test(tld)) return null;

  return lowered;
}

/**
 * Validates any raw `policies.privateDns` JSON input against the shared vector contract
 * (`proto/vectors/private-dns.json`). Unlike [validatePrivateDnsPolicy], a non-object root
 * (including `null`) is rejected here.
 */
export function validatePrivateDnsInput(raw: unknown): PrivateDnsValidation {
  if (raw === null || raw === undefined || typeof raw !== 'object' || Array.isArray(raw)) {
    return { valid: false, errorKey: 'error.policies.privateDns.invalid', normalized: null };
  }
  const obj = raw as Record<string, unknown>;
  const keys = Object.keys(obj);
  if (keys.length === 0) {
    return { valid: true, normalized: null };
  }
  for (const key of keys) {
    if (!ALLOWED_KEYS.has(key)) {
      return { valid: false, errorKey: 'error.policies.privateDns.invalid', normalized: null };
    }
  }

  const rawMode = obj.mode;
  if (rawMode !== 'opportunistic' && rawMode !== 'hostname') {
    return { valid: false, errorKey: 'error.policies.privateDns.mode.invalid', normalized: null };
  }

  let lock = false;
  if (obj.lock !== undefined && obj.lock !== null) {
    if (typeof obj.lock !== 'boolean') {
      return { valid: false, errorKey: 'error.policies.privateDns.lock.invalid', normalized: null };
    }
    lock = obj.lock;
  }

  let host: string | undefined;
  const rawHost = obj.host;
  if (rawMode === 'hostname') {
    if (rawHost === undefined || rawHost === null) {
      return { valid: false, errorKey: 'error.policies.privateDns.host.required', normalized: null };
    }
    if (typeof rawHost !== 'string') {
      return { valid: false, errorKey: 'error.policies.privateDns.host.invalid', normalized: null };
    }
    if (rawHost.length === 0) {
      return { valid: false, errorKey: 'error.policies.privateDns.host.required', normalized: null };
    }
    const normalizedHost = normalizePrivateDnsHostname(rawHost);
    if (normalizedHost === null) {
      return { valid: false, errorKey: 'error.policies.privateDns.host.invalid', normalized: null };
    }
    host = normalizedHost;
  } else if (rawHost !== undefined && rawHost !== null) {
    return { valid: false, errorKey: 'error.policies.privateDns.host.forbidden', normalized: null };
  }

  const normalized: PrivateDnsPolicyConfig = { mode: rawMode };
  if (host !== undefined) normalized.host = host;
  if (lock) normalized.lock = true;
  return { valid: true, normalized };
}

/**
 * Validates an optional `policies.privateDns` value from a Configuration (`null`/`undefined` =
 * not managed).
 */
export function validatePrivateDnsPolicy(raw: unknown): PrivateDnsValidation {
  if (raw === null || raw === undefined) {
    return { valid: true, normalized: null };
  }
  return validatePrivateDnsInput(raw);
}

/** Reads `policies.privateDns` from a Configuration object without mutating it. */
export function readPrivateDnsPolicy(
  config: Pick<Configuration, 'policies'> | null | undefined,
): PrivateDnsPolicyConfig | null {
  const raw = config?.policies?.privateDns;
  if (raw == null || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  if (obj.mode !== 'opportunistic' && obj.mode !== 'hostname') return null;
  const out: PrivateDnsPolicyConfig = { mode: obj.mode };
  if (typeof obj.host === 'string') out.host = obj.host;
  if (obj.lock === true) out.lock = true;
  return out;
}

/**
 * Returns a copy of `config` with `policies.privateDns` updated. Passing `null` deletes the key
 * from `policies` so untouched configurations produce zero revision drift.
 */
export function writePrivateDnsPolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: PrivateDnsPolicyConfig | null,
): T {
  const nextPolicies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next == null) {
    delete nextPolicies.privateDns;
  } else {
    nextPolicies.privateDns = next;
  }
  return { ...config, policies: nextPolicies };
}

/** Compares `policies.privateDns` between baseline and draft for dirty detection. */
export function privateDnsChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  const a = validatePrivateDnsPolicy(before.policies?.privateDns);
  const b = validatePrivateDnsPolicy(after.policies?.privateDns);
  if (a.valid && b.valid) {
    return !deepEqual(a.normalized, b.normalized);
  }
  return !deepEqual(before.policies?.privateDns ?? null, after.policies?.privateDns ?? null);
}
