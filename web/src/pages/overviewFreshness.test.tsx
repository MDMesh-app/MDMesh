// Principle 6 — Overview freshness telemetry & permanent bottom-right ServerCard:
// - No `<Freshness>` pill in `titleAdornment`; freshness telemetry (Updated, Next refresh / Next try,
//   Configuration check) and a manual Refresh button live inside the always-rendered bottom-right ServerCard.
// - ServerCard renders both when supervisor status is available and as a graceful reachability fallback when the
//   supervisor is unreachable (502 / null).
// - The Overview subtitle directly beneath <h1>Overview</h1> ALWAYS keeps the offline count even when syncCheck
//   is pending, failed, or partial.
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { REFRESH_MS } from './overview/useOverviewData';

const HOUR = 3600_000;
const NOW = Date.now();
const DEVICES = [
  { id: 1, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: NOW },
  { id: 2, number: 'WH-2', description: 'Back office', configurationId: 3, lastUpdate: NOW - 2 * HOUR },
  { id: 3, number: 'WH-3', description: 'Dock', configurationId: 3, lastUpdate: NOW },
];

function open({
  down = () => false,
  supervisor = null as Record<string, unknown> | null,
  syncFail = false,
}: {
  down?: () => boolean;
  supervisor?: Record<string, unknown> | null;
  syncFail?: boolean;
} = {}) {
  const fetch = stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') {
      return { devices: { items: DEVICES, totalItemsCount: DEVICES.length }, configurations: {} };
    }
    if (p === '/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 3, total: 3, inSync: 3, outOfSync: 0, unsupported: 0, neverSeen: 0, deferred: 0 }];
    }
    return null;
  });
  const base = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) => {
    const url = String(input);
    if (url.includes('/update/status')) {
      return supervisor
        ? new Response(JSON.stringify(supervisor), { status: 200, headers: { 'Content-Type': 'application/json' } })
        : new Response('Bad Gateway', { status: 502 });
    }
    if (down() && url.includes('/devices/search')) {
      return new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }));
    }
    if (syncFail && url.includes('/syncSummary')) {
      return new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }));
    }
    return base(input, init);
  });
  renderInConsole(<AppRoutes />, { path: '/' });
  const overviewLoad = ([url, init]: Parameters<typeof globalThis.fetch>) =>
    String(url).includes('/devices/search') && JSON.parse(String(init?.body)).pageSize > 1;
  return { fetch, searches: () => fetch.mock.calls.filter(overviewLoad).length };
}

const serverCard = () => within(screen.getByRole('main')).findByRole('region', { name: 'Server' }, { timeout: 10_000 });
const serverFacts = (card: HTMLElement): [string, string][] =>
  Array.from(card.querySelectorAll('.v2-ov-srv__fact')).map((r) => [
    r.querySelector('dt')!.textContent ?? '',
    r.querySelector('dd')!.textContent ?? '',
  ]);

const later = (wait: number) =>
  act(async () => {
    await vi.advanceTimersByTimeAsync(wait);
  });

afterEach(() => {
  vi.useRealTimers();
});

