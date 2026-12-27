// The Configurations list: cards, "New configuration" creating directly unless there are templates to choose
// from (K7), and the Delete confirmation naming its verb and what still uses the configuration. Rendered through the
// real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import type { AuthUser } from '../api/auth';
import { renderInConsole, role, ROLES, settled, stubApi } from '../test/console';
import { chooseOption } from '../test/select';

const WAREHOUSE = { id: 7, name: 'Warehouse', description: 'Scanners and shared handhelds', kioskMode: false };
const TEMPLATE = { id: 2, name: 'MIUI (Xiaomi Redmi)', kioskMode: false };
const LOBBY = { id: 8, name: 'Lobby', kioskMode: false };

const NO_DEVICES = [{ configurationId: 7, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 }];

/**
 * Renders the list page; `configs` null: the list answers a 500 (an HTML page, as a proxy in front would).
 * `sync` is the sync summary's answer (default: no device uses Warehouse). `listed` and `synced` hold the list's and
 * the device counts' answers until they resolve. `answer` answers first (a path it knows, or undefined to go on), and
 * `user` is signed in.
 */
function open(
  configs: Array<Record<string, unknown>> | null,
  {
    listed = Promise.resolve(),
    sync = NO_DEVICES as unknown,
    synced = Promise.resolve(),
    answer = (() => undefined) as (p: string, init?: RequestInit) => unknown,
    user = ROLES.superAdmin as AuthUser,
  } = {},
) {
  let list = configs ?? [];
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    const answered = answer(p, init);
    if (answered !== undefined) return answered;
    if (init?.method === 'DELETE') {
      // The server forgets it: the reload after a delete no longer lists it.
      const id = Number(p.split('/').pop());
      list = list.filter((c) => c.id !== id);
      return null;
    }
    if (p === '/private/configurations/search' || p === '/private/configurations/list') return list;
    if (p.startsWith('/private/configurations/applications/')) return [];
    if (p === '/private/configurations/7') return { ...WAREHOUSE, extensions: {} };
    if (p === '/private/configurations/2') return { ...TEMPLATE, extensions: {} };
    if (p === '/private/agent/v1/configurations/syncSummary') return sync;
    if (p.startsWith('/private/applications/search')) return [];
    return null;
  });
  const base = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) => {
    if (String(input).includes('/configurations/search')) {
      await listed;
      if (!configs) return new Response('<html>Internal Server Error</html>', { status: 500 });
    }
    if (String(input).includes('/syncSummary')) await synced;
    return base(input, init);
  });
  renderInConsole(<AppRoutes />, { path: '/configurations', user });
  return fetch;
}

/** The page has finished loading: every call answered, no placeholder left. */
const loaded = () => settled();

/** Opens `name`'s "…" from the keyboard and picks Delete; returns the trigger and the confirmation dialog. */
async function askDelete(name: string) {
  const more = screen.getByRole('button', { name: `More for ${name}` });
  more.focus();
  fireEvent.keyDown(more, { key: 'Enter' });
  fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Delete' }));
  return { more, dialog: within(await screen.findByRole('alertdialog', { name: 'Delete configuration?' })) };
}

