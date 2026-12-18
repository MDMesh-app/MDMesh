// The activity wording on the Overview feed and the device's Activity tab: a command result names its command and
// step (from the device's command history), kiosk exit and return have labels, and the Overview shows an event's own
// detail, never the device's description in its place. Rendered through the real routes, against a stubbed API.
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { chooseOption } from '../test/select';

const LOAD = { timeout: 10_000 };
const NOW = Date.now();
const MIN = 60_000;
const DEVICES = [{ id: 1, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: NOW }];
const EVENTS = [
  { id: 1, type: 'commandResult', ts: NOW - 1 * MIN, detail: '1234:done' },
  { id: 2, type: 'commandResult', ts: NOW - 2 * MIN, detail: '1300:failed' },
  { id: 3, type: 'kioskExit', ts: NOW - 3 * MIN, detail: 'exited on-device' },
  { id: 4, type: 'boot', ts: NOW - 4 * MIN, detail: null },
  { id: 5, type: 'kioskReturn', ts: NOW - 5 * MIN, detail: 'returned on-device' },
];
const COMMANDS = [
  { id: 1234, type: 'device.lock', status: 'done', completedAt: NOW - MIN },
  { id: 1300, type: 'app.install', status: 'failed', subject: 'com.acme.scan', detail: 'checksum mismatch', completedAt: NOW - 2 * MIN },
];

function api(path: string, init?: RequestInit): unknown {
  const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
  if (p === '/devices/search') return { devices: { items: DEVICES, totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
  if (p === '/devices/number/WH-1') return DEVICES[0];
  if (p === '/configurations/search') return [{ id: 3, name: 'Warehouse' }];
  if (p === '/configurations/3') return { id: 3, name: 'Warehouse', kioskMode: false };
  if (p.endsWith('/syncSummary')) return [{ configurationId: 3, total: 1, inSync: 1, outOfSync: 0, unsupported: 0, neverSeen: 0, deferred: 0 }];
  if (p === '/agent/v1/devices/WH-1/events') return EVENTS;
  if (p === '/agent/v1/devices/WH-1/commands' && init?.method !== 'POST') return COMMANDS;
  if (p.endsWith('/locations')) return [];
  return null;
}

afterEach(() => vi.restoreAllMocks());

/** `minutes` later, the tab comes back into view: a refresh, a full one from 5 minutes on (useOverviewData). */
function returnLater(minutes: number) {
  vi.spyOn(Date, 'now').mockReturnValue(NOW + minutes * MIN);
  act(() => void document.dispatchEvent(new Event('visibilitychange')));
}

/** The API stub with the command histories held until `release()`; `calls(part)` counts requests to a path. */
function holdHistories() {
  const fetch = stubApi(api);
  const base = fetch.getMockImplementation()!;
  let release = () => {};
  let held = new Promise<void>((r) => (release = r));
  fetch.mockImplementation(async (input, init) => {
    if (String(input).includes('/commands')) await held;
    return base(input, init);
  });
  return {
    release: () => release(),
    /** Hold the next histories too. */
    hold: () => (held = new Promise<void>((r) => (release = r))),
    calls: (part: string) => fetch.mock.calls.filter(([p]) => String(p).includes(part)).length,
  };
}

describe('activity wording', () => {
  it('Overview: names the command and its result, labels kiosk exit and return, never shows the description', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/' });
    const feed = within(await screen.findByRole('list', { name: 'Recent activity' }, LOAD));
    await feed.findByText('Lock: done', undefined, LOAD);
    const rows = feed.getAllByRole('listitem').map((li) => li.textContent ?? '');
    expect(rows[0]).toContain('WH-1 ran a command Lock: done');
    expect(rows[1]).toContain('Install app: failed · com.acme.scan · checksum mismatch');
    expect(rows[2]).toContain('WH-1 left kiosk mode With the exit PIN, on the device');
    expect(rows[4]).toContain('WH-1 returned to kiosk mode From the device');
    expect(rows.some((r) => r.includes('Front desk'))).toBe(false);
    expect(rows.some((r) => r.includes('1234') || r.includes('kioskExit'))).toBe(false);
    await settled();
  });

  it('Overview: the feed shows in full before the command histories come, and names the commands once they do', async () => {
    const fetch = stubApi(api);
    const base = fetch.getMockImplementation()!;
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/commands')) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/' });
    const feed = within(await screen.findByRole('list', { name: 'Recent activity' }, LOAD));
    await feed.findByText('Command #1234: done', undefined, LOAD);
    expect(feed.getByText('Command #1300: failed')).toBeTruthy();
    expect(feed.getAllByRole('listitem').length).toBe(5);
    expect(feed.getByText('With the exit PIN, on the device')).toBeTruthy();
    release();
    await feed.findByText('Lock: done', undefined, LOAD);
    await settled();
  });

  it('Overview: a full refresh keeps the command names while the histories reload (no flicker)', async () => {
    const api_ = holdHistories();
    renderInConsole(<AppRoutes />, { path: '/' });
    api_.release();
    const feed = within(await screen.findByRole('list', { name: 'Recent activity' }, LOAD));
    await feed.findByText('Lock: done', undefined, LOAD);
    await settled();

    api_.hold();
    const events = api_.calls('/events');
    returnLater(6);
    await waitFor(() => expect(api_.calls('/events')).toBeGreaterThan(events), LOAD);
    await waitFor(() => expect(api_.calls('/commands')).toBe(2), LOAD); // the new feed asked for the history again
    expect(feed.getByText('Lock: done')).toBeTruthy();
    expect(feed.queryByText('Command #1234: done')).toBeNull();
    api_.release();
    await settled();
    expect(feed.getByText('Lock: done')).toBeTruthy();
  });

  it('Overview: a light refresh while the histories load doesn’t drop them', async () => {
    const api_ = holdHistories();
    renderInConsole(<AppRoutes />, { path: '/' });
    const feed = within(await screen.findByRole('list', { name: 'Recent activity' }, LOAD));
    await feed.findByText('Command #1234: done', undefined, LOAD);

    const lists = api_.calls('/devices/search');
    returnLater(2);
    await waitFor(() => expect(api_.calls('/devices/search')).toBeGreaterThan(lists), LOAD);
    api_.release();
    await feed.findByText('Lock: done', undefined, LOAD);
    await settled();
  });

  it('device Activity tab: the same wording', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const list = within(await screen.findByRole('list', { name: 'Device events' }, LOAD));
    await waitFor(() => expect(list.getByText('Lock: done')).toBeTruthy(), LOAD);
    expect(list.getByText('Install app: failed · com.acme.scan · checksum mismatch')).toBeTruthy();
    expect(list.getByText('Left kiosk mode')).toBeTruthy();
    expect(list.getByText('Returned to kiosk mode')).toBeTruthy();
    // The raw type is in a row's details only, never on the row.
    expect(list.queryByRole('button', { name: /kioskExit/ })).toBeNull();
    await settled();
  });
});

