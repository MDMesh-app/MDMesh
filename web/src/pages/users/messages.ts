import { defineMessages, type NoMessageValues } from 'react-intl';

/** The Users & roles page's own text, and Settings' link to it. */
export const usersMessages = defineMessages<
  Record<'title' | 'subtitle' | 'open' | 'loading' | 'failed' | 'notAdmin' | 'notAdminBody' | 'users', NoMessageValues>
>({
  title: { id: 'users.page.title', defaultMessage: 'Users & roles' },
  subtitle: {
    id: 'users.page.subtitle',
    defaultMessage: 'Console accounts, what they may do, and which devices they reach.',
  },
  open: {
    id: 'users.page.open',
    defaultMessage: 'Manage users',
    description: 'Settings → Users & roles: the link to the Users & roles page',
  },
  loading: { id: 'users.page.loading', defaultMessage: 'Loading users and roles' },
  users: {
    id: 'users.page.users',
    defaultMessage: 'Users',
    description: 'The name screen readers give the accounts table, or on a phone its list of rows',
  },
  failed: {
    id: 'users.page.failed',
    defaultMessage: 'users and roles',
    description: 'Completes "Couldn’t load {thing}." when the page can’t ask the server what this account manages',
  },
  notAdmin: { id: 'users.page.notAdmin', defaultMessage: 'Your account doesn’t manage users on this server' },
  notAdminBody: {
    id: 'users.page.notAdminBody',
    defaultMessage: 'An org admin or a super-admin can add accounts and change what they may do.',
  },
});
