import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { chooseOption } from '../../test/select';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../App';
import { ROLES, renderInConsole, settled, stubApi } from '../../test/console';
import type { AuthUser } from '../../api/auth';
import type { ManagedUser, UserRole } from '../../api/users';

beforeEach(() => {
  HTMLElement.prototype.scrollIntoView = vi.fn();
});

const permission = { id: 10, name: 'applications' };
const role: UserRole = { id: 7, name: 'Operators', description: 'Fleet operators', permissions: [permission] };
const account: ManagedUser = {
  id: 8,
  login: 'operator',
  name: 'Operator',
  email: 'op@example.org',
  userRole: role,
  allDevicesAvailable: false,
  allConfigAvailable: false,
  groups: [{ id: 9, name: 'Warehouse' }],
  configurations: [{ id: 4, name: 'Kiosk' }],
  editable: true,
};
/** MD5 of "password" and of the caller's own "my-own-secret", as the console sends them. */
const PASSWORD_MD5 = '5F4DCC3B5AA765D61D8327DEB882CF99';
const MY_SECRET = 'my-own-secret';
const MY_SECRET_MD5 = 'CE92A62EEF7AC5BD657D8E82E613F1C7';
function open(
  {
    user = ROLES.admin,
    manageUsers = true,
    manageRoles = true,
    path = '/users',
    others = [account],
    current = null,
    managementFails = 0,
    held = {},
    permissions = [permission, { id: 11, name: 'edit_devices' }],
  } = {} as {
    user?: AuthUser;
    manageUsers?: boolean;
    manageRoles?: boolean;
    path?: string;
    others?: ManagedUser[];
    /** What GET /users/current answers: the caller as the server has them now. */
    current?: AuthUser | null;
    /** How many GET /users/management calls fail (offline) before one answers. */
    managementFails?: number;
    /** Calls answered only once their promise settles, by path ('/users/all'). */
    held?: Record<string, Promise<void>>;
    /** What GET /roles/permissions answers. */
    permissions?: Array<{ id: number; name: string }>;
  },
) {
  const fetch = stubApi((path) => {
    switch (path.replace('/rest/private', '')) {
      case '/users/current':
        return current;
      case '/users/management':
        if (managementFails-- > 0) throw new TypeError('Failed to fetch');
        return { users: manageUsers, roles: manageRoles };
      case '/users/all':
        return [{ ...account, id: user.id, login: 'myself' }, ...others];
      case '/users/roles':
        return [role];
      case '/users/8':
        return { ...account, authToken: 'never-forward', passwordReset: true };
      case '/roles/all':
        return [role];
      case '/roles/permissions':
        return permissions;
      case '/groups/search':
        return account.groups;
      case '/configurations/list':
        return account.configurations;
      default:
        return null;
    }
  });
  const answer = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) => {
    await held[String(input).replace('/rest/private', '')];
    return answer(input, init);
  });
  renderInConsole(<AppRoutes />, { user, path });
  return fetch;
}
/** A promise and the function that settles it, for open()'s `held`. */
function gate() {
  let release = () => {};
  const promise = new Promise<void>((r) => (release = r));
  return { promise, release };
}
/** The page header's buttons, by name. */
const headerButtons = () =>
  within(screen.getByRole('heading', { level: 1 }).closest('header')!)
    .queryAllByRole('button')
    .map((b) => `${b.textContent}${b.hasAttribute('disabled') ? ' (disabled)' : ''}`);
/** Opens a row's "…" menu and picks an item ("Edit", "Delete"). */
async function rowAction(name: string, item: string) {
  fireEvent.click(await screen.findByRole('button', { name: `More actions for ${name}` }));
  fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: item }));
}
const body = (fetch: ReturnType<typeof open>, path: string, method = 'PUT') => {
  const call = fetch.mock.calls.find(([p, init]) => String(p).endsWith(path) && init?.method === method);
  return call ? JSON.parse(String(call[1]?.body)) : undefined;
};
/** Answers every write with `message` as the server's error, and the rest as before. */
function refuseWrites(fetch: ReturnType<typeof open>, message: string) {
  const original = fetch.getMockImplementation()!;
  fetch.mockImplementation((input, init) =>
    init?.method === 'PUT' || init?.method === 'DELETE'
      ? Promise.resolve(new Response(JSON.stringify({ status: 'ERROR', message, data: null })))
      : original(input, init),
  );
}
/** The header's New user, once the accounts and roles its dialog needs are in: until then it waits, disabled. */
async function newUserButton() {
  return waitFor(() => {
    // Found anew each time: the page's placeholder gives way to the section's own button.
    const button = screen.getByRole('button', { name: 'New user' });
    expect(button.hasAttribute('disabled')).toBe(false);
    return button;
  });
}

