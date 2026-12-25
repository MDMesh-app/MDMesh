// A number the console doesn't know shows as "—" or not at all, never as 0, and a check that can't run says so.
// Rendered through the real routes against a stubbed API, with some requests failing.
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { LANDING_WAIT_MS } from '../data/useLanding';
import { renderInConsole, settled, stubApi } from '../test/console';

const main = () => within(screen.getByRole('main'));

/** Answers like stubApi, except that requests whose path matches `fails` get the server's error answer. */
function stubFailing(fails: RegExp, data: (path: string) => unknown = () => null) {
  const fetch = stubApi(data);
  const base = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) =>
    fails.test(String(input))
      ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }))
      : base(input, init),
  );
  return fetch;
}

const statusCounts = () =>
  Array.from(screen.getByRole('radiogroup', { name: 'Status' }).querySelectorAll('.v2-seg__count')).map((c) => c.textContent);

describe('the Devices status counts', () => {
  it('show "—" when the list failed to load, not 0', async () => {
    stubFailing(/\/devices\/search/);
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('button', { name: 'Retry' });
    await settled();
    expect(statusCounts()).toEqual(['—', '—', '—', '—']);
  });

  it('still show "—", with the choices, while Retry is on its way', async () => {
    const fetch = stubFailing(/\/devices\/search/);
    renderInConsole(<AppRoutes />, { path: '/devices' });
    const retry = await main().findByRole('button', { name: 'Retry' });
    await settled();
    // The retry's answer is held until the page has been looked at.
    let answer = () => {};
    const failing = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) =>
      /\/devices\/search/.test(String(input))
        ? new Promise<Response>((resolve) => (answer = () => void failing(input, init).then(resolve)))
        : failing(input, init),
    );
    fireEvent.click(retry);

    await waitFor(() => expect(main().queryByRole('button', { name: 'Retry' })).toBeNull());
    expect(statusCounts()).toEqual(['—', '—', '—', '—']);
    expect(screen.getByRole('radiogroup', { name: 'View' })).toBeTruthy();
    answer();
    await settled();
  });

  it('with no devices at all, leave only the empty state: no status or view choices', async () => {
    stubApi((path) => (path.endsWith('/devices/search') ? { devices: { items: [], totalItemsCount: 0 }, configurations: {} } : null));
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByText('No devices yet');
    await settled();
    expect(screen.queryByRole('radiogroup', { name: 'Status' })).toBeNull();
    expect(screen.queryByRole('radiogroup', { name: 'View' })).toBeNull();
  });
});

/* ---- the configuration check behind Online and Needs attention ---- */

const LOAD = { timeout: 10_000 };
const SLOW = 20_000;
const MIN = 60_000;
/** Clean is in a configuration the summary calls clean; Drifted and Fine have to be asked; Gone is offline. */
const FLEET = [
  { id: 1, number: 'D-1', description: 'Clean', configurationId: 4, lastUpdate: Date.now() },
  { id: 2, number: 'D-2', description: 'Fine', configurationId: 3, lastUpdate: Date.now() - MIN },
  { id: 3, number: 'D-3', description: 'Drifted', configurationId: 3, lastUpdate: Date.now() - 2 * MIN },
  { id: 4, number: 'D-4', description: 'Gone', configurationId: 3, lastUpdate: Date.now() - 48 * 60 * MIN },
];
const row = (configurationId: number, total: number, outOfSync: number) => ({
  configurationId, total, inSync: total - outOfSync, outOfSync, unsupported: 0, neverSeen: 0, deferred: 0,
});

/**
 * The fleet's API. `hold` keeps matching answers back until release(), `fails` answers with an error; both can be set
 * later (holdNow, failNow). `drifted` says which devices answer "out of sync", `summary` what each configuration does.
 */
