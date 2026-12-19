// The Library's row actions: a role whose only entry is Remove from library keeps it in the row's "…" (a lone
// destructive action is never a bare button), and removing an app moves focus to the next row, not to the page. An app
// a configuration uses says where in place of Remove. A failed "Used in" is one line with Retry, not a reason per row.
// A table too wide for its box leaves out Version, then Checksum (a missing checksum then shows by the name); the
// Table / Cards choice is saved per user. The source tabs are one row across sources: a pressed tab keeps focus.
// Rendered through the real routes, against a stubbed API.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthUser } from '../api/auth';
import { AppRoutes } from '../App';
import { savedViewKey } from '../data/useSavedView';
import { renderInConsole, settled, stubApi } from '../test/console';
import { applyCssAt } from '../test/cssAt';
import { narrowBox } from '../test/layout';

const LOAD = { timeout: 10_000 };
const SCANNER = { id: 1, name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', type: 'app', url: 'https://cdn.example.com/scanner.apk', hasApkHash: true };
const LEGACY = { id: 2, name: 'Legacy', pkg: 'com.acme.legacy', version: '0.9', type: 'app', url: 'https://cdn.example.com/legacy.apk', hasApkHash: true };
/** A link with no SHA-256: devices refuse it, and the Library says so. */
const UNCHECKED = { ...LEGACY, hasApkHash: false };
/** A package as long as many real ones (54 characters). */
const LONG = { ...SCANNER, id: 3, name: 'Inspections', pkg: 'com.example.enterprise.fieldservice.inspections.mobile' };

/** May remove library records (edit_applications) but not set checksums or push to devices: Remove is its one entry. */
const REMOVER: AuthUser = {
  id: 40,
  login: 'remover',
  userRole: { id: 40, permissions: ['applications', 'edit_applications'].map((name) => ({ name })) },
};

afterEach(() => vi.restoreAllMocks());

const link = (id: number, configurationName: string) => ({ id, configurationId: id, configurationName });

/** `links(appId)`: the app's configuration links, as the server answers them; a throw fails that call. */
function open(links: (appId: number) => unknown = () => [], { path = '/apps', apps = [SCANNER, LEGACY] } = {}) {
  let library = apps;
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/applications/search') return library;
    if (p.startsWith('/applications/configurations/')) return links(Number(p.split('/').pop()));
    if (p === '/applications/1' && init?.method === 'DELETE') library = library.filter((a) => a.id !== 1);
    return null;
  });
  renderInConsole(<AppRoutes />, { path, user: REMOVER });
  return fetch;
}

const main = () => within(screen.getByRole('main'));

/** The Library has loaded: its rows, every row's Used in, and every call answered. */
async function loaded() {
  await main().findByText('com.acme.scanner', undefined, LOAD);
  await settled();
}

describe('Library row actions', () => {
  it('keeps a lone Remove from library in the row’s “…”, not as a button', async () => {
    open();
    await loaded();
    expect(main().queryByRole('button', { name: /^Remove from library/ })).toBeNull();
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    const menu = within(await screen.findByRole('menu'));
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Remove from library']);
  });

  it('after removing an app, focus moves to the next row; a cancel returns it to the “…”', async () => {
    open();
    await loaded();
    const more = main().getByRole('button', { name: 'More for Scanner' });
    const pick = async () => {
      more.focus();
      fireEvent.keyDown(more, { key: 'Enter' });
      fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' }));
      return within(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD));
    };

    fireEvent.click((await pick()).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(more));

    fireEvent.click((await pick()).getByRole('button', { name: 'Remove from library' }));
    await waitFor(() => expect(main().queryByText('com.acme.scanner')).toBeNull(), LOAD);
    const legacyRow = main().getByText('com.acme.legacy').closest('tr')!;
    await waitFor(() => expect(legacyRow.contains(document.activeElement)).toBe(true));
    expect(await screen.findByText('Removed from Library', undefined, LOAD)).toBeTruthy();
    await settled();
  });

  it('says a configuration still uses the app when the server won’t remove it for that reason', async () => {
    const fetch = open();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      init?.method === 'DELETE'
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.application.config.reference.exists', data: null }))
        : base(input, init),
    );
    await loaded();
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' }));
    const dialog = within(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD));
    fireEvent.click(dialog.getByRole('button', { name: 'Remove from library' }));
    expect(await screen.findByText('A configuration still uses this app.', undefined, LOAD)).toBeTruthy();
    await settled();
  });

  it.each([
    [[link(4, 'Field Ops')], 'Used in Field Ops: remove it there first'],
    [[link(4, 'Field Ops'), link(5, 'Front desk')], 'Used in Field Ops and Front desk: remove it there first'],
    [[link(4, 'Field Ops'), link(5, 'Front desk'), link(6, 'Kiosk')], 'Used in 3 configurations: remove it there first'],
  ])('an app a configuration uses says where under Remove, which the keys reach and which does nothing (%#)', async (used, text) => {
    open((id) => (id === 1 ? used : []));
    await loaded();
    const more = main().getByRole('button', { name: 'More for Scanner' });
    more.focus();
    fireEvent.keyDown(more, { key: 'Enter' });
    const item = within(await screen.findByRole('menu')).getByRole('menuitem');
    expect(item.textContent).toBe(`Remove from library${text}`);
    expect(within(item).getByText(text).className).toBe('v2-menu__reason');
    expect(item.getAttribute('aria-disabled')).toBe('true');
    // The keyboard lands on it, so the reason is read out, as it would not be from a disabled item.
    await waitFor(() => expect(document.activeElement).toBe(item));
    fireEvent.keyDown(item, { key: 'Enter' });
    fireEvent.click(item);
    await settled();
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(screen.getByRole('menu')).toBeTruthy();
  });
});

