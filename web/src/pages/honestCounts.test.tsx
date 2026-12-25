// A number the console doesn't know shows as "—" or not at all, never as 0, and a check that can't run says so.
// Rendered through the real routes against a stubbed API, with some requests failing.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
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

/** The fleet's API. `hold` keeps matching answers back until release(), `fails` answers with an error. */
function fleetApi({ hold, fails, devices = () => FLEET }: { hold?: RegExp; fails?: RegExp; devices?: () => typeof FLEET } = {}) {
  const data = (path: string) => {
    if (path.includes('/devices/search'))
      return { devices: { items: devices(), totalItemsCount: devices().length }, configurations: { 3: { id: 3, name: 'Drift' }, 4: { id: 4, name: 'Steady' } } };
    if (path.includes('/syncSummary')) return [row(4, 1, 0), row(3, 3, 2)];
    const asked = /\/([^/]+)\/configStatus/.exec(path)?.[1];
    if (asked) return { configurationId: 3, currentRevision: 'b', appliedRevision: asked === 'D-2' ? 'b' : 'a', inSync: asked === 'D-2', supported: true, lastCommand: { id: 5, status: 'done' } };
    return null;
  };
  const fetch = fails ? stubFailing(fails, data) : stubApi(data);
  const base = fetch.getMockImplementation()!;
  let release = () => {};
  const gate = { hold, held: new Promise<void>((r) => (release = r)) };
  fetch.mockImplementation(async (input, init) => {
    if (gate.hold?.test(String(input))) await gate.held;
    return base(input, init);
  });
  return { release: () => release(), holdNow: (what: RegExp) => void (gate.hold = what) };
}

const names = () => main().getAllByRole('link', { name: /Clean|Fine|Drifted|Gone/ }).map((a) => /Clean|Fine|Drifted|Gone/.exec(a.textContent ?? '')?.[0]);
const strip = () => main().getByRole('region', { name: 'Needs attention' });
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
    expect(strip().textContent).toBe('1 need attentionShow');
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
    expect(await main().findByText('Some online devices couldn’t be checked', {}, LOAD)).toBeTruthy();
    await settled();
    expect(legend('Online')).toBe('Online2+');
    expect(legend('Needs attention')).toBe('Needs attention0+');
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