/**
 * jsdom has no layout: the Users box is `width` wide (a phone's card, or a window with the sidebar) and the table
 * needs 600, so it scrolls sideways there. `resize` changes the width and calls the observers back, as a resize would.
 */
function narrowBox(width: number) {
  const observers: Array<() => void> = [];
  vi.stubGlobal(
    'ResizeObserver',
    class {
      constructor(private cb: () => void) {}
      observe() {
        observers.push(this.cb);
      }
      unobserve() {}
      disconnect() {}
    },
  );
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(() => width);
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return this.classList.contains('v2-tablewrap') ? Math.max(600, width) : width;
  });
  return (next: number) => {
    width = next;
    act(() => observers.forEach((cb) => cb()));
  };
}
/** A new user's form, filled in up to the caller's current password. */
async function fillNewUser() {
  fireEvent.click(await newUserButton());
  const dialog = within(await screen.findByRole('dialog'));
  const login = await dialog.findByLabelText('Login');
  fireEvent.change(login, { target: { value: 'new-operator' } });
  chooseOption(dialog.getByLabelText('Role'), { value: '7' });
  fireEvent.change(dialog.getByLabelText('Password'), { target: { value: 'password' } });
  fireEvent.change(dialog.getByLabelText('Confirm password'), { target: { value: 'password' } });
  return { dialog, form: login.closest('form')! };
}

