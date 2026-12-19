// Sorting Devices, and the look it keeps: table and cards share one default (needs attention first, then the most
// recently seen); a header sorts, again reverses; the Sort picker under Filter goes back; the sort, view and page size
// are saved per signed-in user (data/useSavedView.ts), and the URL's view wins over the saved one. A table too wide
// for its box leaves out Android, then Last seen, then becomes cards, each back once the box has the room again.
// Rendered through the real routes, against a stubbed API.
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthUser } from '../api/auth';
import { AppRoutes } from '../App';
import { savedViewKey } from '../data/useSavedView';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';
import { narrowBox } from '../test/layout';
import { chooseOption, selectValue } from '../test/select';

const LOAD = { timeout: 10_000 };
const SLOW = 20_000;
const NOW = Date.now();
const MIN = 60_000;
// Zulu is out of sync (needs attention) and seen longest ago; Bravo was seen last.
const DEVICES = [
  { id: 1, number: 'D-1', description: 'Zulu', configurationId: 3, lastUpdate: NOW - 20 * MIN },
  { id: 2, number: 'D-2', description: 'Bravo', lastUpdate: NOW },
  { id: 3, number: 'D-3', description: 'Charlie', lastUpdate: NOW - 5 * MIN },
];

function api(path: string): unknown {
  const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
  if (p === '/devices/search') {
    return { devices: { items: DEVICES, totalItemsCount: DEVICES.length }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
  }
  if (p === '/configurations/search') return [{ id: 3, name: 'Warehouse' }];
  if (p === '/agent/v1/configurations/syncSummary') {
    return [{ configurationId: 3, total: 1, inSync: 0, outOfSync: 1, unsupported: 0, neverSeen: 0, deferred: 0 }];
  }
  if (p.endsWith('/configStatus')) {
    return { configurationId: 3, currentRevision: 'b', appliedRevision: 'a', inSync: false, supported: true, lastCommand: { id: 5, status: 'done' } };
  }
  return null;
}

async function open(path = '/devices', user = ROLES.admin) {
  stubApi(api);
  renderInConsole(<AppRoutes />, { path, user });
  await main().findAllByText('Bravo', {}, LOAD);
  await settled();
}

const main = () => within(screen.getByRole('main'));
/** Device names in the order the table rows, or the cards, show them. */
const order = () =>
  main()
    .getAllByRole('link', { name: /Zulu|Bravo|Charlie/ })
    .map((a) => /Zulu|Bravo|Charlie/.exec(a.textContent ?? '')?.[0]);
const isCards = () => main().queryByRole('table', { name: 'Devices' }) === null;
const filterButton = () => main().getByRole('button', { name: /^Filter/ });
const sortPicker = () => {
  fireEvent.click(filterButton());
  return screen.getByRole('combobox', { name: 'Sort' });
};

afterEach(() => vi.restoreAllMocks());

const saved = (user: AuthUser) => JSON.parse(localStorage.getItem(savedViewKey(user.id, 'devices')) ?? 'null') as unknown;

/** Another tab of this browser signs in as `user`: AuthProvider hears it through the `storage` event. */
function otherTabSignsIn(user: AuthUser) {
  localStorage.setItem('hmdm.admin.user', JSON.stringify(user));
  act(() => window.dispatchEvent(new StorageEvent('storage', { key: 'hmdm.admin.user', newValue: JSON.stringify(user) })));
}

describe('sorting Devices', () => {
  it.each([
    ['the table', '/devices'],
    ['the cards', '/devices?view=cards'],
  ])('%s list needs attention first, then the most recently seen, under the toolbar’s Needs attention strip', async (_view, path) => {
    await open(path);
    expect(order()).toEqual(['Zulu', 'Bravo', 'Charlie']);
    // The strip comes after the toolbar, so the toolbar stays where it was while the list loaded.
    const strip = main().getByRole('region', { name: 'Needs attention' });
    const search = main().getByRole('searchbox', { name: 'Search devices' });
    expect(search.compareDocumentPosition(strip) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  }, SLOW);

  it('a header sorts, a second click reverses, and the Sort picker goes back; the Filter button counts the sort', async () => {
    await open();
    expect(filterButton().getAttribute('aria-label')).toBe('Filter');
    fireEvent.click(main().getByRole('button', { name: 'Device' }));
    expect(order()).toEqual(['Bravo', 'Charlie', 'Zulu']);
    fireEvent.click(main().getByRole('button', { name: /Device/ }));
    expect(order()).toEqual(['Zulu', 'Charlie', 'Bravo']);
    expect(filterButton().getAttribute('aria-label')).toBe('Filter, sorted by Name, reversed');
    expect(filterButton().textContent).toBe('Filter1');

    const picker = sortPicker();
    expect(picker.textContent).toBe('Name, reversed');
    chooseOption(picker, 'Needs attention first');
    expect(order()).toEqual(['Zulu', 'Bravo', 'Charlie']);
    expect(filterButton().getAttribute('aria-label')).toBe('Filter');
    expect(filterButton().textContent).toBe('Filter');
  }, SLOW);

  it('saves the sort, view and page size per user; the URL’s view wins; the default sort saves as none', async () => {
    await open();
    fireEvent.click(main().getByRole('button', { name: 'Device' }));
    chooseOption(main().getByRole('combobox', { name: 'Rows per page' }), '50');
    fireEvent.click(main().getByRole('radio', { name: /Cards/ }));
    cleanup();

    // The same user, later: cards, sorted by name.
    await open();
    expect(isCards()).toBe(true);
    expect(order()).toEqual(['Bravo', 'Charlie', 'Zulu']);
    cleanup();

    // A link to the table wins over the saved cards, and keeps the saved sort and page size.
    await open('/devices?view=table');
    expect(isCards()).toBe(false);
    expect(order()).toEqual(['Bravo', 'Charlie', 'Zulu']);
    expect(selectValue(main().getByRole('combobox', { name: 'Rows per page' }))).toBe('50');
    // Back to the default sort: nothing saved for it.
    chooseOption(sortPicker(), 'Needs attention first');
    expect(JSON.parse(localStorage.getItem(savedViewKey(ROLES.admin.id, 'devices')) ?? '{}')).toEqual({
      sort: null,
      view: 'cards',
      pageSize: 50,
    });
    cleanup();

    // Another user in the same browser starts from the defaults.
    await open('/devices', ROLES.user);
    expect(isCards()).toBe(false);
    expect(order()).toEqual(['Zulu', 'Bravo', 'Charlie']);
  }, 40_000);

  it('ignores saved data it can’t read', async () => {
    localStorage.setItem(savedViewKey(ROLES.admin.id, 'devices'), '{"sort":{"key":5},"view":"grid","pageSize":7}');
    await open();
    expect(isCards()).toBe(false);
    expect(order()).toEqual(['Zulu', 'Bravo', 'Charlie']);
    expect(selectValue(main().getByRole('combobox', { name: 'Rows per page' }))).toBe('10');
    cleanup();

    localStorage.setItem(savedViewKey(ROLES.admin.id, 'devices'), 'not json');
    await open();
    expect(isCards()).toBe(false);
  }, SLOW);

  it('moves the old shared view into the first user’s saved look, once', async () => {
    localStorage.setItem('mdmesh-v2-devices-view', 'cards');
    localStorage.setItem('mdmesh-v2-devices-page-size', '50');
    await open();
    expect(isCards()).toBe(true);
    expect(saved(ROLES.admin)).toEqual({ sort: null, view: 'cards', pageSize: 50 });
    expect(localStorage.getItem('mdmesh-v2-devices-view')).toBeNull();
    expect(localStorage.getItem('mdmesh-v2-devices-page-size')).toBeNull();
    cleanup();

    // Another user of this browser starts from the defaults, not from the old shared view.
    await open('/devices', ROLES.user);
    expect(isCards()).toBe(false);
  }, SLOW);

  it('keeps the old shared view when saving it under the user’s key fails', async () => {
    localStorage.setItem('mdmesh-v2-devices-view', 'cards');
    const setItem = Storage.prototype.setItem;
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(function (this: Storage, key: string, value: string) {
      if (key.startsWith('mdmesh-view:')) throw new DOMException('full', 'QuotaExceededError');
      setItem.call(this, key, value);
    });
    const uncaught: unknown[] = [];
    const onError = (e: ErrorEvent) => {
      uncaught.push(e.error);
      e.preventDefault();
    };
    window.addEventListener('error', onError);
    await open();
    window.removeEventListener('error', onError);
    expect(isCards()).toBe(true);
    expect(localStorage.getItem('mdmesh-v2-devices-view')).toBe('cards');
    expect(localStorage.getItem(savedViewKey(ROLES.admin.id, 'devices'))).toBeNull();
    expect(uncaught).toEqual([]);
  }, SLOW);

  it('a change keeps what another tab saved for the other fields', async () => {
    await open();
    // Another tab, open alongside, sorts by name.
    localStorage.setItem(savedViewKey(ROLES.admin.id, 'devices'), JSON.stringify({ sort: { key: 'name', dir: 'ascending' }, view: 'table', pageSize: 10 }));
    fireEvent.click(main().getByRole('radio', { name: /Cards/ }));
    expect(saved(ROLES.admin)).toEqual({ sort: { key: 'name', dir: 'ascending' }, view: 'cards', pageSize: 10 });
  }, SLOW);

  it('another tab signing in as someone else shows their look, and saves under their name', async () => {
    await open();
    fireEvent.click(main().getByRole('button', { name: 'Device' }));
    expect(saved(ROLES.admin)).toEqual({ sort: { key: 'name', dir: 'ascending' }, view: 'table', pageSize: 10 });

    otherTabSignsIn(ROLES.user);
    await settled();
    expect(await main().findAllByText('Bravo', {}, LOAD)).toBeTruthy();
    expect(order()).toEqual(['Zulu', 'Bravo', 'Charlie']);
    fireEvent.click(main().getByRole('button', { name: 'Android' }));
    expect(saved(ROLES.user)).toMatchObject({ sort: { key: 'android' } });
    expect(saved(ROLES.admin)).toEqual({ sort: { key: 'name', dir: 'ascending' }, view: 'table', pageSize: 10 });
  }, SLOW);

  it('still sorts when storage refuses writes', async () => {
    await open();
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError');
    });
    const uncaught: unknown[] = [];
    const onError = (e: ErrorEvent) => {
      uncaught.push(e.error);
      e.preventDefault();
    };
    window.addEventListener('error', onError);
    fireEvent.click(main().getByRole('button', { name: 'Device' }));
    window.removeEventListener('error', onError);
    expect(order()).toEqual(['Bravo', 'Charlie', 'Zulu']);
    expect(uncaught).toEqual([]);
  }, SLOW);
});

