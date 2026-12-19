// A page that loads in parts keeps each part's place until its answer is in, so nothing drawn moves when it lands:
// the Overview's rollout stat and Needs attention, the Apps table (it waits for the server's base URL), and the
// device page's Location group. Rendered through the real routes against a stubbed API, one answer held back.
import { act, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };

/** Answers through `data`, except the path ending in `held` (its first call only, with `once`), which waits for `release()`. */
function openHolding(path: string, held: string, data: (p: string) => unknown, once = false) {
  const api = stubApi((url) => data(new URL(url, 'http://console').pathname.replace('/rest/private', '')));
  const answer = api.getMockImplementation()!;
  let release = () => {};
  let holds = 0;
  api.mockImplementation((input, init) =>
    new URL(String(input), 'http://console').pathname.endsWith(held) && !(once && holds++ > 0)
      ? new Promise<Response>((done) => (release = () => done(answer(input, init))))
      : answer(input, init),
  );
  renderInConsole(<AppRoutes />, { path });
  const asked = () => waitFor(() => expect(api.mock.calls.some(([url]) => String(url).includes(held))).toBe(true));
  return { api, asked, release: () => release() };
}

/** Past the 2s a part may hold its place for (ui/useHold). */
const PAST_HOLD = { timeout: 4000 };

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };
const counts = (c: Partial<Record<'total' | 'updated' | 'pending' | 'outstanding' | 'ineligible', number>>) => ({
  total: 0, updated: 0, pending: 0, outstanding: 0, ineligible: 0, ...c,
});
const ROLLOUT = {
  id: 7, targetVersion: '0.6.0', packageName: 'com.mdmesh.agent', apkVersionCode: 60, stage: 'canary', createdAt: 1, updatedAt: 1,
  progress: { stage: 'canary', targetVersion: '0.6.0', canary: counts({ total: 2, updated: 1, outstanding: 1 }), fleet: null },
};
const IN_SYNC = [{ configurationId: 3, total: 1, inSync: 1, outOfSync: 0, unsupported: 0, neverSeen: 0 }];