function fleetApi({ hold, fails, devices = () => FLEET, summary = () => [row(4, 1, 0), row(3, 3, 2)], drifted = (n) => n !== 'D-2' }: {
  hold?: RegExp; fails?: RegExp; devices?: () => typeof FLEET; summary?: () => ReturnType<typeof row>[]; drifted?: (number: string) => boolean;
} = {}) {
  const fetch = stubApi((path) => {
    if (path.includes('/devices/search'))
      return { devices: { items: devices(), totalItemsCount: devices().length }, configurations: { 3: { id: 3, name: 'Drift' }, 4: { id: 4, name: 'Steady' } } };
    if (path.includes('/syncSummary')) return summary();
    const asked = /\/([^/]+)\/configStatus/.exec(path)?.[1];
    if (asked) return { configurationId: 3, currentRevision: 'b', appliedRevision: drifted(asked) ? 'a' : 'b', inSync: !drifted(asked), supported: true, lastCommand: { id: 5, status: 'done' } };
    return null;
  });
  const base = fetch.getMockImplementation()!;
  const gate = { hold, fails, held: Promise.resolve(), release: () => {} };
  const close = () => void (gate.held = new Promise<void>((r) => (gate.release = r)));
  close();
  fetch.mockImplementation(async (input, init) => {
    const { held, fails: failing } = gate;
    // Answered as it was asked: what the server says later isn't in an answer it already owes.
    const answer = failing?.test(String(input))
      ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }))
      : await base(input, init);
    if (gate.hold?.test(String(input))) await held;
    return answer;
  });
  return {
    release: () => gate.release(),
    holdNow: (what: RegExp | undefined) => {
      gate.hold = what;
      close();
    },
    failNow: (what: RegExp | undefined) => void (gate.fails = what),
    /** Nothing asked from now on is held; returns the release of what is. */
    detach: () => {
      const { release } = gate;
      gate.hold = undefined;
      return release;
    },
  };
}

const names = () => main().getAllByRole('link', { name: /Clean|Fine|Drifted|Gone/ }).map((a) => /Clean|Fine|Drifted|Gone/.exec(a.textContent ?? '')?.[0]);
const strip = () => main().getByRole('region', { name: 'Needs attention' });
const noStrip = () => expect(main().queryByRole('region', { name: 'Needs attention' })).toBeNull();
const search = (value: string) => fireEvent.change(main().getByRole('searchbox', { name: 'Search devices' }), { target: { value } });
/** Resolves once the list has answered this search and everything it asked for is in. */
const searched = async (value: string, list: string[]) => {
  search(value);
  await waitFor(() => expect(main().queryAllByRole('link', { name: /Clean|Fine|Drifted|Gone/ })).toHaveLength(list.length), LOAD);
  await waitFor(() => expect(statusCounts()[0]).toBe(String(list.length)), LOAD);
  await settled();
  expect([...(list.length ? names() : [])].sort()).toEqual([...list].sort());
};
const legend = (label: string) => main().getByText(label, { selector: '.v2-fleet__label' }).parentElement!.textContent;

describe.each([
  ['the table', '/devices'],
  ['the cards', '/devices?view=cards'],
])('Devices, %s, before the per-device sync answers are in', (_view, path) => {
  it.each([
    ['the summary', /syncSummary/],
    ['the devices’ own answers', /configStatus/],
  ])('says Online and Needs attention aren’t known while %s is on its way, then fills in without moving a row', async (_what, hold) => {
    const api = fleetApi({ hold });
    renderInConsole(<AppRoutes />, { path });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    expect(statusCounts()).toEqual(['4', '—', '—', '1']);
    expect(main().queryByText(/online now/)).toBeNull();
    expect(strip().textContent).toBe('Checking which need attention');
    const before = names();
    expect(before).toEqual(['Clean', 'Fine', 'Drifted', 'Gone']);

    api.release();
    await settled();
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);
    expect(strip().textContent).toBe('1 needs attentionShow');
    expect(names()).toEqual(before);

    // What was found is a press away; the list is then laid out in full.
    fireEvent.click(within(strip()).getByRole('button', { name: 'Show' }));
    expect(names()).toEqual(['Drifted']);
    fireEvent.click(screen.getByRole('radio', { name: /^All/ }));
    expect(names()[0]).toBe('Drifted');
    expect(strip().textContent).toContain('1 out of sync');
  }, SLOW);
});

