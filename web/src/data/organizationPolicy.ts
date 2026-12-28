// Client-side validation, normalization, and dirty-detection helpers for `policies.organization`
// and `policies.kioskTitle`. Mirrors server `OrganizationPolicies.java` and proto `config-apply.schema.json`.
import type { Configuration } from '../api/configurations';
import { deepEqual } from './configFields';

export const ORGANIZATION_POLICY_KEY = 'organization';
export const KIOSK_TITLE_POLICY_KEY = 'kioskTitle';

export const ORGANIZATION_NAME_MAX_LENGTH = 128;
export const LOCK_SCREEN_INFO_MAX_LENGTH = 256;
export const SHORT_SUPPORT_MESSAGE_MAX_LENGTH = 200;
export const LONG_SUPPORT_MESSAGE_MAX_LENGTH = 1000;
export const KIOSK_TITLE_MAX_LENGTH = 80;

export interface OrganizationPolicyConfig {
  name?: string;
  lockScreenInfo?: string;
  shortSupportMessage?: string;
  longSupportMessage?: string;
}

export type OrganizationFieldKey = keyof OrganizationPolicyConfig;
export type TextProblem = 'invalid' | 'tooLong' | null;
export type KioskTitleMode = 'default' | 'custom' | 'hidden';
export type KioskTitleProblem = 'invalid' | 'tooLong' | 'empty' | null;

export interface OrganizationPolicyValidation {
  valid: boolean;
  fields: Record<OrganizationFieldKey, TextProblem>;
  /** Normalized payload ready to send to the server, or null when unmanaged / empty / invalid. */
  normalized: OrganizationPolicyConfig | null;
}

export interface KioskTitleValidation {
  valid: boolean;
  problem: KioskTitleProblem;
  /**
   * Normalized value ready to send to the server:
   * - `null`: omit key (agent default "MDMesh Kiosk", zero revision drift)
   * - `""`: explicitly hide the kiosk launcher header
   * - non-empty string: trimmed custom header title (1..80 chars)
   */
  normalized: string | null;
}

const MAX_LENGTHS: Record<OrganizationFieldKey, number> = {
  name: ORGANIZATION_NAME_MAX_LENGTH,
  lockScreenInfo: LOCK_SCREEN_INFO_MAX_LENGTH,
  shortSupportMessage: SHORT_SUPPORT_MESSAGE_MAX_LENGTH,
  longSupportMessage: LONG_SUPPORT_MESSAGE_MAX_LENGTH,
};

function isIsoControl(codePoint: number): boolean {
  return codePoint <= 0x1f || (codePoint >= 0x7f && codePoint <= 0x9f);
}

function hasInvalidChars(text: string, multiline: boolean): boolean {
  for (let i = 0; i < text.length; ) {
    const cp = text.codePointAt(i)!;
    if (multiline) {
      if (cp !== 0x0a && isIsoControl(cp)) return true;
    } else if (isIsoControl(cp) || cp === 0x2028 || cp === 0x2029) {
      return true;
    }
    i += cp > 0xffff ? 2 : 1;
  }
  return false;
}

function validateText(
  raw: unknown,
  maxLength: number,
  multiline: boolean,
): { problem: TextProblem; value: string | undefined } {
  if (raw === undefined || raw === null) return { problem: null, value: undefined };
  if (typeof raw !== 'string') return { problem: 'invalid', value: undefined };
  const text = multiline ? raw.replace(/\r\n/g, '\n') : raw;
  if (hasInvalidChars(text, multiline)) return { problem: 'invalid', value: undefined };
  const trimmed = text.trim();
  if (trimmed === '') return { problem: null, value: undefined };
  if (trimmed.length > maxLength) return { problem: 'tooLong', value: undefined };
  return { problem: null, value: trimmed };
}

/** Validates and canonicalizes a `policies.organization` draft. Empty `{}` or `null` normalizes to `null`. */
export function validateOrganizationPolicy(
  value: OrganizationPolicyConfig | null | undefined,
): OrganizationPolicyValidation {
  const fields: Record<OrganizationFieldKey, TextProblem> = {
    name: null,
    lockScreenInfo: null,
    shortSupportMessage: null,
    longSupportMessage: null,
  };
  if (value == null) return { valid: true, fields, normalized: null };

  const normalized: OrganizationPolicyConfig = {};
  let valid = true;
  (Object.keys(MAX_LENGTHS) as OrganizationFieldKey[]).forEach((key) => {
    const res = validateText(value[key], MAX_LENGTHS[key], key !== 'name');
    fields[key] = res.problem;
    if (res.problem != null) {
      valid = false;
    } else if (res.value !== undefined) {
      normalized[key] = res.value;
    }
  });

  if (!valid) return { valid: false, fields, normalized: null };
  return {
    valid: true,
    fields,
    normalized: Object.keys(normalized).length > 0 ? normalized : null,
  };
}

/** Reads `config.policies.organization`, returning null when absent or not a plain object. */
export function readOrganizationPolicy(config: Pick<Configuration, 'policies'>): OrganizationPolicyConfig | null {
  const raw = config.policies?.[ORGANIZATION_POLICY_KEY];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const out: OrganizationPolicyConfig = {};
  for (const key of Object.keys(MAX_LENGTHS) as OrganizationFieldKey[]) {
    if (typeof obj[key] === 'string') out[key] = obj[key] as string;
  }
  return out;
}