describe('Library “Used in” failing to load', () => {
  it('says so once above the table, and Retry loads it', async () => {
    let fail = true;
    open((id) => {
      if (fail) throw new Error('down');
      return id === 1 ? [link(4, 'Field Ops')] : [];
    });
    const alert = await main().findByRole('alert', undefined, LOAD);
    expect(alert.textContent).toContain('Couldn’t load which configurations use these apps.');
    expect(main().getAllByRole('alert')).toHaveLength(1);
    // Until it loads, Remove stays on offer: the server's own check still refuses an app in use.
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    expect(within(await screen.findByRole('menu')).getByRole('menuitem').getAttribute('aria-disabled')).toBeNull();
    fireEvent.keyDown(screen.getByRole('menu'), { key: 'Escape' });
    fail = false;
    const retry = within(alert).getByRole('button', { name: 'Retry' });
    retry.focus();
    fireEvent.click(retry);
    // The line stays while it asks again, so focus isn't dropped to the page.
    expect(within(alert).getByRole('button', { name: 'Retrying' })).toBe(retry);
    expect(document.activeElement).toBe(retry);
    expect(await main().findByText('Field Ops', undefined, LOAD)).toBeTruthy();
    await settled();
    expect(main().queryByRole('alert')).toBeNull();
  });
});

