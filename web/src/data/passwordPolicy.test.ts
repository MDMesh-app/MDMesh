import { describe, expect, it } from 'vitest';
import type { Configuration } from '../api/configurations';
import {
  countActivePasswordPolicyFields,
  hasPasswordKeyguardConflict,
  passwordPolicyChanged,
  readPasswordPolicy,
  requiresLockScreen,
  validatePasswordPolicyInput,
  writePasswordPolicy,
} from './passwordPolicy';

describe('validatePasswordPolicyInput', () => {
  it('normalizes absent, empty, and zero-timeout objects to null', () => {
    expect(validatePasswordPolicyInput(null)).toEqual({ valid: true, normalized: null });
    expect(validatePasswordPolicyInput(undefined)).toEqual({ valid: true, normalized: null });
    expect(validatePasswordPolicyInput({})).toEqual({ valid: true, normalized: null });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 0 })).toEqual({ valid: true, normalized: null });
  });

  it('accepts valid complexity levels and maxTimeToLockSec bounds', () => {
    for (const complexity of ['none', 'low', 'medium', 'high'] as const) {
      expect(validatePasswordPolicyInput({ complexity })).toEqual({
        valid: true,
        normalized: { complexity },
      });
    }
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 15 })).toEqual({
      valid: true,
      normalized: { maxTimeToLockSec: 15 },
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 86400 })).toEqual({
      valid: true,
      normalized: { maxTimeToLockSec: 86400 },
    });
    expect(validatePasswordPolicyInput({ complexity: 'high', maxTimeToLockSec: 0 })).toEqual({
      valid: true,
      normalized: { complexity: 'high' },
    });
    expect(validatePasswordPolicyInput({ complexity: 'medium', maxTimeToLockSec: 300 })).toEqual({
      valid: true,
      normalized: { complexity: 'medium', maxTimeToLockSec: 300 },
    });
  });

  it('rejects unknown keys, invalid complexity, and out-of-range timeouts', () => {
    expect(validatePasswordPolicyInput('high')).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.invalid',
    });
    expect(validatePasswordPolicyInput({ complexity: 'high', extra: true })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.invalid',
    });
    expect(validatePasswordPolicyInput({ complexity: 'very-high' })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.complexity.invalid',
      complexityError: true,
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 14 })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
      maxTimeToLockError: true,
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 86401 })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
      maxTimeToLockError: true,
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: -1 })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: 30.5 })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
    });
    expect(validatePasswordPolicyInput({ maxTimeToLockSec: Number.NaN })).toMatchObject({
      valid: false,
      errorKey: 'error.policies.passwordPolicy.maxTimeToLockSec.invalid',
    });
  });
});

describe('hasPasswordKeyguardConflict', () => {
  it('flags low, medium, and high complexity when keyguard is blocked (false)', () => {
    expect(requiresLockScreen('none')).toBe(false);
    expect(requiresLockScreen(undefined)).toBe(false);
    for (const complexity of ['low', 'medium', 'high'] as const) {
      expect(requiresLockScreen(complexity)).toBe(true);
      expect(
        hasPasswordKeyguardConflict({ policies: { keyguard: false, passwordPolicy: { complexity } } }),
      ).toBe(true);
    }
  });

  it('allows none complexity or timeout-only when keyguard is blocked, and any complexity when keyguard is not false', () => {
    expect(
      hasPasswordKeyguardConflict({ policies: { keyguard: false, passwordPolicy: { complexity: 'none' } } }),
    ).toBe(false);
    expect(
      hasPasswordKeyguardConflict({ policies: { keyguard: false, passwordPolicy: { maxTimeToLockSec: 60 } } }),
    ).toBe(false);
    expect(
      hasPasswordKeyguardConflict({ policies: { keyguard: true, passwordPolicy: { complexity: 'high' } } }),
    ).toBe(false);
    expect(
      hasPasswordKeyguardConflict({ policies: { passwordPolicy: { complexity: 'high' } } }),
    ).toBe(false);
  });
});

describe('read/write and change detection', () => {
  it('deletes the key when cleared and detects changes cleanly', () => {
    const base: Pick<Configuration, 'policies'> = { policies: {} };
    const updated = writePasswordPolicy(base, { complexity: 'medium', maxTimeToLockSec: 300 });
    expect(readPasswordPolicy(updated)).toEqual({ complexity: 'medium', maxTimeToLockSec: 300 });
    expect(passwordPolicyChanged(base, updated)).toBe(true);

    const cleared = writePasswordPolicy(updated, null);
    expect(cleared.policies).toEqual({});
    expect(passwordPolicyChanged(base, cleared)).toBe(false);

    // Zero timeout equals omitted.
    expect(passwordPolicyChanged(base, { policies: { passwordPolicy: { maxTimeToLockSec: 0 } } })).toBe(false);
  });

  it('counts only validated, non-conflicting active password policy fields', () => {
    expect(countActivePasswordPolicyFields(null)).toBe(0);
    expect(countActivePasswordPolicyFields({})).toBe(0);
    expect(countActivePasswordPolicyFields({ maxTimeToLockSec: 0 })).toBe(0);
    expect(countActivePasswordPolicyFields({ maxTimeToLockSec: 5 })).toBe(0);
    expect(countActivePasswordPolicyFields({ maxTimeToLockSec: 999999 })).toBe(0);
    expect(countActivePasswordPolicyFields({ maxTimeToLockSec: Number.NaN })).toBe(0);
    expect(countActivePasswordPolicyFields({ complexity: 'bogus' })).toBe(0);
    expect(countActivePasswordPolicyFields({ complexity: 'high', unknownKey: true })).toBe(0);

    expect(countActivePasswordPolicyFields({ complexity: 'medium' })).toBe(1);
    expect(countActivePasswordPolicyFields({ complexity: 'medium' }, true)).toBe(0);
    expect(countActivePasswordPolicyFields({ complexity: 'medium', maxTimeToLockSec: 5 })).toBe(1);
    expect(countActivePasswordPolicyFields({ complexity: 'medium', maxTimeToLockSec: 60 })).toBe(2);
    expect(countActivePasswordPolicyFields({ complexity: 'medium', maxTimeToLockSec: 60 }, true)).toBe(1);
  });
});