/** Writes or removes `policies.organization` on a cloned configuration. */
export function writeOrganizationPolicy<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: OrganizationPolicyConfig | null,
): T {
  const policies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next == null) {
    delete policies[ORGANIZATION_POLICY_KEY];
  } else {
    policies[ORGANIZATION_POLICY_KEY] = next;
  }
  return { ...config, policies };
}

/** Updates one organization sub-field in the draft, keeping raw text while editing and dropping empty objects. */
export function writeOrganizationField<T extends Pick<Configuration, 'policies'>>(
  config: T,
  field: OrganizationFieldKey,
  value: string,
): T {
  const current = { ...(readOrganizationPolicy(config) ?? {}) };
  if (value === '') {
    delete current[field];
  } else {
    current[field] = value;
  }
  return writeOrganizationPolicy(config, Object.keys(current).length > 0 ? current : null);
}

function canonicalOrganization(value: OrganizationPolicyConfig | null): unknown {
  if (value == null) return null;
  const v = validateOrganizationPolicy(value);
  return v.valid ? v.normalized : value;
}

export function organizationPolicyChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  return !deepEqual(
    canonicalOrganization(readOrganizationPolicy(before)),
    canonicalOrganization(readOrganizationPolicy(after)),
  );
}

export function organizationFieldChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
  field: OrganizationFieldKey,
): boolean {
  const bRaw = readOrganizationPolicy(before)?.[field];
  const aRaw = readOrganizationPolicy(after)?.[field];
  const bRes = validateText(bRaw, MAX_LENGTHS[field], field !== 'name');
  const aRes = validateText(aRaw, MAX_LENGTHS[field], field !== 'name');
  const bVal = bRes.problem == null ? (bRes.value ?? null) : bRaw;
  const aVal = aRes.problem == null ? (aRes.value ?? null) : aRaw;
  return bVal !== aVal;
}

/**
 * Validates and canonicalizes `policies.kioskTitle` across all 3 states:
 * - `default` / `null` -> `null` (omitted, agent default "MDMesh Kiosk")
 * - `hidden` / `""` -> `""` (explicitly hide header)
 * - `custom` / non-empty -> trimmed string (1..80 chars; empty in explicit `custom` mode fails with `'empty'`)
 */
export function validateKioskTitle(
  value: string | null | undefined,
  mode?: KioskTitleMode,
): KioskTitleValidation {
  if (mode === 'default') return { valid: true, problem: null, normalized: null };
  if (mode === 'hidden') return { valid: true, problem: null, normalized: '' };
  if (value === undefined || value === null) {
    return mode === 'custom'
      ? { valid: false, problem: 'empty', normalized: null }
      : { valid: true, problem: null, normalized: null };
  }
  if (typeof value !== 'string' || hasInvalidChars(value, false)) {
    return { valid: false, problem: 'invalid', normalized: null };
  }
  const trimmed = value.trim();
  if (trimmed === '') {
    return mode === 'custom'
      ? { valid: false, problem: 'empty', normalized: null }
      : { valid: true, problem: null, normalized: '' };
  }
  if (trimmed.length > KIOSK_TITLE_MAX_LENGTH) {
    return { valid: false, problem: 'tooLong', normalized: null };
  }
  return { valid: true, problem: null, normalized: trimmed };
}

/** Reads the raw `policies.kioskTitle` string, or `null` when absent/unmanaged (preserving `""` for hidden). */
export function readKioskTitle(config: Pick<Configuration, 'policies'>): string | null {
  const raw = config.policies?.[KIOSK_TITLE_POLICY_KEY];
  return typeof raw === 'string' ? raw : null;
}

/** Resolves the 3-state mode of `policies.kioskTitle`: `'default'`, `'hidden'`, or `'custom'`. */
export function readKioskTitleMode(config: Pick<Configuration, 'policies'>): KioskTitleMode {
  const raw = readKioskTitle(config);
  if (raw === null) return 'default';
  return raw.trim() === '' ? 'hidden' : 'custom';
}

/**
 * Reads the normalized 3-state `policies.kioskTitle`:
 * - `null`: absent / agent default
 * - `""`: explicitly hidden header
 * - non-empty string: trimmed custom header title
 */
export function readNormalizedKioskTitle(config: Pick<Configuration, 'policies'>): string | null {
  const raw = readKioskTitle(config);
  if (raw === null) return null;
  return raw.trim();
}

/** Writes or removes `policies.kioskTitle` on a cloned configuration (`null` omits; `""` sets explicitly hidden). */
export function writeKioskTitle<T extends Pick<Configuration, 'policies'>>(
  config: T,
  next: string | null,
): T {
  const policies: Record<string, unknown> = { ...(config.policies ?? {}) };
  if (next === null) {
    delete policies[KIOSK_TITLE_POLICY_KEY];
  } else {
    policies[KIOSK_TITLE_POLICY_KEY] = next;
  }
  return { ...config, policies };
}

function canonicalKioskTitle(config: Pick<Configuration, 'policies'>): unknown {
  const raw = config.policies?.[KIOSK_TITLE_POLICY_KEY];
  if (raw === undefined || raw === null) return null;
  if (typeof raw !== 'string') return raw;
  const v = validateKioskTitle(raw);
  return v.valid ? v.normalized : raw;
}

export function kioskTitleChanged(
  before: Pick<Configuration, 'policies'>,
  after: Pick<Configuration, 'policies'>,
): boolean {
  return canonicalKioskTitle(before) !== canonicalKioskTitle(after);
}