describe('Library cells', () => {
  it('lists every configuration an app is used in, with none behind a “+2”', async () => {
    const used = ['Front desk', 'Lobby', 'Warehouse', 'Café'].map((name, i) => link(i + 1, name));
    open((id) => (id === 1 ? used : []));
    await loaded();
    const row = main().getByText('com.acme.scanner').closest('tr')!;
    expect(within(row).getByText('Front desk, Lobby, Warehouse, Café')).toBeTruthy();
    expect(row.textContent).not.toContain('+2');
  });

  it('explains Verified on a tap, not only on hover', async () => {
    open();
    await loaded();
    const row = within(main().getByText('com.acme.scanner').closest('tr')!);
    const verified = row.getByRole('button', { name: 'Verified' });
    fireEvent.click(verified);
    expect((await screen.findByRole('tooltip')).textContent).toBe('Devices check the download against the stored SHA-256.');
    fireEvent.keyDown(verified, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });
});

describe('the Library in a box too narrow for its table', () => {
  /** The table needs 100 px a column (the actions count too): 600 with all six. */
  const byColumns = (wrap: HTMLElement) => 100 * wrap.querySelectorAll('thead th').length;
  const headers = () => main().getAllByRole('columnheader').map((th) => th.textContent);
  const row = (pkg: string) => main().getByText(pkg).closest('tr')!;

  it('leaves out Version, then Checksum, by what fits, and comes back with room', async () => {
    const resize = narrowBox(550, byColumns);
    open();
    await loaded();
    expect(headers()).toEqual(['App', 'Source', 'Checksum', 'Used in', 'Actions']);
    resize(450);
    expect(headers()).toEqual(['App', 'Source', 'Used in', 'Actions']);
    expect(within(row('com.acme.scanner')).getAllByRole('button', { name: 'More for Scanner' })).toHaveLength(1);
    resize(600);
    expect(headers()).toEqual(['App', 'Version', 'Source', 'Checksum', 'Used in', 'Actions']);
  });

  it('shows a missing checksum by the app’s name once Checksum is left out, and only then', async () => {
    const resize = narrowBox(600, byColumns);
    open(undefined, { apps: [SCANNER, UNCHECKED] });
    await loaded();
    const nameCell = () => row('com.acme.legacy').cells[0];
    expect(within(nameCell()).queryByRole('button', { name: 'Missing' })).toBeNull();
    expect(within(row('com.acme.legacy')).getByRole('button', { name: 'Missing' })).toBeTruthy();
    resize(450);
    const missing = within(nameCell()).getByRole('button', { name: 'Missing' });
    fireEvent.click(missing);
    expect((await screen.findByRole('tooltip')).textContent).toBe('Not hosted by MDMesh and no SHA-256: devices refuse to install it.');
    // A verified app gains nothing there.
    expect(within(row('com.acme.scanner').cells[0]).queryByRole('button')).toBeNull();
  });
});

describe('the Library’s Table / Cards switch', () => {
  const saved = () => JSON.parse(localStorage.getItem(savedViewKey(REMOVER.id, 'apps')) ?? 'null') as unknown;
  const isCards = () => main().queryByRole('table', { name: 'Library' }) === null;

  it('saves the choice per user, and a link’s ?view= wins over it', async () => {
    open();
    await loaded();
    expect(isCards()).toBe(false);
    fireEvent.click(main().getByRole('radio', { name: /Cards/ }));
    expect(isCards()).toBe(true);
    expect(main().getByRole('list', { name: 'Library' })).toBeTruthy();
    expect(saved()).toEqual({ view: 'cards' });
    cleanup();

    open();
    await loaded();
    expect(isCards()).toBe(true);
    cleanup();

    open(undefined, { path: '/apps?view=table' });
    await loaded();
    expect(isCards()).toBe(false);
    expect(saved()).toEqual({ view: 'cards' });
  });
});

describe('a long package name in the Library table', () => {
  const CSS = readFileSync(resolve(import.meta.dirname, 'AppsPage.css'), 'utf8');

  // On one line it would set the table's width: 54 characters leave no room at 1024, and the table becomes cards with
  // no way back. It wraps after its dots instead, never mid-word, and copies as the whole name.
  it('wraps after its dots, not as one unbreakable line', async () => {
    open(undefined, { apps: [SCANNER, LONG] });
    await loaded();
    document.body.classList.add('v2'); // as index.html sets it
    const sheet = applyCssAt(CSS, 1024);
    const pkg = main().getByText(LONG.pkg);
    expect(pkg.closest('table')).toBeTruthy();
    expect(pkg.querySelectorAll('wbr')).toHaveLength(5);
    expect([...pkg.childNodes].map((n) => n.textContent).filter(Boolean)).toEqual(['com.', 'example.', 'enterprise.', 'fieldservice.', 'inspections.', 'mobile']);
    expect(getComputedStyle(pkg).whiteSpace).not.toBe('nowrap');
    expect(getComputedStyle(pkg).overflowWrap).not.toBe('anywhere');
    sheet.remove();
    document.body.classList.remove('v2');
  });
});

describe('Source tabs', () => {
  it('keep focus on the pressed tab when the source changes', async () => {
    stubApi((path) => (new URL(path, 'http://console').pathname.endsWith('/applications/search') ? [SCANNER] : null));
    renderInConsole(<AppRoutes />, { path: '/apps' });
    await loaded();
    const sources = () => within(screen.getByRole('navigation', { name: 'App source' }));
    for (const name of [/^Custom APK/, /^F-Droid/, /^Library/]) {
      const tab = sources().getByRole('link', { name });
      tab.focus();
      fireEvent.click(tab);
      await waitFor(() => expect(sources().getByRole('link', { name }).getAttribute('aria-current')).toBe('page'), LOAD);
      expect(document.activeElement).toBe(sources().getByRole('link', { name }));
    }
    await settled();
  });
});
