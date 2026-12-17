// The signed-in user's role in words, as Settings → Account and the sidebar's account row show it.

import { defineMessages, type IntlShape, type NoMessageValues } from 'react-intl';
import type { AuthUser } from '../api/auth';

const roleMessages = defineMessages<Record<'superAdmin' | 'admin' | 'user' | 'custom', NoMessageValues>>({
  superAdmin: { id: 'account.role.superAdmin', defaultMessage: 'Super admin' },
  admin: { id: 'account.role.admin', defaultMessage: 'Admin' },
  user: { id: 'account.role.user', defaultMessage: 'User' },
  custom: { id: 'account.role.custom', defaultMessage: 'Custom role', description: 'A role whose name can’t be shown' },
});

/** The seeded roles by name; a custom role keeps its name when it is plain text. Null when there is no role. */
export function roleLabel(intl: IntlShape, u: AuthUser | null): string | null {
  if (!u) return null;
  if (u.superAdmin || u.userRole?.superAdmin) return intl.formatMessage(roleMessages.superAdmin);
  if (u.userRole?.id === 2) return intl.formatMessage(roleMessages.admin);
  if (u.userRole?.id === 3) return intl.formatMessage(roleMessages.user);
  // The seeded names are Russian (Headwind's seed), so only a plain-text custom name shows.
  const name = u.userRole?.name?.trim();
  if (name && /^[\x20-\x7E]+$/.test(name)) return name;
  return u.userRole ? intl.formatMessage(roleMessages.custom) : null;
}