describe('configurations list', () => {
  it('says why the list didn’t load, in words and without the HTTP status', async () => {
    // The 500 is in place before the page renders: swapped in after, it can lose the race with the first request.
    open(null);
    const alert = await screen.findByRole('alert');
    expect(alert.querySelector('.v2-errorstate__text')?.textContent).toBe(
      'Couldn’t load configurations. The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.',
    );
    expect(alert.textContent).not.toMatch(/HTTP|500/);
    await settled();
  });

  it('lists configurations as cards, with their description and actions', async () => {
    open([WAREHOUSE]);
    const list = await screen.findByRole('list', { name: 'Configurations' });
    await loaded();
    const card = within(within(list).getByRole('article', { name: 'Warehouse' }));
    expect(card.getByText('Scanners and shared handhelds')).toBeTruthy();
    expect(card.getByRole('link', { name: /Edit/ }).getAttribute('href')).toBe('/configurations/7');
    expect(card.getByRole('button', { name: /Duplicate/ })).toBeTruthy();
    expect(card.getByRole('button', { name: 'More for Warehouse' })).toBeTruthy();
  });

  it('lists custom configurations by how many devices use them, then the built-ins; an unused one draws no bar', async () => {
    const used = (configurationId: number, total: number) => ({ configurationId, total, inSync: total, outOfSync: 0, unsupported: 0, neverSeen: 0 });
    let counted = () => {};
    const fetch = open([TEMPLATE, LOBBY, WAREHOUSE, { id: 9, name: 'Annex', kioskMode: false }], {
      sync: [used(2, 4), used(7, 3), used(9, 3)],
      synced: new Promise<void>((r) => (counted = r)),
    });
    // The cards wait for the counts they are ordered by, so none moves once shown.
    await waitFor(() => expect(fetch.mock.calls.some(([input]) => String(input).includes('/syncSummary'))).toBe(true));
    expect(screen.queryByRole('list', { name: 'Configurations' })).toBeNull();
    counted();
    const list = await screen.findByRole('list', { name: 'Configurations' });
    await loaded();
    expect(within(list).getAllByRole('article').map((a) => a.getAttribute('aria-label'))).toEqual([
      'Annex',
      'Warehouse',
      'Lobby',
      'MIUI (Xiaomi Redmi)',
    ]);
    const bar = (name: string) => within(list).getByRole('article', { name }).querySelector('.v2-stack');
    expect(bar('Warehouse')).not.toBeNull();
    expect(bar('Lobby')).toBeNull();
    expect(within(within(list).getByRole('article', { name: 'Lobby' })).getByText('Not used by any device yet')).toBeTruthy();
  });

  it('shows the cards after 2s while the device counts haven’t answered', async () => {
    let counted = () => {};
    open([LOBBY, WAREHOUSE], { synced: new Promise<void>((r) => (counted = r)) });
    await screen.findByRole('status');
    expect(screen.queryByRole('list', { name: 'Configurations' })).toBeNull();
    const list = await screen.findByRole('list', { name: 'Configurations' }, { timeout: 4000 });
    expect(within(list).getAllByRole('article').map((a) => a.getAttribute('aria-label'))).toEqual(['Lobby', 'Warehouse']);
    counted();
    await loaded();
  });

  it('shows a failed load under the header, before the toolbar, as Devices does', async () => {
    open(null);
    const error = await screen.findByRole('alert');
    await loaded();
    const search = screen.getByRole('searchbox', { name: 'Search configurations' });
    expect(error.compareDocumentPosition(search) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('tags a kiosk configuration whose exit PIN predates the 6-to-12-digit rule, and no other', async () => {
    open([
      { ...WAREHOUSE, kioskMode: true, password: '4931' },
      { id: 8, name: 'Lobby', kioskMode: true, password: '482139' },
      { id: 9, name: 'Office', kioskMode: false, password: '4931' },
    ]);
    const list = await screen.findByRole('list', { name: 'Configurations' });
    await loaded();
    expect(within(within(list).getByRole('article', { name: 'Warehouse' })).getByText('Old PIN: set a new one')).toBeTruthy();
    expect(within(within(list).getByRole('article', { name: 'Lobby' })).queryByText(/Old PIN/)).toBeNull();
    expect(within(within(list).getByRole('article', { name: 'Office' })).queryByText(/Old PIN/)).toBeNull();
  });

  it('says what to do about a PIN in the tag itself, and shows the whole description', async () => {
    const description = 'Front desk tablets in the lobby, the café and the two meeting rooms on the first floor';
    open([
      { ...WAREHOUSE, kioskMode: true, password: '482139', defaultKioskPin: true, description },
      { id: 8, name: 'Lobby', kioskMode: true, password: '' },
    ]);
    const list = await screen.findByRole('list', { name: 'Configurations' });
    await loaded();
    const warehouse = within(within(list).getByRole('article', { name: 'Warehouse' }));
    const tag = warehouse.getByText('Default PIN: change it');
    // Not a hover-only tooltip on a focusable tag: the words are the whole message.
    expect(tag.closest('[tabindex="0"]')).toBeNull();
    expect(tag.getAttribute('aria-describedby')).toBeNull();
    expect(within(within(list).getByRole('article', { name: 'Lobby' })).getByText('No PIN: set one')).toBeTruthy();
    const shown = warehouse.getByText(description);
    expect(shown.hasAttribute('title')).toBe(false);
  });

  it('has no kind filter with one kind only', async () => {
    open([WAREHOUSE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    expect(screen.queryByRole('radiogroup', { name: 'Show' })).toBeNull();
  });

  it('shows All, Custom and Built-in with both kinds, and tags a template Built-in', async () => {
    open([WAREHOUSE, TEMPLATE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const show = screen.getByRole('radiogroup', { name: 'Show' });
    expect(within(show).getAllByRole('radio').map((r) => r.textContent)).toEqual(['All 2', 'Custom 1', 'Built-in 1']);
    expect(within(screen.getByRole('article', { name: 'MIUI (Xiaomi Redmi)' })).getByText('Built-in')).toBeTruthy();
  });

  it('shows each card action once: Edit and Duplicate in the footer, only Delete in the “…”', async () => {
    open([WAREHOUSE, TEMPLATE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    fireEvent.click(screen.getByRole('button', { name: 'More for Warehouse' }));
    const menu = within(await screen.findByRole('menu'));
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Delete']);
    // A built-in can't be deleted: its card has no menu at all (View and Duplicate to edit are its buttons).
    const builtIn = within(screen.getByRole('article', { name: 'MIUI (Xiaomi Redmi)' }));
    expect(builtIn.queryByRole('button', { name: /^More for/ })).toBeNull();
    expect(builtIn.getByRole('button', { name: 'Duplicate to edit' })).toBeTruthy();
  });

  it('a Duplicate under a name in use says what the rule is', async () => {
    const fetch = open([WAREHOUSE, LOBBY]);
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      String(input).includes('/configurations/copy')
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.duplicate.configuration', data: null }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          })
        : base(input, init),
    );
    const list = await screen.findByRole('list', { name: 'Configurations' });
    await loaded();
    fireEvent.click(within(within(list).getByRole('article', { name: 'Warehouse' })).getByRole('button', { name: 'Duplicate' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'Duplicate configuration' }));
    fireEvent.change(dialog.getByLabelText('New name'), { target: { value: 'lobby ' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Duplicate' }));
    expect(await dialog.findByText('Another configuration has this name. Names must differ in more than upper and lower case or spaces at either end.')).toBeTruthy();
    await loaded();
  });

  it('with no template, New configuration opens a blank one directly', async () => {
    open([WAREHOUSE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    fireEvent.click(screen.getByRole('button', { name: 'New configuration' }));
    expect(await screen.findByRole('button', { name: 'Create configuration' })).toBeTruthy();
    expect(screen.queryByRole('dialog')).toBeNull();
    await loaded();
  });

  it('New configuration waits for the list, so templates arriving late still get the chooser', async () => {
    let arrive = () => {};
    open([WAREHOUSE, TEMPLATE], { listed: new Promise<void>((r) => (arrive = r)) });
    const button = await screen.findByRole('button', { name: 'New configuration' });
    expect(button).toHaveProperty('disabled', true);
    fireEvent.click(button);
    expect(screen.queryByRole('button', { name: 'Create configuration' })).toBeNull();
    arrive();
    await waitFor(() => expect(button).toHaveProperty('disabled', false));
    fireEvent.click(button);
    expect(await screen.findByRole('dialog', { name: 'New configuration' })).toBeTruthy();
    await loaded();
  });

  it('with templates, New configuration asks where to start, then Create opens it', async () => {
    open([WAREHOUSE, TEMPLATE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    fireEvent.click(screen.getByRole('button', { name: 'New configuration' }));
    const dialog = await screen.findByRole('dialog', { name: 'New configuration' });
    expect(within(dialog).getByRole('radio', { name: /Blank configuration/ })).toHaveProperty('checked', true);
    fireEvent.click(within(dialog).getByRole('radio', { name: /Based on “MIUI/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Create' }));
    expect(await screen.findByText('Based on “MIUI (Xiaomi Redmi)”. Not saved yet.')).toBeTruthy();
    await loaded();
  });

  it('Delete, from the keyboard, confirms with “Delete configuration”; a cancel returns focus to the “…”', async () => {
    open([WAREHOUSE]);
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const { more, dialog } = await askDelete('Warehouse');
    expect(dialog.getByRole('button', { name: 'Delete configuration' })).toBeTruthy();
    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(more));
  });

  it('after a delete, focus moves to the next card, not to the page', async () => {
    open([WAREHOUSE, LOBBY]);
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const { dialog } = await askDelete('Warehouse');
    fireEvent.click(dialog.getByRole('button', { name: 'Delete configuration' }));
    await waitFor(() => expect(screen.queryByRole('article', { name: 'Warehouse' })).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('link', { name: 'Lobby' })));
    expect(await screen.findByText('Configuration deleted')).toBeTruthy();
    await loaded();
  });
  it('says devices still use a configuration the server won’t delete for that reason', async () => {
    const fetch = open([WAREHOUSE]);
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      init?.method === 'DELETE'
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.configuration.device.use', data: null }))
        : base(input, init),
    );
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const { dialog } = await askDelete('Warehouse');
    fireEvent.click(dialog.getByRole('button', { name: 'Delete configuration' }));
    expect(await screen.findByText('Devices still use this configuration.')).toBeTruthy();
    await loaded();
  });

  it('says in words why a Duplicate failed when the server answers with a key', async () => {
    const fetch = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/configurations/search') return [WAREHOUSE];
      if (p === '/private/agent/v1/configurations/syncSummary') return [];
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      String(input).includes('/configurations/copy')
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }))
        : base(input, init),
    );
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    const card = within(await screen.findByRole('article', { name: 'Warehouse' }));
    fireEvent.click(card.getByRole('button', { name: /Duplicate/ }));
    const dialog = within(await screen.findByRole('dialog', { name: 'Duplicate configuration' }));
    fireEvent.click(dialog.getByRole('button', { name: 'Duplicate' }));
    expect(
      await screen.findByText('The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.'),
    ).toBeTruthy();
    expect(screen.queryByText('error.internal.server')).toBeNull();
    await settled();
  });

  it('shows “Sync devices” in the card menu when edit_devices is granted and devices use the configuration', async () => {
    const syncPayloads: unknown[] = [];
    const used = (configurationId: number, total: number) => ({
      configurationId,
      total,
      inSync: total,
      outOfSync: 0,
      unsupported: 0,
      neverSeen: 0,
    });
    open([WAREHOUSE, TEMPLATE, LOBBY], {
      sync: [used(7, 3), used(2, 2), used(8, 0)],
      answer: (p, init) => {
        if (p === '/private/agent/v1/bulk/sync' && init?.method === 'POST') {
          syncPayloads.push(JSON.parse(String(init.body)));
          return { woken: 2, notConnected: 1, skipped: 0 };
        }
        return undefined;
      },
    });
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();

    // Custom config with devices has Sync devices + Delete.
    fireEvent.click(screen.getByRole('button', { name: 'More for Warehouse' }));
    const whMenu = within(await screen.findByRole('menu'));
    expect(whMenu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Sync devices', 'Delete']);
    fireEvent.click(whMenu.getByRole('menuitem', { name: 'Sync devices' }));

    expect(await screen.findByText('Sync requested')).toBeTruthy();
    expect(screen.getByText('Woke 2 devices; 1 not connected (syncs at next check-in).')).toBeTruthy();
    expect(syncPayloads).toEqual([{ configurationId: 7 }]);

    // Built-in template with devices has Sync devices only (no Delete).
    fireEvent.click(screen.getByRole('button', { name: 'More for MIUI (Xiaomi Redmi)' }));
    const tplMenu = within(await screen.findByRole('menu'));
    expect(tplMenu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Sync devices']);
    fireEvent.keyDown(tplMenu.getAllByRole('menuitem')[0], { key: 'Escape' });

    // Custom config with 0 devices has Delete only (no Sync devices).
    fireEvent.click(screen.getByRole('button', { name: 'More for Lobby' }));
    const lobbyMenu = within(await screen.findByRole('menu'));
    expect(lobbyMenu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Delete']);
    await loaded();
  });

  it('hides “Sync devices” from a user without edit_devices even when devices use the configuration', async () => {
    open([WAREHOUSE, TEMPLATE], {
      sync: [
        { configurationId: 7, total: 3, inSync: 3, outOfSync: 0, unsupported: 0, neverSeen: 0 },
        { configurationId: 2, total: 2, inSync: 2, outOfSync: 0, unsupported: 0, neverSeen: 0 },
      ],
      user: role(40, ['configurations', 'copy_config']),
    });
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();

    fireEvent.click(screen.getByRole('button', { name: 'More for Warehouse' }));
    const menu = within(await screen.findByRole('menu'));
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Delete']);
    expect(within(screen.getByRole('article', { name: 'MIUI (Xiaomi Redmi)' })).queryByRole('button', { name: /^More for/ })).toBeNull();
    await loaded();
  });
});

describe('the Delete dialog says what still uses the configuration', () => {
  const FREE = { devices: 0, wiped: 0, newDevices: false, codes: 0, codesUntil: null };
  const USAGE = '/private/configurations/7/usage';
  const deleteButton = (dialog: ReturnType<typeof within>) => dialog.getByRole('button', { name: 'Delete configuration' });

  /** Warehouse and Lobby listed, Warehouse used as `usage` says, its Delete dialog open. */
  async function ask(usage: object, user?: AuthUser, configs = [WAREHOUSE, LOBBY]) {
    let now = { ...FREE, ...usage };
    const fetch = open(configs, {
      answer: (p, init) => {
        if (p === USAGE) return now;
        if (p === '/private/settings/newDevices' && init?.method === 'PUT') {
          now = { ...now, newDevices: false };
          return null;
        }
        return undefined;
      },
      user,
    });
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const { dialog } = await askDelete('Warehouse');
    await loaded();
    /** What the server says uses it from now on. */
    const use = (u: object) => (now = { ...FREE, ...u });
    return { fetch, dialog, use };
  }

  it('devices: disables Delete and links to them on Devices', async () => {
    const { dialog } = await ask({ devices: 2 });
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    expect(dialog.getByText(/2 devices still use this configuration/)).toBeTruthy();
    expect(dialog.getByRole('link', { name: 'Show them on Devices' }).getAttribute('href')).toBe('/devices?config=7');
  });

  it('the configuration for new devices: someone with Settings access hands new devices to another one there', async () => {
    const { fetch, dialog } = await ask({ newDevices: true });
    expect(dialog.getByText(/New devices get this configuration/)).toBeTruthy();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    chooseOption(dialog.getByLabelText('Configuration for new devices'), 'Lobby');
    await waitFor(() => expect(deleteButton(dialog)).toHaveProperty('disabled', false));
    const put = fetch.mock.calls.find(([, init]) => init?.method === 'PUT');
    expect(JSON.parse(String(put?.[1]?.body))).toEqual({ configurationId: 8 });
    await loaded();
  });

  it('the configuration for new devices: None while codes use it says to clear it on Settings', async () => {
    const { fetch, dialog } = await ask({ newDevices: true });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      init?.method === 'PUT'
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.enrollment.default.codes', data: 1 }))
        : base(input, init),
    );
    chooseOption(dialog.getByLabelText('Configuration for new devices'), 'None (codes must name a configuration)');
    expect(await dialog.findByText(/Clear it on Settings → Enrollment/)).toBeTruthy();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    await loaded();
  });

  it('the configuration for new devices: says who may change it, and that it is the only one', async () => {
    const { dialog } = await ask({ newDevices: true }, ROLES.user, [WAREHOUSE]);
    expect(dialog.getByText('Someone with Settings access can change it.')).toBeTruthy();
    expect(dialog.getByText(/It is the only configuration: set Configuration for new devices to None/)).toBeTruthy();
    expect(dialog.queryByLabelText('Configuration for new devices')).toBeNull();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
  });

  it('codes that still work: someone who may enroll devices stops them with the delete', async () => {
    const { fetch, dialog } = await ask({ codes: 2, codesUntil: Date.now() + 3600_000 });
    expect(dialog.getByText(/^2 enrollment codes for this configuration still work, until /)).toBeTruthy();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    fireEvent.click(dialog.getByLabelText('Stop these codes'));
    fireEvent.click(deleteButton(dialog));
    expect(await screen.findByText('Configuration deleted')).toBeTruthy();
    const del = fetch.mock.calls.find(([, init]) => init?.method === 'DELETE');
    expect(String(del?.[0])).toMatch(/\/configurations\/7\?stopCodes=true$/);
    await loaded();
  });

  it('codes that still work: says who may stop them when this user may not', async () => {
    const { dialog } = await ask({ codes: 1, codesUntil: Date.now() + 3600_000 }, role(40, ['configurations', 'copy_config']));
    expect(dialog.getByText(/^1 enrollment code for this configuration still works/)).toBeTruthy();
    expect(dialog.getByText('Someone who can enroll devices can stop them on Enroll.')).toBeTruthy();
    expect(dialog.queryByLabelText('Stop these codes')).toBeNull();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
  });

  it('devices that are all wiped: the link opens the Wiped filter', async () => {
    const { dialog } = await ask({ devices: 1, wiped: 1 });
    expect(dialog.getByRole('link', { name: 'Show them on Devices' }).getAttribute('href')).toBe(
      '/devices?status=wiped&config=7',
    );
  });

  it('while new devices are being moved, the dialog waits and Delete doesn’t say it is deleting', async () => {
    const { fetch, dialog } = await ask({ newDevices: true });
    const base = fetch.getMockImplementation()!;
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    fetch.mockImplementation(async (input, init) => {
      if (init?.method === 'PUT') await held;
      return base(input, init);
    });
    const choice = dialog.getByLabelText('Configuration for new devices');
    choice.focus();
    chooseOption(choice, 'Lobby');
    await waitFor(() => expect(dialog.getByRole('button', { name: 'Cancel' })).toHaveProperty('disabled', true));
    expect(deleteButton(dialog).getAttribute('aria-disabled')).toBeNull();   // not pending: it isn't deleting
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    // The choice keeps focus (busy, not disabled) and takes no other one meanwhile.
    expect(choice.getAttribute('aria-busy')).toBe('true');
    expect(document.activeElement).toBe(choice);
    chooseOption(choice, 'None (codes must name a configuration)');
    release();
    await waitFor(() => expect(deleteButton(dialog)).toHaveProperty('disabled', false));
    await loaded();
    expect(fetch.mock.calls.filter(([, init]) => init?.method === 'PUT')).toHaveLength(1);
  });

  it('once new devices are moved, focus moves on to the dialog’s next control, not out of it', async () => {
    const { dialog } = await ask({ newDevices: true });
    const choice = dialog.getByLabelText('Configuration for new devices');
    choice.focus();
    chooseOption(choice, 'Lobby');
    await waitFor(() => expect(dialog.queryByLabelText('Configuration for new devices')).toBeNull());
    // Nothing left in the body: the footer's first, the safe Cancel, as when the dialog opens.
    await waitFor(() => expect(document.activeElement).toBe(dialog.getByRole('button', { name: 'Cancel' })));
    await loaded();
  });

  it('once new devices are moved, focus moves on to what still blocks the delete', async () => {
    const { dialog } = await ask({ newDevices: true, codes: 1, codesUntil: Date.now() + 3600_000 });
    const choice = dialog.getByLabelText('Configuration for new devices');
    choice.focus();
    chooseOption(choice, 'Lobby');
    await waitFor(() => expect(dialog.queryByLabelText('Configuration for new devices')).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(dialog.getByLabelText('Stop these codes')));
    await loaded();
  });

  it('a late answer for one configuration never shows in the next one’s dialog', async () => {
    const { fetch, dialog, use } = await ask({});
    const base = fetch.getMockImplementation()!;
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    use({ devices: 1 });
    fetch.mockImplementation(async (input, init) => {
      if (init?.method === 'DELETE') {
        return new Response(JSON.stringify({ status: 'ERROR', message: 'error.configuration.device.use', data: null }));
      }
      if (String(input).endsWith(USAGE)) await held;
      return base(input, init);
    });
    fireEvent.click(deleteButton(dialog));
    expect(await dialog.findByText('Devices still use this configuration.')).toBeTruthy();
    // Warehouse's usage is fetched again after the refusal; Lobby's dialog opens before it answers.
    fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    const lobby = (await askDelete('Lobby')).dialog;
    release();
    await loaded();
    expect(lobby.queryByText(/still uses? this configuration/)).toBeNull();
    expect(deleteButton(lobby)).toHaveProperty('disabled', false);
  });

  it('a refusal after the click stays in the dialog and says what uses it now', async () => {
    const { fetch, dialog, use } = await ask({});
    const base = fetch.getMockImplementation()!;
    // A device moved onto it after the dialog opened.
    use({ devices: 1 });
    fetch.mockImplementation(async (input, init) =>
      init?.method === 'DELETE'
        ? new Response(
            JSON.stringify({ status: 'ERROR', message: 'error.configuration.device.use', data: { ...FREE, devices: 1 } }),
          )
        : base(input, init),
    );
    fireEvent.click(deleteButton(dialog));
    expect(await dialog.findByText('Devices still use this configuration.')).toBeTruthy();
    expect(await dialog.findByText(/1 device still uses this configuration/)).toBeTruthy();
    expect(deleteButton(dialog)).toHaveProperty('disabled', true);
    expect(screen.getByRole('alertdialog')).toBeTruthy();
    await loaded();
  });
});
