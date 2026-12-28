import { describe, expect, it } from 'vitest';
import {
  KIOSK_TITLE_MAX_LENGTH,
  LOCK_SCREEN_INFO_MAX_LENGTH,
  LONG_SUPPORT_MESSAGE_MAX_LENGTH,
  ORGANIZATION_NAME_MAX_LENGTH,
  SHORT_SUPPORT_MESSAGE_MAX_LENGTH,
  kioskTitleChanged,
  organizationFieldChanged,
  organizationPolicyChanged,
  readKioskTitle,
  readKioskTitleMode,
  readNormalizedKioskTitle,
  readOrganizationPolicy,
  validateKioskTitle,
  validateOrganizationPolicy,
  writeKioskTitle,
  writeOrganizationField,
  writeOrganizationPolicy,
} from './organizationPolicy';

describe('organizationPolicy', () => {
  it('normalizes empty or whitespace-only organization objects to null', () => {
    expect(validateOrganizationPolicy(null)).toMatchObject({ valid: true, normalized: null });
    expect(validateOrganizationPolicy({})).toMatchObject({ valid: true, normalized: null });
    expect(
      validateOrganizationPolicy({
        name: ' \u3000 ',
        lockScreenInfo: ' \n ',
        shortSupportMessage: '',
        longSupportMessage: '   ',
      }),
    ).toMatchObject({ valid: true, normalized: null });
  });

  it('trims valid fields, normalizes CRLF on multi-line fields, and preserves newlines', () => {
    const res = validateOrganizationPolicy({
      name: '  Acme Corp  ',
      lockScreenInfo: '  Property of Acme\r\nCall 555-0100  ',
      shortSupportMessage: 'Blocked by IT\r\nHelpdesk',
      longSupportMessage: 'Line 1\r\nLine 2',
    });
    expect(res.valid).toBe(true);
    expect(res.normalized).toEqual({
      name: 'Acme Corp',
      lockScreenInfo: 'Property of Acme\nCall 555-0100',
      shortSupportMessage: 'Blocked by IT\nHelpdesk',
      longSupportMessage: 'Line 1\nLine 2',
    });
  });

  it('rejects control characters (including newlines in name and NUL/TAB in multi-line) and oversized lengths', () => {
    expect(validateOrganizationPolicy({ name: 'Acme\nCorp' }).fields.name).toBe('invalid');
    expect(validateOrganizationPolicy({ name: 'a'.repeat(ORGANIZATION_NAME_MAX_LENGTH + 1) }).fields.name).toBe('tooLong');
    expect(validateOrganizationPolicy({ lockScreenInfo: 'hi\tthere' }).fields.lockScreenInfo).toBe('invalid');
    expect(validateOrganizationPolicy({ lockScreenInfo: 'a'.repeat(LOCK_SCREEN_INFO_MAX_LENGTH + 1) }).fields.lockScreenInfo).toBe('tooLong');
    expect(validateOrganizationPolicy({ shortSupportMessage: 'bad\u0000' }).fields.shortSupportMessage).toBe('invalid');
    expect(validateOrganizationPolicy({ shortSupportMessage: 'a'.repeat(SHORT_SUPPORT_MESSAGE_MAX_LENGTH + 1) }).fields.shortSupportMessage).toBe('tooLong');
    expect(validateOrganizationPolicy({ longSupportMessage: 'bad\u001b' }).fields.longSupportMessage).toBe('invalid');
    expect(validateOrganizationPolicy({ longSupportMessage: 'a'.repeat(LONG_SUPPORT_MESSAGE_MAX_LENGTH + 1) }).fields.longSupportMessage).toBe('tooLong');
  });

  it('treats blank and omitted organization fields as equal for dirty detection', () => {
    expect(organizationPolicyChanged({ policies: {} }, { policies: { organization: { name: '   ' } } })).toBe(false);
    expect(organizationPolicyChanged({ policies: { organization: { name: 'Acme' } } }, { policies: { organization: { name: '  Acme  ' } } })).toBe(false);
    expect(organizationPolicyChanged({ policies: {} }, { policies: { organization: { name: 'Acme' } } })).toBe(true);
    expect(organizationFieldChanged({ policies: { organization: { name: 'Acme' } } }, { policies: { organization: { name: 'Acme', lockScreenInfo: 'Lost?' } } }, 'name')).toBe(false);
    expect(organizationFieldChanged({ policies: { organization: { name: 'Acme' } } }, { policies: { organization: { name: 'Acme', lockScreenInfo: 'Lost?' } } }, 'lockScreenInfo')).toBe(true);
  });

  it('writes and removes organization sub-fields without clobbering sibling policies', () => {
    const start = { policies: { tethering: false } };
    const withName = writeOrganizationField(start, 'name', 'Acme');
    expect(readOrganizationPolicy(withName)).toEqual({ name: 'Acme' });
    expect(withName.policies).toEqual({ tethering: false, organization: { name: 'Acme' } });

    const cleared = writeOrganizationField(withName, 'name', '');
    expect(readOrganizationPolicy(cleared)).toBeNull();
    expect(cleared.policies).toEqual({ tethering: false });

    const normalized = writeOrganizationPolicy(withName, null);
    expect(normalized.policies).toEqual({ tethering: false });
  });
});

