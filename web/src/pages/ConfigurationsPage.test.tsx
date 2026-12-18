// The Configurations list: cards, "New configuration" creating directly unless there are templates to choose
// from (K7), and the Delete confirmation naming its verb. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const WAREHOUSE = { id: 7, name: 'Warehouse', description: 'Scanners and shared handhelds', kioskMode: false };
const TEMPLATE = { id: 2, name: 'MIUI (Xiaomi Redmi)', kioskMode: false };
const LOBBY = { id: 8, name: 'Lobby', kioskMode: false };

const UNUSED = { configurationId: 7, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 };
const NO_DEVICES = [UNUSED];

/**
 * Renders the list page; `configs` null: the list answers a 500 (an HTML page, as a proxy in front would).
 * `sync` is the sync summary's answer (default: no device uses Warehouse). `listed` and `synced` hold the list's and
 * the device counts' answers until they resolve.
 */
function open(
  configs: Array<Record<string, unknown>> | null,
  { listed = Promise.resolve(), sync = NO_DEVICES as unknown, synced = Promise.resolve() } = {},
) {
  let list = configs ?? [];
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    if (init?.method === 'DELETE') {
      // The server forgets it: the reload after a delete no longer lists it.
      const id = Number(p.split('/').pop());
      list = list.filter((c) => c.id !== id);
      return null;
    }
    if (p === '/private/configurations/search') return list;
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
  renderInConsole(<AppRoutes />, { path: '/configurations' });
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

  it('shows a failed load under the header, before the toolbar, as the other list pages do', async () => {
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

  it.each([
    ['3 devices', { total: 3, inSync: 3 }, 'Move 3 devices first', '/devices?config=7'],
    ['wiped devices only', { wiped: 2 }, 'Move 2 devices first', '/devices?status=wiped&config=7'],
  ])('offers no delete while %s use it: it links to them instead', async (_, counts, title, href) => {
    const fetch = open([WAREHOUSE], { sync: [{ ...UNUSED, ...counts }] });
    await screen.findByRole('link', { name: 'Warehouse' });
    await loaded();
    const more = screen.getByRole('button', { name: 'More for Warehouse' });
    fireEvent.keyDown(more, { key: 'Enter' });
    fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Delete' }));
    const dialog = within(await screen.findByRole('dialog', { name: title }));
    expect(dialog.queryByRole('button', { name: 'Delete configuration' })).toBeNull();
    expect(dialog.getByRole('link', { name: 'Show the devices' }).getAttribute('href')).toBe(href);
    // The footer's Close (the header has an icon one too).
    fireEvent.click(dialog.getAllByRole('button', { name: 'Close' }).find((b) => b.textContent === 'Close')!);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(fetch.mock.calls.some(([, init]) => init?.method === 'DELETE')).toBe(false);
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
});