describe('Users & roles administration', () => {
  it('shows an address in full, breaking it after the @ and before a dot rather than cutting it', async () => {
    open({ others: [{ ...account, email: 'margriet.vandenberg@warehouse-north.example.org' }] });
    const table = await screen.findByRole('table', { name: 'Users' });
    const cell = within(table).getByText('margriet.vandenberg@warehouse-north.example.org');
    expect(cell.querySelectorAll('wbr')).toHaveLength(4);
    expect(cell.closest('[title]')).toBeNull();
    await settled();
  });

  it('breaks only one long word that way: text with spaces wraps at its spaces', async () => {
    open({ others: [{ ...account, name: 'Dr. Ann Lee-Okafor. Night shift' }] });
    const table = await screen.findByRole('table', { name: 'Users' });
    expect(within(table).getByText('Dr. Ann Lee-Okafor. Night shift').querySelectorAll('wbr')).toHaveLength(0);
    await settled();
  });

  it('has its own page under Admin, just above Settings', async () => {
    open({ path: '/' });
    const admin = within(await screen.findByRole('list', { name: 'Admin' }));
    expect(admin.getAllByRole('link').map((a) => a.textContent)).toEqual(['Users & roles', 'Settings']);
    fireEvent.click(admin.getByRole('link', { name: 'Users & roles' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Users & roles' })).toBeTruthy();
    expect(await screen.findByRole('table', { name: 'Users' })).toBeTruthy();
    // The page's header names it, so the card doesn't again; New user is the header's primary, as on other pages.
    expect(screen.getAllByRole('heading', { name: 'Users & roles' })).toHaveLength(1);
    const header = screen.getByRole('heading', { level: 1 }).closest('header')!;
    expect(within(header).getByRole('button', { name: 'New user' })).toBeTruthy();
  });

  it('shows New user in the header from the first frame, disabled until the accounts are in', async () => {
    const management = gate();
    const users = gate();
    const fetch = open({ held: { '/users/management': management.promise, '/users/all': users.promise } });
    // Still asking whether this account administers users: the button already holds its place.
    await screen.findByRole('heading', { level: 1, name: 'Users & roles' });
    expect(headerButtons()).toEqual(['New user (disabled)']);
    management.release();
    // The section is in, asking for the accounts.
    await waitFor(() => expect(fetch.mock.calls.some(([p]) => String(p).endsWith('/users/all'))).toBe(true));
    expect(headerButtons()).toEqual(['New user (disabled)']);
    users.release();
    await waitFor(() => expect(headerButtons()).toEqual(['New user']));
    await settled();
  });

  it('turns the header button into New role on the Roles tab, which opens a new role', async () => {
    open();
    await newUserButton();
    fireEvent.click(screen.getByRole('tab', { name: 'Roles' }));
    expect(headerButtons()).toEqual(['New role']);
    fireEvent.click(screen.getByRole('button', { name: 'New role' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'New role' }));
    expect(dialog.getByLabelText('Role name')).toHaveProperty('value', '');
  });

  it('has no New button when the accounts fail to load', async () => {
    const fetch = open();
    const answer = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) =>
      String(input).endsWith('/users/all')
        ? Promise.resolve(new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal', data: null })))
        : answer(input, init),
    );
    expect(await screen.findByRole('button', { name: /retry/i })).toBeTruthy();
    expect(headerButtons()).toEqual([]);
    await settled();
  });

  it('leaves a link in Settings, where an old /settings#users bookmark lands', async () => {
    const fetch = open({ path: '/settings#users' });
    const card = await screen.findByRole('region', { name: 'Users & roles' });
    await waitFor(() => expect(document.activeElement).toBe(card));
    expect(
      within(screen.getByRole('navigation', { name: 'Settings sections' }))
        .getByRole('link', { name: 'Users & roles' })
        .getAttribute('href'),
    ).toBe('#users');
    // Settings no longer reads the accounts: the page does, once opened.
    await settled();
    expect(fetch.mock.calls.some(([p]) => /\/users\/(management|all)$/.test(String(p)))).toBe(false);
    fireEvent.click(within(card).getByRole('link', { name: 'Manage users' }));
    expect(await screen.findByRole('table', { name: 'Users' })).toBeTruthy();
  });

  it('keeps the page, its item and Settings’ link from a role without settings, and asks nothing', async () => {
    const fetch = open({ user: ROLES.observer });
    expect(await screen.findByText('You don’t have access to this page')).toBeTruthy();
    const main = within(screen.getByRole('navigation', { name: 'Main' }));
    expect(main.queryByRole('link', { name: 'Users & roles' })).toBeNull();
    fireEvent.click(main.getByRole('link', { name: 'Settings' }));
    await screen.findByRole('heading', { name: 'Account' });
    await settled();
    expect(screen.queryByRole('heading', { name: 'Users & roles' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Users & roles' })).toBeNull();
    expect(fetch.mock.calls.some(([p]) => /\/users\/(management|all)$/.test(String(p)))).toBe(false);
  });

  it('says so, and reads no accounts, when the server says this account manages no users', async () => {
    const fetch = open({ manageUsers: false });
    expect(await screen.findByText('Your account doesn’t manage users on this server')).toBeTruthy();
    expect(screen.getByText(/^An org admin or a super-admin can add accounts/)).toBeTruthy();
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByRole('button', { name: 'New user' })).toBeNull();
    expect(fetch.mock.calls.some(([p]) => String(p).endsWith('/users/all'))).toBe(false);
  });

  it('offers Retry, not the no-access line, when it can’t ask the server', async () => {
    open({ managementFails: 1 });
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toMatch(/^Couldn’t load users and roles\./);
    expect(screen.queryByText('Your account doesn’t manage users on this server')).toBeNull();
    fireEvent.click(within(alert).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('table', { name: 'Users' })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('keeps role management out of a tenant admin’s page and never requests global roles', async () => {
    const fetch = open({ manageRoles: false });
    await screen.findByRole('table', { name: 'Users' });
    expect(screen.queryByRole('tab', { name: 'Roles' })).toBeNull();
    expect(fetch.mock.calls.some(([p]) => String(p).includes('/private/roles/'))).toBe(false);
    expect(screen.queryByRole('button', { name: 'Edit myself' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'More actions for myself' })).toBeNull();
  });

  it('offers Edit but not Delete on another super-admin account', async () => {
    const root = { ...account, id: 12, login: 'root', userRole: { ...role, superAdmin: true } };
    open({ user: ROLES.superAdmin, others: [account, root] });
    // One action is a visible button, not a menu of one item.
    expect(await screen.findByRole('button', { name: 'Edit root' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'More actions for root' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'More actions for operator' }));
    const items = within(await screen.findByRole('menu')).getAllByRole('menuitem').map((m) => m.textContent);
    expect(items).toEqual(['Edit', 'Delete']);
  });

  it('creates an account with a wire-compatible hashed password and the selected access scopes', async () => {
    const fetch = open();
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const login = await dialog.findByLabelText('Login');
    fireEvent.change(login, { target: { value: 'new-operator' } });
    chooseOption(dialog.getByLabelText('Role'), { value: '7' });
    fireEvent.change(dialog.getByLabelText('Password'), { target: { value: 'password' } });
    fireEvent.change(dialog.getByLabelText('Confirm password'), { target: { value: 'password' } });
    fireEvent.click(dialog.getByRole('checkbox', { name: 'Warehouse' }));
    fireEvent.click(dialog.getByRole('checkbox', { name: 'Kiosk' }));
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.submit(login.closest('form')!);
    await waitFor(() =>
      expect(body(fetch, '/private/users')).toEqual({
        login: 'new-operator',
        name: '',
        email: '',
        userRole: { id: 7 },
        newPassword: PASSWORD_MD5,
        oldPassword: MY_SECRET_MD5,
        allDevicesAvailable: false,
        allConfigAvailable: false,
        groups: [{ id: 9 }],
        configurations: [{ id: 4 }],
      }),
    );
    expect(await screen.findByText('User saved')).toBeTruthy();
    await settled();
  });

  it('preserves restricted access on an edit and never forwards account secrets or a reset flag', async () => {
    const fetch = open();
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const name = await dialog.findByLabelText('Name');
    fireEvent.change(name, { target: { value: 'Updated operator' } });
    expect((dialog.getByRole('checkbox', { name: 'Warehouse' }) as HTMLInputElement).checked).toBe(true);
    // Neither the email nor the password changes, so the caller's own password is not asked for
    expect(dialog.queryByLabelText('Your current password')).toBeNull();
    fireEvent.submit(name.closest('form')!);
    await waitFor(() =>
      expect(body(fetch, '/private/users')).toEqual({
        id: 8,
        login: 'operator',
        name: 'Updated operator',
        email: 'op@example.org',
        userRole: { id: 7 },
        allDevicesAvailable: false,
        allConfigAvailable: false,
        groups: [{ id: 9 }],
        configurations: [{ id: 4 }],
      }),
    );
    await settled();
  });

  it('names the new password’s eye for its field on an edit', async () => {
    open();
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const field = (await dialog.findByLabelText('New password')) as HTMLInputElement;
    expect(field.type).toBe('password');
    expect(dialog.queryByRole('button', { name: 'Show password' })).toBeNull();
    fireEvent.click(dialog.getByRole('button', { name: 'Show new password' }));
    expect(field.type).toBe('text');
    expect(dialog.getByRole('button', { name: 'Show password confirmation' })).toBeTruthy();
    await settled();
  });

  it('closes an untouched account on Escape, and asks first once a field is edited', async () => {
    open();
    await rowAction('operator', 'Edit');
    let dialog = await screen.findByRole('dialog');
    await within(dialog).findByLabelText('Name');
    await settled();
    fireEvent.keyDown(dialog, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    await rowAction('operator', 'Edit');
    dialog = await screen.findByRole('dialog');
    fireEvent.change(await within(dialog).findByLabelText('Name'), { target: { value: 'Updated operator' } });
    fireEvent.keyDown(dialog, { key: 'Escape' });
    expect(await screen.findByRole('alertdialog', { name: 'Discard changes?' })).toBeTruthy();
    await settled();
  });

  it('refuses mismatching passwords without sending a write', async () => {
    const fetch = open();
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const login = await dialog.findByLabelText('Login');
    fireEvent.change(login, { target: { value: 'new' } });
    fireEvent.change(dialog.getByLabelText('Password'), { target: { value: 'password1' } });
    fireEvent.change(dialog.getByLabelText('Confirm password'), { target: { value: 'password2' } });
    expect(dialog.getByRole('button', { name: 'Save user' })).toHaveProperty('disabled', true);
    fireEvent.submit(login.closest('form')!);
    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'The passwords do not match.');
    expect(body(fetch, '/private/users')).toBeUndefined();
  });

  it('marks a new account’s too-short password once the field is left or Enter is pressed', async () => {
    open();
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const password = await dialog.findByLabelText('Password');
    const rule = () => dialog.getByText('At least 8 characters').closest('li')?.className;
    fireEvent.change(password, { target: { value: 'short' } });
    expect(rule()).toBe('is-idle');
    fireEvent.blur(password);
    expect(rule()).toBe('is-alert');

    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
    fireEvent.click(await newUserButton());
    const again = within(await screen.findByRole('dialog'));
    const fresh = await again.findByLabelText('Password');
    fireEvent.change(fresh, { target: { value: 'short' } });
    expect(again.getByText('At least 8 characters').closest('li')?.className).toBe('is-idle');
    fireEvent.keyDown(fresh, { key: 'Enter' });
    expect(again.getByText('At least 8 characters').closest('li')?.className).toBe('is-alert');
    await settled();
  });

  it('applies Change password’s minimum length to a new account’s password', async () => {
    const fetch = open();
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const login = await dialog.findByLabelText('Login');
    fireEvent.change(login, { target: { value: 'new' } });
    chooseOption(dialog.getByLabelText('Role'), { value: '7' });
    fireEvent.change(dialog.getByLabelText('Password'), { target: { value: 'short' } });
    fireEvent.change(dialog.getByLabelText('Confirm password'), { target: { value: 'short' } });
    expect(dialog.getByText('At least 8 characters')).toBeTruthy();
    expect(dialog.getByRole('button', { name: 'Save user' })).toHaveProperty('disabled', true);
    fireEvent.submit(login.closest('form')!);
    expect(await dialog.findByRole('alert')).toHaveProperty(
      'textContent',
      'Use a password of at least 8 characters.',
    );
    expect(body(fetch, '/private/users')).toBeUndefined();
  });

  it('starts a new account with no access until it is chosen', async () => {
    open();
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const all = (await dialog.findByRole('checkbox', { name: 'All device groups' })) as HTMLInputElement;
    expect(all.checked).toBe(false);
    expect(all.disabled).toBe(false);
    expect((dialog.getByRole('checkbox', { name: 'All configurations' }) as HTMLInputElement).checked).toBe(false);
    expect((dialog.getByRole('checkbox', { name: 'Warehouse' }) as HTMLInputElement).checked).toBe(false);
  });

  it('offers a limited admin only the access they have, and never a checked box they cannot clear', async () => {
    const limited: AuthUser = { ...ROLES.admin, allDevicesAvailable: false, allConfigAvailable: false };
    open({ user: limited, current: limited });
    fireEvent.click(await newUserButton());
    const dialog = within(await screen.findByRole('dialog'));
    const all = (await dialog.findByRole('checkbox', { name: 'All device groups' })) as HTMLInputElement;
    expect(all.checked).toBe(false);
    expect(all.disabled).toBe(true);
    expect((dialog.getByRole('checkbox', { name: 'All configurations' }) as HTMLInputElement).disabled).toBe(true);
    expect(dialog.getAllByText('Your own access is limited, so you can give only what you have.')).toHaveLength(2);
    // Their own groups and configurations stay open to choose
    expect((dialog.getByRole('checkbox', { name: 'Warehouse' }) as HTMLInputElement).disabled).toBe(false);
  });

  it('lets a limited admin check a stored "All" again within the same edit', async () => {
    const limited: AuthUser = { ...ROLES.admin, allDevicesAvailable: false, allConfigAvailable: false };
    const wide: ManagedUser = { ...account, allDevicesAvailable: true };
    const fetch = open({ user: limited, current: limited, others: [wide] });
    const original = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) =>
      String(input).endsWith('/users/8')
        ? Promise.resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: wide })))
        : original(input, init),
    );
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const all = (await dialog.findByRole('checkbox', { name: 'All device groups' })) as HTMLInputElement;
    await waitFor(() => expect(all.checked).toBe(true));
    fireEvent.click(all);
    expect(all.checked).toBe(false);
    expect(all.disabled).toBe(false);
    fireEvent.click(all);
    expect(all.checked).toBe(true);
    // Configurations were never "All": still not the limited admin's to give
    expect((dialog.getByRole('checkbox', { name: 'All configurations' }) as HTMLInputElement).disabled).toBe(true);
  });

  it('opens the editor when the caller’s own access can’t be read', async () => {
    const fetch = open();
    await screen.findByRole('button', { name: 'More actions for operator' });
    const original = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) =>
      String(input).endsWith('/users/current')
        ? Promise.resolve(new Response('', { status: 500 }))
        : original(input, init),
    );
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    expect(await dialog.findByLabelText('Name')).toBeTruthy();
    expect((dialog.getByRole('checkbox', { name: 'Warehouse' }) as HTMLInputElement).checked).toBe(true);
  });

  it('asks for the caller’s own password to create an account', async () => {
    const fetch = open();
    const { dialog, form } = await fillNewUser();
    const save = dialog.getByRole('button', { name: 'Save user' });
    expect(dialog.getByText('Needed to create an account.')).toBeTruthy();
    expect(save).toHaveProperty('disabled', true);
    fireEvent.submit(form);
    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'Enter your current password.');
    expect(body(fetch, '/private/users')).toBeUndefined();

    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    expect(save).toHaveProperty('disabled', false);
    fireEvent.submit(form);
    await waitFor(() => expect(body(fetch, '/private/users')?.oldPassword).toBe(MY_SECRET_MD5));
    expect(await screen.findByText('User saved')).toBeTruthy();
    await settled();
  });

  it('asks for the caller’s own password to change another account’s email or password', async () => {
    const fetch = open();
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const email = await dialog.findByLabelText('Email');
    fireEvent.change(email, { target: { value: 'new@example.org' } });
    expect(dialog.getByLabelText('Your current password')).toBeTruthy();
    expect(dialog.getByText('Needed to change another account’s email or password.')).toBeTruthy();
    // Back to the stored address: nothing to confirm
    fireEvent.change(email, { target: { value: ' op@example.org ' } });
    expect(dialog.queryByLabelText('Your current password')).toBeNull();
    fireEvent.change(dialog.getByLabelText('New password'), { target: { value: 'password' } });
    fireEvent.change(dialog.getByLabelText('Confirm password'), { target: { value: 'password' } });
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.submit(email.closest('form')!);
    await waitFor(() =>
      expect(body(fetch, '/private/users')).toMatchObject({ newPassword: PASSWORD_MD5, oldPassword: MY_SECRET_MD5 }),
    );
    expect(await screen.findByText('User saved')).toBeTruthy();
    await settled();
  });

  it('says plainly when the caller’s own password is wrong or the change is beyond their access', async () => {
    const fetch = open();
    const { dialog, form } = await fillNewUser();
    refuseWrites(fetch, 'error.password.wrong');
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: 'not-it' } });
    fireEvent.submit(form);
    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'Your current password is not correct.');

    refuseWrites(fetch, 'error.permission.denied');
    fireEvent.submit(form);
    await waitFor(() =>
      expect(dialog.getByRole('alert').textContent).toBe(
        'Not allowed. You can give only the access you have, and change only accounts within your own access.',
      ),
    );
  });

  it('says a save the server failed in words, not as the server’s key', async () => {
    const fetch = open();
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const name = await dialog.findByLabelText('Name');
    refuseWrites(fetch, 'error.internal.server');
    fireEvent.submit(name.closest('form')!);
    expect(await dialog.findByRole('alert')).toHaveProperty(
      'textContent',
      'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.',
    );
  });

  it('asks for the caller’s own password when the server needs it for a change the form did not show', async () => {
    // Someone changed the account's email meanwhile, so this save would change it back
    const fetch = open();
    await rowAction('operator', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    const name = await dialog.findByLabelText('Name');
    refuseWrites(fetch, 'error.password.wrong');
    fireEvent.submit(name.closest('form')!);
    expect(await dialog.findByRole('alert')).toHaveProperty(
      'textContent',
      'Enter your current password to save this change.',
    );
    expect(dialog.getByLabelText('Your current password')).toBeTruthy();
  });

  it('asks for the caller’s own password to delete an account and sends it with the delete only', async () => {
    const fetch = open();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    const remove = dialog.getByRole('button', { name: 'Delete user' });
    expect(remove).toHaveProperty('disabled', true);
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    expect(remove).toHaveProperty('disabled', false);
    fireEvent.click(remove);
    await waitFor(() =>
      expect(body(fetch, '/private/users/other/8', 'DELETE')).toEqual({ oldPassword: MY_SECRET_MD5 }),
    );
    expect(await screen.findByText('User deleted')).toBeTruthy();
    await settled();
  });

  it('keeps a delete refused over the caller’s password open, with the reason', async () => {
    const fetch = open();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    refuseWrites(fetch, 'error.password.wrong');
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: 'not-it' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'Your current password is not correct.');
  });

  it('says why a change that needs the caller’s password is refused while signed in as another account', async () => {
    const fetch = open();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    refuseWrites(fetch, 'error.password.impersonated');
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await dialog.findByRole('alert')).toHaveProperty(
      'textContent',
      'You are signed in as another account, so this needs its owner. Sign in with your own account to do it.',
    );
  });

  it('marks the accounts the caller cannot administer and offers no action on them', async () => {
    const wider = { ...account, id: 13, login: 'fleet-lead', name: '', allDevicesAvailable: true, editable: false };
    open({ others: [account, wider] });
    const table = await screen.findByRole('table', { name: 'Users' });
    const row = (await within(table).findByText('fleet-lead')).closest('tr')!;
    expect(within(row).getByText('Beyond your access')).toBeTruthy();
    expect(within(row).queryByRole('button')).toBeNull();
    const own = within(table).getByText('operator').closest('tr')!;
    expect(within(own).queryByText('Beyond your access')).toBeNull();
  });

  it('shows each user as a stacked row where the table does not fit: name, login and email, role and access', async () => {
    const lead = { ...account, id: 13, login: 'fleet-lead', name: '', email: 'lead@example.org', editable: false };
    narrowBox(358);
    open({ others: [account, lead] });
    const list = await screen.findByRole('list', { name: 'Users' });
    expect(screen.queryByRole('table', { name: 'Users' })).toBeNull();
    const [mine, operator, fleetLead] = within(list).getAllByRole('listitem');
    expect(within(mine).getByText('You')).toBeTruthy();
    expect(within(mine).getByText('myself · op@example.org')).toBeTruthy();
    expect(within(operator).getByText('operator · op@example.org')).toBeTruthy();
    expect(within(operator).getByText('Operators · Selected device groups · Selected configurations')).toBeTruthy();
    // Each row carries its actions, as the table row does; your own row has none.
    expect(within(operator).getByRole('button', { name: 'More actions for operator' })).toBeTruthy();
    expect(within(mine).queryByRole('button')).toBeNull();
    // No name: the login leads, and the second line is the email alone.
    expect(within(fleetLead).getAllByText(/fleet-lead/)).toHaveLength(1);
    expect(within(fleetLead).getByText('lead@example.org')).toBeTruthy();
    expect(within(fleetLead).getByText('Beyond your access')).toBeTruthy();
    expect(within(fleetLead).queryByRole('button')).toBeNull();
    fireEvent.click(fleetLead);
    await settled();
    expect(screen.queryByRole('dialog')).toBeNull();
    // The row is the target, as a table row is.
    fireEvent.click(within(operator).getByText('operator · op@example.org'));
    expect(await screen.findByRole('dialog', { name: 'Edit operator' })).toBeTruthy();
    await settled();
  });

  it('brings the table back once its box is as wide as the table needs', async () => {
    const resize = narrowBox(358);
    open();
    await screen.findByRole('list', { name: 'Users' });
    resize(599);
    expect(screen.getByRole('list', { name: 'Users' })).toBeTruthy();
    resize(600);
    expect(screen.getByRole('table', { name: 'Users' })).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Users' })).toBeNull();
    resize(420);
    expect(screen.getByRole('list', { name: 'Users' })).toBeTruthy();
    await settled();
  });

  it('says so in the stacked rows when a search matches no user', async () => {
    narrowBox(358);
    open();
    await screen.findByRole('list', { name: 'Users' });
    fireEvent.change(screen.getByRole('searchbox', { name: 'Search users' }), { target: { value: 'nobody' } });
    expect(await screen.findByText('No matching users')).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Users' })).toBeNull();
    await settled();
  });

  it('saves role permissions by ID and preserves the description', async () => {
    const fetch = open();
    fireEvent.click(await screen.findByRole('tab', { name: 'Roles' }));
    await rowAction('Operators', 'Edit');
    const dialog = within(await screen.findByRole('dialog'));
    fireEvent.click(dialog.getByRole('checkbox', { name: 'edit devices (edit_devices)' }));
    fireEvent.submit(dialog.getByLabelText('Role name').closest('form')!);
    await waitFor(() =>
      expect(body(fetch, '/private/roles')).toEqual({
        id: 7,
        name: 'Operators',
        description: 'Fleet operators',
        permissions: [{ id: 10 }, { id: 11 }],
      }),
    );
    await settled();
  });

  it('filters a new role’s permissions by the words it shows as well as the code, and says when none match', async () => {
    const fetch = open();
    await newUserButton();
    fireEvent.click(screen.getByRole('tab', { name: 'Roles' }));
    fireEvent.click(screen.getByRole('button', { name: 'New role' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'New role' }));
    const filter = dialog.getByRole('searchbox', { name: 'Filter permissions' });
    const listed = () => dialog.queryAllByRole('checkbox').map((c) => c.getAttribute('aria-label') ?? c.closest('label')?.textContent);
    expect(listed()).toEqual(['applications (applications)', 'edit devices (edit_devices)']);
    fireEvent.change(filter, { target: { value: 'edit devices' } });
    expect(listed()).toEqual(['edit devices (edit_devices)']);
    fireEvent.change(filter, { target: { value: 'edit_dev' } });
    expect(listed()).toEqual(['edit devices (edit_devices)']);
    fireEvent.change(filter, { target: { value: 'reboot' } });
    expect(listed()).toEqual([]);
    expect(dialog.getByText('No permissions match “reboot”.')).toBeTruthy();
    fireEvent.change(filter, { target: { value: '' } });
    fireEvent.change(dialog.getByLabelText('Role name'), { target: { value: 'Auditors' } });
    fireEvent.click(dialog.getByRole('checkbox', { name: 'applications (applications)' }));
    fireEvent.submit(dialog.getByLabelText('Role name').closest('form')!);
    await waitFor(() =>
      expect(body(fetch, '/private/roles')).toEqual({ name: 'Auditors', description: '', permissions: [{ id: 10 }] }),
    );
    await settled();
  });

  it('says plainly when the server offers no permissions, with no filter box to type into', async () => {
    open({ permissions: [] });
    await newUserButton();
    fireEvent.click(screen.getByRole('tab', { name: 'Roles' }));
    fireEvent.click(screen.getByRole('button', { name: 'New role' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'New role' }));
    expect(dialog.getByText('The server sent no permissions to choose from. Reload the page to ask again.')).toBeTruthy();
    expect(dialog.queryByRole('searchbox')).toBeNull();
    expect(dialog.queryAllByRole('checkbox')).toEqual([]);
    await settled();
  });

  it('keeps a refused role deletion open and explains that the role is still assigned', async () => {
    const fetch = open();
    fireEvent.click(await screen.findByRole('tab', { name: 'Roles' }));
    const original = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) =>
      init?.method === 'DELETE'
        ? Promise.resolve(
            new Response(
              JSON.stringify({
                status: 'ERROR',
                message: 'error.role.in.use',
                data: null,
              }),
            ),
          )
        : original(input, init),
    );
    await rowAction('Operators', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    fireEvent.click(dialog.getByRole('button', { name: 'Delete role' }));
    expect(await dialog.findByRole('alert')).toHaveProperty(
      'textContent',
      'This role is assigned to users. Assign them another role before deleting it.',
    );
    // The page behind the open dialog is hidden from assistive tech (aria-hidden), so look past that.
    expect(screen.getByRole('table', { name: 'Roles', hidden: true }).textContent).toContain('Operators');
  });

  it('after deleting a user, focus moves to the next row, not to the page', async () => {
    const packer: ManagedUser = { ...account, id: 21, login: 'packer', name: 'Packer' };
    const others = [account, packer];
    const fetch = open({ others });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      // The server forgets the account: the reload after the delete no longer lists it.
      if (init?.method === 'DELETE') others.splice(0, 1);
      return base(input, init);
    });
    await screen.findByRole('button', { name: 'More actions for operator' }, { timeout: 10_000 });
    await settled();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await screen.findByText('User deleted')).toBeTruthy();
    const row = (await screen.findByRole('button', { name: 'More actions for packer' })).closest('tr')!;
    expect(screen.queryByRole('button', { name: 'More actions for operator' })).toBeNull();
    await waitFor(() => expect(row.contains(document.activeElement)).toBe(true));
    await settled();
  });

  it('after a delete refused over the caller’s password and then retried, focus still moves to the next row', async () => {
    const packer: ManagedUser = { ...account, id: 21, login: 'packer', name: 'Packer' };
    const others = [account, packer];
    const fetch = open({ others });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (init?.method === 'DELETE') {
        if (JSON.parse(String(init.body)).oldPassword !== MY_SECRET_MD5)
          return new Response(JSON.stringify({ status: 'ERROR', message: 'error.password.wrong', data: null }));
        others.splice(0, 1);
      }
      return base(input, init);
    });
    await screen.findByRole('button', { name: 'More actions for operator' }, { timeout: 10_000 });
    await settled();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    const password = dialog.getByLabelText('Your current password');
    fireEvent.change(password, { target: { value: 'not-it' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await dialog.findByRole('alert')).toHaveProperty('textContent', 'Your current password is not correct.');
    fireEvent.change(password, { target: { value: MY_SECRET } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await screen.findByText('User deleted')).toBeTruthy();
    const row = (await screen.findByRole('button', { name: 'More actions for packer' })).closest('tr')!;
    await waitFor(() => expect(row.contains(document.activeElement)).toBe(true));
    await settled();
  });

  it('a cancelled delete clears the caller’s password, and focus returns to the row’s "…"', async () => {
    open();
    await screen.findByRole('button', { name: 'More actions for operator' }, { timeout: 10_000 });
    await settled();
    await rowAction('operator', 'Delete');
    let dialog = within(await screen.findByRole('alertdialog'));
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
    const more = screen.getByRole('button', { name: 'More actions for operator' });
    await waitFor(() => expect(document.activeElement).toBe(more));
    await rowAction('operator', 'Delete');
    dialog = within(await screen.findByRole('alertdialog'));
    expect(dialog.getByLabelText('Your current password')).toHaveProperty('value', '');
    expect(dialog.getByRole('button', { name: 'Delete user' })).toHaveProperty('disabled', true);
    await settled();
  });

  it('a deleted user leaves the list at once, even when the reload after it fails', async () => {
    const packer: ManagedUser = { ...account, id: 21, login: 'packer', name: 'Packer' };
    const fetch = open({ others: [account, packer] });
    const base = fetch.getMockImplementation()!;
    let deleted = false;
    fetch.mockImplementation(async (input, init) => {
      if (init?.method === 'DELETE') deleted = true;
      else if (deleted && String(input).includes('/users/all')) return new Response('', { status: 500 });
      return base(input, init);
    });
    await screen.findByRole('button', { name: 'More actions for operator' }, { timeout: 10_000 });
    await settled();
    await rowAction('operator', 'Delete');
    const dialog = within(await screen.findByRole('alertdialog'));
    fireEvent.change(dialog.getByLabelText('Your current password'), { target: { value: MY_SECRET } });
    fireEvent.click(dialog.getByRole('button', { name: 'Delete user' }));
    expect(await screen.findByText('User deleted')).toBeTruthy();
    await settled();
    expect(screen.getByText(/Couldn.t load users and roles/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'More actions for operator' })).toBeNull();
    const row = screen.getByRole('button', { name: 'More actions for packer' }).closest('tr')!;
    await waitFor(() => expect(row.contains(document.activeElement)).toBe(true));
  });
});