describe('kioskTitle', () => {
  it('validates all 3 states: default (null), hidden (""), and custom (1..80 chars)', () => {
    expect(validateKioskTitle(null)).toEqual({ valid: true, problem: null, normalized: null });
    expect(validateKioskTitle(null, 'default')).toEqual({ valid: true, problem: null, normalized: null });
    expect(validateKioskTitle('', 'hidden')).toEqual({ valid: true, problem: null, normalized: '' });
    expect(validateKioskTitle('')).toEqual({ valid: true, problem: null, normalized: '' });
    expect(validateKioskTitle(' \u3000 ')).toEqual({ valid: true, problem: null, normalized: '' });
    expect(validateKioskTitle('   ', 'custom')).toEqual({ valid: false, problem: 'empty', normalized: null });
    expect(validateKioskTitle('  Store #42 POS  ', 'custom')).toEqual({
      valid: true,
      problem: null,
      normalized: 'Store #42 POS',
    });
    expect(validateKioskTitle('a'.repeat(KIOSK_TITLE_MAX_LENGTH), 'custom')).toEqual({
      valid: true,
      problem: null,
      normalized: 'a'.repeat(KIOSK_TITLE_MAX_LENGTH),
    });
    expect(validateKioskTitle('a'.repeat(KIOSK_TITLE_MAX_LENGTH + 1), 'custom')).toEqual({
      valid: false,
      problem: 'tooLong',
      normalized: null,
    });
    expect(validateKioskTitle('Line 1\nLine 2', 'custom')).toEqual({
      valid: false,
      problem: 'invalid',
      normalized: null,
    });
  });

  it('reads, writes, and detects dirty state across default, custom, and hidden', () => {
    const empty = { policies: { tethering: false } };
    expect(readKioskTitle(empty)).toBeNull();
    expect(readKioskTitleMode(empty)).toBe('default');
    expect(readNormalizedKioskTitle(empty)).toBeNull();

    const hidden = writeKioskTitle(empty, '');
    expect(readKioskTitle(hidden)).toBe('');
    expect(readKioskTitleMode(hidden)).toBe('hidden');
    expect(readNormalizedKioskTitle(hidden)).toBe('');
    expect(kioskTitleChanged(empty, hidden)).toBe(true);
    expect(kioskTitleChanged(hidden, { policies: { kioskTitle: '   ' } })).toBe(false);

    const set = writeKioskTitle(empty, 'Lobby Kiosk');
    expect(readKioskTitle(set)).toBe('Lobby Kiosk');
    expect(readKioskTitleMode(set)).toBe('custom');
    expect(readNormalizedKioskTitle(set)).toBe('Lobby Kiosk');
    expect(kioskTitleChanged(empty, set)).toBe(true);
    expect(kioskTitleChanged(hidden, set)).toBe(true);
    expect(kioskTitleChanged(set, { policies: { kioskTitle: '  Lobby Kiosk  ' } })).toBe(false);

    const cleared = writeKioskTitle(set, null);
    expect(cleared.policies).toEqual({ tethering: false });
    expect(readKioskTitleMode(cleared)).toBe('default');
  });
});