describe('Devices, when the sync check fails', () => {
  it('claims no healthy device and says it couldn’t check', async () => {
    fleetApi({ fails: /syncSummary|configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    expect(statusCounts()).toEqual(['4', '—', '—', '1']);
    expect(main().queryByText(/online now/)).toBeNull();
    expect(strip().textContent).toBe('Couldn’t check which need attention');
  }, SLOW);

  it('counts only the devices that answered when some of them didn’t', async () => {
    fleetApi({ fails: /D-3\/configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    expect(statusCounts()).toEqual(['4', '2+', '0+', '1']);
    expect(main().getByRole('button', { name: 'Not checked' })).toBeTruthy();
  }, SLOW);
});

describe('Devices, while a search asks again', () => {
  it('keeps what is known, and vouches for no device in a configuration it wasn’t asked about', async () => {
    let list = FLEET;
    const api = fleetApi({ devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);

    // Fine has moved to the configuration the old summary called clean.
    list = FLEET.map((d) => (d.id === 2 ? { ...d, configurationId: 4 } : d));
    api.holdNow(/syncSummary/);
    fireEvent.change(main().getByRole('searchbox', { name: 'Search devices' }), { target: { value: 'D' } });
    await waitFor(() => expect(statusCounts()).toEqual(['4', '1+', '1+', '1']), LOAD);
    expect(strip().textContent).toContain('1+ need attention');
    api.release();
    await settled();
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);
  }, SLOW);
});

describe('Devices, once it has shown on a fast server', () => {
  const inFull = () => {
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);
    expect(names()[0]).toBe('Drifted');
    expect(strip().textContent).toContain('1 out of sync');
  };

  it('lists problems first, with their reasons, after a failed load and Retry', async () => {
    const api = fleetApi({ fails: /devices\/search/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    const retry = await main().findByRole('button', { name: 'Retry' }, LOAD);
    await settled();
    api.failNow(undefined);
    fireEvent.click(retry);
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    inFull();
  }, SLOW);

  it('lists problems first again once a search with no match is cleared, and says nothing above an empty result', async () => {
    let list = FLEET;
    fleetApi({ devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    inFull();
    list = [];
    await searched('zzz', []);
    await searched('zzzy', []);
    noStrip();
    list = FLEET;
    await searched('', ['Clean', 'Fine', 'Drifted', 'Gone']);
    inFull();
  }, SLOW);

  it('keeps no line about the check after a search whose results aren’t in the last one', async () => {
    let list = [FLEET[0]];
    fleetApi({ devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Clean/ }, LOAD);
    await settled();
    noStrip();
    list = [FLEET[1]];
    await searched('Fine', ['Fine']);
    expect(statusCounts()).toEqual(['1', '1', '0', '0']);
    noStrip();
  }, SLOW);

  it('lists problems first, too, when a search was slower than the first load may be', async () => {
    let list = [FLEET[0]];
    const api = fleetApi({ devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Clean/ }, LOAD);
    await settled();
    list = FLEET.slice(1);
    api.holdNow(/configStatus/);
    search('D-');
    await waitFor(() => expect(statusCounts()[0]).toBe('3'), LOAD);
    await act(() => new Promise((r) => setTimeout(r, LANDING_WAIT_MS + 200)));
    expect(statusCounts()).toEqual(['3', '—', '—', '1']);
    expect(main().queryByText(/Couldn’t check/)).toBeNull();
    api.release();
    await settled();
    expect(names()[0]).toBe('Drifted');
    expect(strip().textContent).toContain('1 out of sync');
  }, SLOW);
});

describe('Devices, while a later search is still being answered', () => {
  it('moves no row for an answer that comes before the others', async () => {
    let list = [FLEET[0]];
    const api = fleetApi({ devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Clean/ }, LOAD);
    await settled();
    // Nothing is known of the new results. Drifted answers; Fine, seen after it, doesn't yet.
    list = FLEET.slice(1);
    api.holdNow(/D-2\/configStatus/);
    search('D-');
    const drifted = () => main().getByRole('link', { name: /Drifted/ }).closest('tr')!.textContent;
    await waitFor(() => expect(drifted()).toContain('Needs attention'), LOAD);
    expect(names()).toEqual(['Fine', 'Drifted', 'Gone']);
    api.release();
    await settled();
    expect(names()).toEqual(['Drifted', 'Fine', 'Gone']);
  }, SLOW);
});

describe('Devices, what a row says about a device that hasn’t answered', () => {
  const mark = (name: RegExp) => main().getByRole('link', { name }).closest('tr, li')!.querySelector('.v2-presence .v2-sdot')!.className;

  it.each([['the table', ''], ['the cards', '&view=cards']])('in %s: a neutral Online, and the Online filter says the check is running', async (_view, more) => {
    const api = fleetApi({ hold: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: `/devices?status=online${more}` });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    expect(names()).toEqual(['Clean', 'Fine', 'Drifted']);
    expect(mark(/Clean/)).toContain('v2-sdot--ok');
    expect(mark(/Fine/)).toContain('v2-sdot--idle');
    expect(mark(/Drifted/)).toContain('v2-sdot--idle');
    expect(strip().textContent).toBe('Checking which need attention');

    api.release();
    await settled();
    expect(names()).toEqual(['Clean', 'Fine']);
    expect(mark(/Fine/)).toContain('v2-sdot--ok');
  }, SLOW);

  it('names the filters so that a screen reader hears what "—" and "3+" mean', async () => {
    const api = fleetApi({ hold: /configStatus/, fails: /D-3\/configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    expect(screen.getByRole('radio', { name: 'Online, not known' })).toBeTruthy();
    api.release();
    await settled();
    expect(screen.getByRole('radio', { name: 'Online, at least 2' })).toBeTruthy();
    expect(screen.getByRole('radio', { name: 'Offline 1' })).toBeTruthy();
  }, SLOW);
});

describe('Devices, answers that fail or come late', () => {
  it('is still checking when the summary failed and the devices on screen are being asked', async () => {
    const api = fleetApi({ hold: /configStatus/, fails: /syncSummary/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    expect(strip().textContent).toBe('Checking which need attention');
    api.release();
    await settled();
    expect(statusCounts()).toEqual(['4', '1', '2', '1']);
  }, SLOW);

  it('announces a late answer in the line itself, so a selection’s count stays the page’s one status', async () => {
    const api = fleetApi({ devices: () => FLEET.slice(0, 2), hold: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Fine/ }, LOAD);
    await waitFor(() => expect(strip().textContent).toBe('Checking which need attention'), LOAD);
    api.release();
    await settled();
    expect(within(strip()).getByText('None need attention').getAttribute('aria-live')).toBe('polite');
    fireEvent.click(main().getByRole('checkbox', { name: 'Select D-1' }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toBe('1 selected'), LOAD);
  }, SLOW);

  it('says it couldn’t check when no online device’s answer came', async () => {
    fleetApi({ devices: () => FLEET.slice(1), fails: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    expect(statusCounts()).toEqual(['3', '—', '—', '1']);
    expect(strip().textContent).toBe('Couldn’t check which need attention');
  }, SLOW);

  it('forgets what it knew of a device when asking again fails', async () => {
    const api = fleetApi();
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    await settled();
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);
    api.failNow(/D-3\/configStatus/);
    search('D');
    await waitFor(() => expect(statusCounts()).toEqual(['4', '2+', '0+', '1']), LOAD);
    await settled();
    expect(strip().textContent).toBe('Not all devices were checked');
  }, SLOW);

  it('ignores a device’s answer to an earlier list’s question', async () => {
    let drifted = false;
    const api = fleetApi({ hold: /D-3\/configStatus/, drifted: (n) => n === 'D-3' && drifted });
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('link', { name: /Drifted/ }, LOAD);
    // Asked again: out of sync now. The first answer ("in sync") comes last.
    const releaseFirst = api.detach();
    drifted = true;
    search('D');
    await waitFor(() => expect(statusCounts()).toEqual(['4', '2', '1', '1']), LOAD);
    releaseFirst();
    await settled();
    expect(statusCounts()).toEqual(['4', '2', '1', '1']);
  }, SLOW);
});

describe('the Overview', () => {
  it.each([
    ['the summary', /syncSummary/],
    ['the devices’ own answers', /configStatus/],
  ])('says Online and Needs attention aren’t known while %s is on its way, and offers what it finds', async (_what, hold) => {
    const api = fleetApi({ hold });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    expect(legend('Online')).toBe('Online—');
    expect(legend('Needs attention')).toBe('Needs attention—');
    expect(legend('Offline')).toBe('Offline125%');
    expect(main().queryByText(/healthy/)).toBeNull();
    expect(names()).toEqual(['Gone']);

    api.release();
    await settled();
    expect(legend('Online')).toBe('Online250%');
    expect(legend('Needs attention')).toBe('Needs attention125%');
    expect(names()).toEqual(['Gone']);
    fireEvent.click(main().getByRole('button', { name: 'Show' }));
    expect(names()).toEqual(['Drifted', 'Gone']);
  }, SLOW);

  it('counts every device that checked in as online in the freshness card, checked or not', async () => {
    const api = fleetApi({ hold: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    const card = async () =>
      document.getElementById((await main().findByRole('button', { name: 'Live' }, LOAD)).getAttribute('aria-describedby')!)!.textContent;
    expect(await card()).toContain('4 loaded, 3 online');
    expect(await card()).toContain('Checking');
    api.release();
    await settled();
    expect(await card()).toContain('4 loaded, 3 online');
    expect(await card()).toContain('Complete');
  }, SLOW);

  it('says "All clear" once a late check has found nothing, and not before', async () => {
    const api = fleetApi({ hold: /syncSummary/, devices: () => [FLEET[0]] });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    expect(main().queryByText('All clear')).toBeNull();
    api.release();
    await settled();
    expect(main().getByText('All clear')).toBeTruthy();
    expect(main().queryByText('No online device needs attention')).toBeNull();
  }, SLOW);

  it('claims no healthy device when the sync check failed', async () => {
    fleetApi({ fails: /syncSummary/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Couldn’t check the online devices', {}, LOAD)).toBeTruthy();
    await settled();
    expect(legend('Online')).toBe('Online—');
    expect(legend('Needs attention')).toBe('Needs attention—');
    expect(main().queryByText(/healthy/)).toBeNull();
    expect(main().getByText('1 device is offline. Configuration sync could not be checked.')).toBeTruthy();
  }, SLOW);

  it('counts only the devices that answered when some of them didn’t', async () => {
    fleetApi({ fails: /D-3\/configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Not all online devices were checked', {}, LOAD)).toBeTruthy();
    await settled();
    expect(legend('Online')).toBe('Online2+');
    expect(legend('Needs attention')).toBe('Needs attention0+');
  }, SLOW);
});

describe('the Overview, asked again', () => {
  afterEach(() => vi.restoreAllMocks());
  /** The page's own refresh when its tab is shown again after more than a minute. */
  const nextRefresh = () => {
    const t = Date.now();
    vi.spyOn(Date, 'now').mockImplementation(() => t + 61_000);
    fireEvent(document, new Event('visibilitychange'));
  };
  const card = (name: string) => main().getByRole('region', { name });

  it('is checking, not failed, while Retry runs after a failed load', async () => {
    const api = fleetApi({ fails: /devices\/search/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    const retry = await main().findByRole('button', { name: 'Retry' }, LOAD);
    await settled();
    api.failNow(undefined);
    api.holdNow(/configStatus/);
    fireEvent.click(retry);
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    expect(main().queryByText(/could not be checked|Couldn’t check/)).toBeNull();
    api.release();
    await settled();
    expect(legend('Online')).toBe('Online250%');
  }, SLOW);

  it('keeps an earlier summary marked as one while Retry runs, until a new one comes', async () => {
    const api = fleetApi({ fails: /devices\/search/, summary: () => [row(4, 1, 0)] });
    renderInConsole(<AppRoutes />, { path: '/' });
    const retry = () => main().findByRole('button', { name: 'Retry' }, LOAD);
    const note = (text: string) => main().queryByText(text, { selector: '.v2-stat__note' });
    await retry();
    await settled();
    // The summary answered though the list didn't; then neither does.
    expect(note('All in sync')!.className).toContain('ok');
    api.failNow(/devices\/search|syncSummary/);
    fireEvent.click(await retry());
    await waitFor(() => expect(note('From the last check')).toBeTruthy(), LOAD);
    await settled();
    api.failNow(undefined);
    api.holdNow(/syncSummary/);
    fireEvent.click(await retry());
    await main().findByText('Steady', {}, LOAD);
    expect(note('From the last check')).toBeTruthy();
    expect(note('All in sync')!.className).not.toContain('ok');
    api.release();
    await settled();
    expect(note('From the last check')).toBeNull();
    expect(note('All in sync')!.className).toContain('ok');
  }, SLOW);

  it('lists problems first at once on a fast server', async () => {
    const api = fleetApi({ hold: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    // The list is in, and the rows wait a moment for the check.
    await main().findByText('Steady', {}, LOAD);
    expect(main().queryByRole('link', { name: /Gone/ })).toBeNull();
    api.release();
    await main().findByRole('link', { name: /Gone/ }, LOAD);
    expect(names()).toEqual(['Drifted', 'Gone']);
    await settled();
    expect(main().queryByRole('button', { name: 'Show' })).toBeNull();
  }, SLOW);

  it('lays problems out in full with the next refresh after the late answer, not with one before it', async () => {
    let list = FLEET;
    const api = fleetApi({ hold: /configStatus/, devices: () => list });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    list = [...FLEET, { ...FLEET[3], id: 5, number: 'D-5', description: 'Gone too' }];
    nextRefresh();
    await waitFor(() => expect(names()).toHaveLength(2), LOAD);
    api.release();
    await settled();
    expect(names()).not.toContain('Drifted');
    expect(main().getByRole('button', { name: 'Show' })).toBeTruthy();
    nextRefresh();
    await waitFor(() => expect(names()[0]).toBe('Drifted'), LOAD);
    await settled();
    expect(main().queryByRole('button', { name: 'Show' })).toBeNull();
  }, SLOW);

  it('shows nothing green after a check that failed, and says the numbers are from the last one', async () => {
    const api = fleetApi({ devices: () => FLEET.slice(0, 1), summary: () => [row(4, 1, 0)] });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('All in sync', { selector: '.v2-stat__note' }, LOAD)).toBeTruthy();
    await settled();
    expect(card('By configuration').querySelector('.v2-bar--ok, .is-ok')).toBeTruthy();
    api.failNow(/syncSummary/);
    nextRefresh();
    expect(await main().findByText('From the last check', {}, LOAD)).toBeTruthy();
    await settled();
    expect(legend('Online')).toBe('Online—');
    expect(main().getByLabelText('Fleet status').querySelector('.is-ok')).toBeNull();
    expect(card('By configuration').textContent).toContain('All in sync at the last check');
    expect(card('By configuration').querySelector('.v2-bar--ok, .is-ok')).toBeNull();
  }, SLOW);

  it('asks again about a device that has moved to another configuration', async () => {
    let list = FLEET;
    let drifted = ['D-3'];
    fleetApi({ devices: () => list, summary: () => [row(4, 1, 0), row(3, 3, 2), row(5, 1, 1)], drifted: (n) => drifted.includes(n) });
    renderInConsole(<AppRoutes />, { path: '/' });
    await waitFor(() => expect(legend('Needs attention')).toBe('Needs attention125%'), LOAD);
    await settled();
    // Fine was in sync; in its new configuration it isn't.
    list = FLEET.map((d) => (d.id === 2 ? { ...d, configurationId: 5 } : d));
    drifted = ['D-2', 'D-3'];
    nextRefresh();
    await waitFor(() => expect(legend('Needs attention')).toBe('Needs attention250%'), LOAD);
    await settled();
    expect(legend('Online')).toBe('Online125%');
  }, SLOW);

  it('ignores a device’s answer to an earlier refresh', async () => {
    let drifted = false;
    const api = fleetApi({ hold: /D-3\/configStatus/, drifted: (n) => n === 'D-3' && drifted });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    const releaseFirst = api.detach();
    drifted = true;
    nextRefresh();
    await waitFor(() => expect(legend('Needs attention')).toBe('Needs attention125%'), LOAD);
    releaseFirst();
    await settled();
    expect(legend('Needs attention')).toBe('Needs attention125%');
  }, SLOW);

  it('leaves the part of the bar it doesn’t know empty, not healthy', async () => {
    const api = fleetApi({ hold: /configStatus/ });
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Checking the online devices', {}, LOAD)).toBeTruthy();
    const segments = () => Array.from(main().getByRole('img', { name: /offline/ }).children, (c) => c.className);
    expect(segments()).toEqual([expect.stringContaining('idle'), expect.stringContaining('track')]);
    api.release();
    await settled();
    expect(segments()).toEqual([expect.stringContaining('ok'), expect.stringContaining('warn'), expect.stringContaining('idle')]);
  }, SLOW);
});

describe('a device’s own page', () => {
  it('says its configuration couldn’t be checked, with a neutral Online, when only that request fails', async () => {
    stubFailing(/configStatus/, (path) => {
      if (path.endsWith('/devices/search')) return { devices: { items: [FLEET[0]], totalItemsCount: 1 }, configurations: {} };
      if (path.endsWith('/devices/number/D-1')) return FLEET[0];
      if (path.endsWith('/D-1/state')) return { battery: 80, updatedAt: Date.now(), agentVersion: '0.1.0' };
      return /\/(events|commands|locations)(\?|$)/.test(path) ? [] : null;
    });
    renderInConsole(<AppRoutes />, { path: '/devices/D-1' });
    expect(await main().findByText(/configuration sync could not be checked/, {}, LOAD)).toBeTruthy();
    const presence = document.querySelector('.v2-device-presence')!;
    expect(presence.textContent).toContain('Online');
    expect(presence.querySelector('.v2-sdot--ok')).toBeNull();
    await settled();
  }, SLOW);
});

describe('the Apps library tab', () => {
  it('shows no count when the library failed to load', async () => {
    stubFailing(/\/applications\/search/);
    renderInConsole(<AppRoutes />, { path: '/apps' });
    await main().findByRole('button', { name: 'Retry' });
    await settled();
    expect(main().getByRole('link', { name: 'Library' }).textContent).toBe('Library');
  });
});

describe('the Overview’s Configuration in sync', () => {
  it('says it could not be checked when the fleet and the summary failed, instead of checking for good', async () => {
    stubFailing(/\/devices\/search|\/syncSummary/);
    renderInConsole(<AppRoutes />, { path: '/' });
    expect(await main().findByText('Could not be checked')).toBeTruthy();
    expect(main().queryByText('Checking')).toBeNull();
    await settled();
  });
});

describe('the Overview’s headline', () => {
  const NOW = Date.now();
  /** A fleet of `online` devices checked in just now and `offline` ones two hours ago. */
  function fleet(online: number, offline: number) {
    const items = Array.from({ length: online + offline }, (_, i) => ({
      id: i + 1,
      number: `WH-${i + 1}`,
      lastUpdate: i < online ? NOW : NOW - 2 * 3600_000,
    }));
    stubApi((path) => {
      if (path.includes('/devices/search')) return { devices: { items, totalItemsCount: items.length }, configurations: {} };
      // The check answers: no configuration, so nothing to check.
      return path.includes('/syncSummary') ? [] : null;
    });
    renderInConsole(<AppRoutes />, { path: '/' });
  }
  /** The headline's text: the innermost element that ends with the offline count. */
  const headline = async (offline: number) => {
    const ends = (_: string, el: Element | null) => el?.textContent?.endsWith(`${offline} devices are offline.`) ?? false;
    const found = await main().findAllByText(ends);
    await settled();
    return found[found.length - 1].textContent;
  };

  it('calls more than half the fleet online "most"', async () => {
    fleet(3, 2);
    expect(await headline(2)).toBe('Most of the fleet is healthy. 2 devices are offline.');
  });

  it('doesn’t call exactly half "most"', async () => {
    fleet(2, 2);
    expect(await headline(2)).toBe('2 devices are offline.');
  });
});

describe('the Configurations list', () => {
  it('shows a "—" for each kind’s count while the list loads, then the counts', async () => {
    let answer!: () => void;
    const held = new Promise<void>((resolve) => (answer = resolve));
    const fetch = stubApi((path) =>
      path.endsWith('/configurations/search')
        ? [
            { id: 1, name: 'Managed Launcher', type: 'COMMON' },
            { id: 4, name: 'Default' },
          ]
        : null,
    );
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/configurations/search')) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    const counts = async () =>
      Array.from((await main().findByRole('radiogroup', { name: 'Show' })).querySelectorAll('.v2-seg__count')).map(
        (c) => c.textContent,
      );
    expect(await counts()).toEqual(['—', '—', '—']);
    answer();
    await settled();
    expect(await counts()).toEqual(['2', '1', '1']);
  });
});

describe('the configuration editor’s title', () => {
  it('says "Configuration", not its id, when it failed to load', async () => {
    stubFailing(/\/configurations\/4$/);
    renderInConsole(<AppRoutes />, { path: '/configurations/4' });
    await main().findByRole('button', { name: 'Retry' });
    await settled();
    expect(main().getByRole('heading', { level: 1 }).textContent).toBe('Configuration');
    expect(document.title).not.toContain('Configuration 4');
    expect(main().queryByText(/Configuration 4/)).toBeNull();
  });

  it('keeps a name for the heading while it loads (the placeholder is hidden from screen readers)', async () => {
    const fetch = stubApi(() => null);
    const base = fetch.getMockImplementation()!;
    let answer = () => {};
    const held = new Promise<void>((r) => (answer = r));
    fetch.mockImplementation(async (input, init) => {
      if (/\/configurations\/4$/.test(String(input))) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/configurations/4' });
    expect(await main().findByRole('heading', { level: 1, name: 'Configuration' })).toBeTruthy();
    expect(document.title).not.toContain('Configuration 4');
    expect(main().queryByText(/Configuration 4/)).toBeNull();
    answer();
    await settled();
  });
});

describe('the device page’s Activity count', () => {
  it('counts the events and commands the tab lists, old ones too', async () => {
    const now = Date.now();
    const device = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: now };
    stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [device], totalItemsCount: 1 }, configurations: {} };
      if (p === `/devices/number/${device.number}`) return device;
      if (p.endsWith('/events')) {
        return [
          { id: 1, type: 'boot', ts: now - 60_000 },
          { id: 2, type: 'boot', ts: now - 3 * 86_400_000 },
        ];
      }
      if (p.endsWith('/commands')) {
        return [
          { id: 3, type: 'device.lock', status: 'COMPLETED', createdAt: now - 60_000 },
          { id: 4, type: 'device.lock', status: 'COMPLETED', createdAt: now - 2 * 86_400_000 },
        ];
      }
      return null;
    });
    renderInConsole(<AppRoutes />, { path: `/devices/${device.number}?tab=activity` });
    await main().findByText('2 events', undefined, { timeout: 10_000 });
    await settled();
    expect(main().getByText('2 commands')).toBeTruthy();
    expect(screen.getByRole('tab', { name: /Activity/ }).querySelector('.v2-tabs__count')?.textContent).toBe('4');
  });
});