describe('Overview ServerCard & moved freshness telemetry', () => {
  it('omits the old titleAdornment Freshness pill and renders freshness telemetry inside a permanent ServerCard even on supervisor 502', async () => {
    open({ supervisor: null });
    const card = await serverCard();
    await settled();

    // No Freshness pill beside the Overview heading.
    const heading = screen.getByRole('heading', { level: 1, name: 'Overview' });
    expect(within(heading.parentElement!).queryByRole('button', { name: 'Live' })).toBeNull();
    expect(document.querySelector('.v2-ov-fresh')).toBeNull();
    expect(document.querySelector('.v2-pagehead__actions')!.textContent).toBe('Enroll device');

    // Graceful fallback when supervisor is unreachable (502).
    expect(card.textContent).toContain('Supervisor status unavailable');
    expect(card.textContent).toContain('Connected');

    const rows = serverFacts(card);
    expect(rows.map(([k]) => k)).toEqual(['Updated', 'Next refresh', 'Configuration check']);
    expect(rows[0][1]).toMatch(/^\d+s ago · /);
    expect(rows[1][1]).toMatch(/^in (59|60)s$/);
    expect(rows[2][1]).toBe('Complete');
  });

  it('shows running supervisor version and manual refresh button spins and reloads overview data', async () => {
    const { searches } = open({
      supervisor: {
        current: '0.7.0',
        latest: '0.7.0',
        channel: 'stable',
        verified: true,
        checkedAt: Date.now() - 60_000,
      },
    });
    const card = await serverCard();
    await settled();

    expect(card.textContent).toContain('Running 0.7.0');
    expect(card.textContent).toContain('Up to date');
    const before = searches();

    const refreshBtn = within(card).getByRole('button', { name: 'Refresh overview' });
    fireEvent.click(refreshBtn);
    expect(refreshBtn.getAttribute('aria-busy')).toBe('true');
    await waitFor(() => expect(searches()).toBe(before + 1));
    await settled();
  });

  it('counts down to the next refresh 60 s after the last load (Retry included) and shows failure telemetry inside ServerCard', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let down = true;
    const { searches } = open({ down: () => down });
    const card = await serverCard();
    await waitFor(() => expect(within(card).getByText('Refresh failed')).toBeTruthy());
    expect(searches()).toBe(1);
    expect(serverFacts(card)).toEqual([
      ['Updated', 'Refresh failed'],
      ['Next try', expect.stringMatching(/^in (59|60)s$/)],
    ]);

    await later(REFRESH_MS / 2);
    down = false;
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(serverFacts(card).map(([k]) => k)).toEqual(['Updated', 'Next refresh', 'Configuration check']));
    const n = searches();
    expect(n).toBe(2);
    expect(serverFacts(card)[1]).toEqual(['Next refresh', expect.stringMatching(/^in (59|60|61)s$/)]);

    await later(REFRESH_MS - 2_000);
    expect(searches()).toBe(n);
    await later(3_000);
    await waitFor(() => expect(searches()).toBe(n + 1));
    vi.useRealTimers();
    await settled();
  });

  it('preserves Showing data from when a subsequent refresh fails', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let down = false;
    open({ down: () => down });
    const card = await serverCard();
    await waitFor(() => expect(serverFacts(card)[0]?.[0]).toBe('Updated'));
    down = true;
    await later(REFRESH_MS);
    await waitFor(() => expect(within(card).getByText('Refresh failed')).toBeTruthy());
    expect(serverFacts(card)).toEqual([
      ['Updated', 'Refresh failed'],
      ['Showing data from', '1m ago'],
      ['Next try', expect.stringMatching(/^in (59|60)s$/)],
    ]);
    const alert = within(screen.getByRole('main')).getByRole('alert');
    expect(alert.querySelector('.v2-errorstate__detail')!.textContent).toBe(
      'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause. Showing the last data loaded.',
    );
    vi.useRealTimers();
    await settled();
  });

  it('always preserves the offline count in the Overview subtitle when syncCheck fails', async () => {
    open({ syncFail: true });
    await serverCard();
    await settled();
    const head = document.querySelector('.v2-pagehead')!;
    expect(head.textContent).toContain('1 device is offline.');
    expect(head.textContent).toContain('Configuration sync could not be checked.');
  });

  it('keeps ServerCard Refresh pending until a slow refresh settles, ignores overlapping clicks, and clears on failure', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: false });
    let releaseRefresh!: () => void;
    let shouldFail = false;
    let holdNext = false;
    const { fetch, searches } = open();
    const baseImpl = fetch.getMockImplementation()!;
    fetch.mockImplementation((input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input).includes('/devices/search') && holdNext) {
        holdNext = false;
        return new Promise<Response>((resolve, reject) => {
          releaseRefresh = () => {
            if (shouldFail) reject(new TypeError('Failed to fetch'));
            else void Promise.resolve(baseImpl(input, init)).then(resolve, reject);
          };
        });
      }
      return baseImpl(input, init);
    });

    const card = await vi.waitFor(() => {
      const el = document.querySelector('.v2-ov-srv') as HTMLElement | null;
      expect(el).toBeTruthy();
      return el!;
    });
    await vi.waitFor(() => expect(searches()).toBe(1));

    const refreshBtn = await vi.waitFor(() => within(card).getByRole('button', { name: 'Refresh overview' }));
    // Trigger a slow refresh (> 850ms floor) and verify overlapping clicks are ignored while pending.
    holdNext = true;
    fireEvent.click(refreshBtn);
    fireEvent.click(refreshBtn);
    expect(searches()).toBe(2);
    expect(refreshBtn.getAttribute('aria-busy')).toBe('true');

    // Past the 850ms floor: STILL pending because the refresh promise hasn't settled yet.
    await vi.advanceTimersByTimeAsync(1_000);
    expect(refreshBtn.getAttribute('aria-busy')).toBe('true');

    // Failing refresh still clears pending cleanly.
    shouldFail = true;
    releaseRefresh();
    await vi.waitFor(() => expect(refreshBtn.getAttribute('aria-busy')).toBeNull());
    vi.useRealTimers();
    await settled();
  });
});
