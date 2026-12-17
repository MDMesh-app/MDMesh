// The role in words, as the sidebar's account row and Settings → Account show it.
import { createIntl } from 'react-intl';
import { describe, expect, it } from 'vitest';
import type { AuthUser } from '../api/auth';
import { ROLES } from '../test/console';
import { roleLabel } from './roleLabel';

const intl = createIntl({ locale: 'en' });
const custom = (name?: string): AuthUser => ({ id: 50, login: 'u', userRole: { id: 100, name } });

describe('roleLabel', () => {
  it('names the seeded roles', () => {
    expect(roleLabel(intl, ROLES.superAdmin)).toBe('Super admin');
    expect(roleLabel(intl, ROLES.admin)).toBe('Admin');
    expect(roleLabel(intl, ROLES.user)).toBe('User');
  });

  it('keeps a custom role’s plain-text name, and names the rest "Custom role"', () => {
    expect(roleLabel(intl, custom(' Front desk '))).toBe('Front desk');
    expect(roleLabel(intl, custom('Наблюдатель'))).toBe('Custom role');
    expect(roleLabel(intl, custom())).toBe('Custom role');
  });

  it('is null with no user or no role', () => {
    expect(roleLabel(intl, null)).toBeNull();
    expect(roleLabel(intl, { id: 1, login: 'u' })).toBeNull();
  });
});