describe('device Events: search, kinds, details, paging', () => {
  /** The Activity tab of WH-1 with `events` (the default five), its list and its rows' visible lines. */
  async function openEvents(events: unknown[] = EVENTS) {
    const own = (path: string) => new URL(path, 'http://console').pathname.endsWith('/WH-1/events');
    stubApi((path, init) => (own(path) ? events : api(path, init)));
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const list = await screen.findByRole('list', { name: 'Device events' }, LOAD);
    await within(list).findByText('Lock: done', undefined, LOAD);
    await settled();
    return list;
  }
  const rows = () =>
    within(screen.getByRole('list', { name: 'Device events' }))
      .getAllByRole('button')
      .map((b) => b.textContent ?? '');

  it('searches the label, the detail and the raw type, and says how many match', async () => {
    await openEvents();
    const search = screen.getByRole('searchbox', { name: 'Search events' });
    fireEvent.change(search, { target: { value: 'kiosk mode' } });
    expect(rows().map((r) => r.slice(0, 15))).toEqual(['Left kiosk mode', 'Returned to kio']);
    expect(screen.getByText('2 of 5 events')).toBeTruthy();
    fireEvent.change(search, { target: { value: 'CHECKSUM' } });
    expect(rows()).toHaveLength(1);
    fireEvent.change(search, { target: { value: 'commandResult' } });
    expect(rows()).toHaveLength(2);
    fireEvent.change(search, { target: { value: 'nothing like it' } });
    expect(screen.queryByRole('list', { name: 'Device events' })).toBeNull();
    expect(screen.getByRole('status').textContent).toBe('No events match.');
  });

  it('filters by kind: Problems has the failed command, Kiosk exit and return, Network & power the boot', async () => {
    await openEvents();
    const kind = screen.getByRole('combobox', { name: 'Kind' });
    chooseOption(kind, 'Problems');
    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('Install app: failed');
    chooseOption(kind, 'Kiosk');
    expect(rows()).toHaveLength(2);
    chooseOption(kind, 'Network & power');
    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('Boot');
    chooseOption(kind, 'All');
    expect(rows()).toHaveLength(5);
  });

  it('opens a row in place: its exact device-clock time, raw type and detail, and its command', async () => {
    const list = within(await openEvents());
    const row = list.getByRole('button', { name: /Install app: failed/ });
    const more = document.getElementById(row.getAttribute('aria-controls')!)!;
    expect(row.getAttribute('aria-expanded')).toBe('false');
    expect(more.getAttribute('aria-hidden')).toBe('true');
    fireEvent.click(row);
    expect(row.getAttribute('aria-expanded')).toBe('true');
    expect(more.getAttribute('aria-hidden')).toBeNull();
    const facts = within(more);
    expect(facts.getByText(/:\d\d:\d\d.* · device clock$/)).toBeTruthy(); // seconds, then the zone
    expect(facts.getByText('commandResult')).toBeTruthy();
    expect(facts.getByText('1300:failed')).toBeTruthy();
    expect(facts.getByText(/^Install app #1300 · /)).toBeTruthy();
    expect(facts.getByText('checksum mismatch')).toBeTruthy();
    fireEvent.click(row);
    expect(more.getAttribute('aria-hidden')).toBe('true');
  });

  it('shows 50 at a time, and says when the server sent only its newest 200', async () => {
    const boot = (i: number) => ({ id: 100 + i, type: 'boot', ts: NOW - (i + 6) * MIN, detail: null });
    const many = Array.from({ length: 200 }, (_, i) => boot(i));
    await openEvents([...EVENTS, ...many].slice(0, 200));
    expect(rows()).toHaveLength(50);
    expect(screen.queryByText(/newest 200/)).toBeNull();
    for (const n of [100, 150, 200]) {
      fireEvent.click(screen.getByRole('button', { name: 'Show more' }));
      expect(rows()).toHaveLength(n);
    }
    expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
    expect(screen.getByText('Showing the newest 200 events. Older ones aren’t loaded.')).toBeTruthy();
  });

  it('has no Show more or newest-200 line for a short history', async () => {
    await openEvents();
    expect(rows()).toHaveLength(5);
    expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
    expect(screen.queryByText(/newest/)).toBeNull();
  });
});