describe('the Needs attention strip', () => {
  it('stays on screen while a search reloads the list and asks the sync check again', async () => {
    await open();
    const strip = () => main().queryByRole('region', { name: 'Needs attention' });
    expect(strip()).not.toBeNull();
    fireEvent.change(main().getByRole('searchbox', { name: 'Search devices' }), { target: { value: 'Zu' } });
    await waitFor(() => expect(main().getByRole('region', { name: 'Device list' }).getAttribute('aria-busy')).toBe('true'), LOAD);
    expect(strip()).not.toBeNull();
    await settled();
    expect(strip()).not.toBeNull();
  }, SLOW);
});

describe('the Devices table in a box too narrow for it', () => {
  /** The table needs 100 px a column (the checkbox and the actions count too): 700 with all seven. */
  const byColumns = (wrap: HTMLElement) => 100 * wrap.querySelectorAll('thead th').length;
  const headers = () =>
    main()
      .getAllByRole('columnheader')
      .map((th) => th.textContent?.replace(/[↑↓]/g, '').trim())
      .filter(Boolean);
  const viewSwitch = () => main().queryByRole('radiogroup', { name: 'View' });

  it('leaves out Android, then Last seen, by what fits, and keeps each row’s actions', async () => {
    const resize = narrowBox(650, byColumns);
    await open();
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Last seen', 'Actions']);
    expect(main().getAllByRole('button', { name: /^More actions for/ })).toHaveLength(3);
    resize(560);
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Actions']);
    // Back one step once the box holds what the table needed with Last seen (600), not before Android's 700.
    resize(599);
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Actions']);
    resize(640);
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Last seen', 'Actions']);
    resize(700);
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Android', 'Last seen', 'Actions']);
  }, SLOW);

  it('becomes cards, with no Table switch, where even that doesn’t fit, and a table again with room', async () => {
    const resize = narrowBox(700, byColumns);
    await open();
    expect(viewSwitch()).toBeTruthy();
    resize(450);
    expect(isCards()).toBe(true);
    expect(viewSwitch()).toBeNull();
    // Still the user's choice: nothing was saved by the box being narrow.
    expect(saved(ROLES.admin)).toBeNull();
    resize(700);
    expect(isCards()).toBe(false);
    expect(headers()).toEqual(['Device', 'Status', 'Configuration', 'Android', 'Last seen', 'Actions']);
    expect(viewSwitch()).toBeTruthy();
  }, SLOW);
});