function overview(held: string, device = DEVICE) {
  return openHolding('/', held, (p) => {
    if (p === '/devices/search') return { devices: { items: [device], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Desk' } } };
    if (p === '/agent/v1/rollout/active') return ROLLOUT;
    if (p === '/agent/v1/configurations/syncSummary') return IN_SYNC;
    if (p.endsWith('/events')) return [];
    return null;
  });
}

const stats = () => within(screen.getByRole('region', { name: 'Fleet status' }));
const attention = () => within(screen.getByRole('region', { name: 'Needs attention' }));

describe('the Overview', () => {
  it('keeps the rollout stat’s place while the rollout is asked for, then fills it', async () => {
    const { asked, release } = overview('/rollout/active');
    await asked();
    expect(stats().getByText('Agent rollout')).toBeTruthy();
    release();
    await settled();
    expect(stats().queryByText('Agent rollout')).toBeNull();
    expect(stats().getByRole('link', { name: 'Agent 0.6.0 rollout' })).toBeTruthy();
  });

  it('shows Needs attention as loading, not “All online”, until the first sync check answers', async () => {
    const { asked, release } = overview('/syncSummary');
    await asked();
    // The device list is in (the fleet's total shows): only the sync check is still out.
    await screen.findByText(/device enrolled/, undefined, LOAD);
    expect(attention().getByRole('status').textContent).toBe('Loading devices that need attention');
    expect(attention().queryByText('All online')).toBeNull();
    release();
    await settled();
    expect(attention().getByText('All clear')).toBeTruthy();
  });

  it('holds an offline device’s row briefly for the sync check, so the check’s rows don’t land above it later', async () => {
    const { asked, release } = overview('/syncSummary', { ...DEVICE, lastUpdate: Date.now() - 3 * 86_400_000 });
    await asked();
    await screen.findByText(/device enrolled/, undefined, LOAD);
    expect(attention().getByRole('status').textContent).toBe('Loading devices that need attention');
    expect(attention().queryByRole('link', { name: /WH-1/ })).toBeNull();
    release();
    await settled();
    expect(attention().getByRole('link', { name: /WH-1/ })).toBeTruthy();
  });

  it('shows an offline device’s row while the sync check hangs, rather than hold it behind the check', async () => {
    const { asked, release } = overview('/syncSummary', { ...DEVICE, lastUpdate: Date.now() - 3 * 86_400_000 });
    await asked();
    expect(await within(await screen.findByRole('region', { name: 'Needs attention' }, LOAD)).findByRole('link', { name: /WH-1/ }, LOAD)).toBeTruthy();
    release();
    await settled();
  });

  it('holds an online fleet’s list only briefly when the sync check hangs, then says what it knows', async () => {
    const { asked, release } = overview('/syncSummary');
    await asked();
    expect(await within(await screen.findByRole('region', { name: 'Needs attention' }, LOAD)).findByText('All online', undefined, PAST_HOLD)).toBeTruthy();
    expect(attention().queryByRole('status')).toBeNull();
    release();
    await settled();
  });
});

describe('the Apps library', () => {
  // An app on the server's own address needs no checksum; until the address is known it looked like a bare link.
  const HOSTED = { id: 1, name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', type: 'app', url: 'https://mdm.example/files/scanner.apk', hasApkHash: false };

  it('shows the table only once the server’s address is in, so no checksum notice comes and goes', async () => {
    const { asked, release } = openHolding('/apps', '/configurations/search', (p) => {
      if (p === '/applications/search') return [HOSTED];
      if (p === '/configurations/search') return [{ id: 3, name: 'Desk', baseUrl: 'https://mdm.example' }];
      if (p.startsWith('/applications/configurations/')) return [];
      return null;
    });
    await asked();
    // The library's own answer is in (answers take 25 ms); only the address is still out.
    await act(() => new Promise((r) => setTimeout(r, 200)));
    expect(document.querySelector('.v2-skelrows, .v2-skel')).not.toBeNull();
    expect(screen.queryByText('com.acme.scanner')).toBeNull();
    expect(screen.queryByText(/has no SHA-256 checksum/)).toBeNull();
    release();
    await screen.findByText('com.acme.scanner', undefined, LOAD);
    await settled();
    expect(screen.queryByText(/has no SHA-256 checksum/)).toBeNull();
  });

  const library = (p: string) => {
    if (p === '/applications/search') return [HOSTED];
    if (p === '/configurations/search') return [{ id: 3, name: 'Desk', baseUrl: 'https://mdm.example' }];
    if (p.startsWith('/applications/configurations/')) return [];
    return null;
  };

  it('draws the table when the server’s address hangs, after a brief hold', async () => {
    const { asked, release } = openHolding('/apps', '/configurations/search', library);
    await asked();
    expect(await screen.findByText('com.acme.scanner', undefined, PAST_HOLD)).toBeTruthy();
    release();
    await settled();
  });

  it('Retry drops a hung question for the server’s address and asks again', async () => {
    let failList = true;
    const { api, asked } = openHolding('/apps', '/configurations/search', (p) => {
      if (p === '/applications/search' && failList) {
        failList = false;
        throw new Error('offline');
      }
      return library(p);
    }, true);
    await asked();
    const searches = () => api.mock.calls.filter(([url]) => String(url).includes('/configurations/search'));
    (await screen.findByRole('button', { name: 'Retry' }, LOAD)).click();
    await waitFor(() => expect(searches()).toHaveLength(2), LOAD);
    expect(searches()[0][1]?.signal?.aborted).toBe(true);
    // The second answer is in: the app on the server's own address needs no checksum.
    await screen.findByText('com.acme.scanner', undefined, LOAD);
    await settled();
    expect(screen.queryByText(/has no SHA-256 checksum/)).toBeNull();
  });
});

describe('the device page', () => {
  it('keeps a fix’s four Location rows while the locations load, then says there is none', async () => {
    const { asked, release } = openHolding(`/devices/${DEVICE.number}`, '/locations', (p) => {
      if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
      if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
      if (p === `/agent/v1/devices/${DEVICE.number}/state`) return { battery: 80, charging: false, locked: false, updatedAt: Date.now() - 60_000 };
      if (p.endsWith('/events') || p.endsWith('/commands') || p.endsWith('/locations')) return [];
      return null;
    });
    await screen.findByRole('heading', { name: 'Front desk' }, LOAD);
    await asked();
    const group = () => within(screen.getByRole('heading', { name: 'Location', level: 2 }).closest('section')!);
    for (const label of ['Coordinates', 'Accuracy', 'Source', 'Fix age']) expect(group().getByText(label)).toBeTruthy();
    release();
    await settled();
    expect(group().getByText('No fix reported yet')).toBeTruthy();
    expect(group().queryByText('Coordinates')).toBeNull();
  });
});
