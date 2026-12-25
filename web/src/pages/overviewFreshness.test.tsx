// The Overview's freshness pill: "Live" beside the title, its dot dimming as the data ages and back to full on each
// refresh, or "Refresh failed". Its card says when the data loaded, when the next refresh comes and what the load
// holds. The next refresh comes 60 s after the last one started, so the card's countdown is the real one.
// Rendered through the real routes against a stubbed API.
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { fadeTiming } from './overview/Freshness';
import { REFRESH_MS } from './overview/useOverviewData';

const HOUR = 3600_000;
const NOW = Date.now();
const DEVICES = [
  { id: 1, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: NOW },
  { id: 2, number: 'WH-2', description: 'Back office', configurationId: 3, lastUpdate: NOW - 2 * HOUR },
  { id: 3, number: 'WH-3', description: 'Dock', configurationId: 3, lastUpdate: NOW },
];

/** The fleet in sync; while `down()` says so, the device list answers with the server's error. */
function open(down: () => boolean = () => false) {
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
  fetch.mockImplementation(async (input, init) =>
    down() && String(input).includes('/devices/search')
      ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.internal.server', data: null }))
      : base(input, init),
  );
  renderInConsole(<AppRoutes />, { path: '/' });
  // The Overview's own loads: the sidebar's device count asks for one device, on a timer of its own.
  const overviewLoad = ([url, init]: Parameters<typeof globalThis.fetch>) =>
    String(url).includes('/devices/search') && JSON.parse(String(init?.body)).pageSize > 1;
  return { searches: () => fetch.mock.calls.filter(overviewLoad).length };
}

const pill = (name: string) => screen.findByRole('button', { name }, { timeout: 10_000 });
const dot = () => document.querySelector<HTMLElement>('.v2-ov-fresh__fade');
const ms = (el: HTMLElement, prop: string) => parseFloat(el.style.getPropertyValue(prop));

/** The card's rows, label and value, opened with a click on the pill. */
async function card(button: HTMLElement): Promise<[string, string][]> {
  fireEvent.click(button);
  const tip = await screen.findByRole('tooltip');
  return Array.from(tip.querySelectorAll('.v2-ov-fresh__row')).map((r) => [
    r.querySelector('dt')!.textContent ?? '',
    r.querySelector('dd')!.textContent ?? '',
  ]);
}

const later = (wait: number) =>
  act(async () => {
    await vi.advanceTimersByTimeAsync(wait);
  });

afterEach(() => {
  vi.useRealTimers();
});

describe('fadeTiming: the dot’s fade, timed to the next refresh', () => {
  it('runs over twice the wait, so the dot is at its dimmest only when a refresh is a whole wait overdue', () => {
    expect(fadeTiming(1_000, 61_000, 1_000)).toEqual({ duration: 120_000, delay: 0 });
  });

  it('starts as old as the data already is', () => {
    expect(fadeTiming(1_000, 61_000, 31_000)).toEqual({ duration: 120_000, delay: -30_000 });
  });

  it('stays at the end once the data is older than twice the wait, and never starts ahead of the load', () => {
    expect(fadeTiming(1_000, 61_000, 500_000)).toEqual({ duration: 120_000, delay: -120_000 });
    expect(fadeTiming(1_000, 61_000, 0)).toEqual({ duration: 120_000, delay: 0 });
  });

  it('follows the real wait, shorter when the load took part of it', () => {
    expect(fadeTiming(3_000, 61_000, 3_000)).toEqual({ duration: 116_000, delay: 0 });
  });
});

describe('the Overview’s freshness pill', () => {
  it('says Live beside the title, and its card the age, the next refresh, the devices and the check', async () => {
    open();
    const live = await pill('Live');
    await settled();
    const heading = screen.getByRole('heading', { level: 1, name: 'Overview' });
    expect(heading.parentElement!.contains(live)).toBe(true);
    // "Updated 1s ago" no longer sits beside Enroll device.
    expect(document.querySelector('.v2-pagehead__actions')!.textContent).toBe('Enroll device');
    const rows = await card(live);
    expect(rows.map(([k]) => k)).toEqual(['Updated', 'Next refresh', 'Devices', 'Configuration check']);
    expect(rows[0][1]).toMatch(/^\d+s ago · /);
    expect(rows[1][1]).toMatch(/^in (59|60)s$/);
    expect(rows[2][1]).toBe('3 loaded, 2 online');
    expect(rows[3][1]).toBe('Complete');
    // A screen reader hears the card with the pill, without opening it.
    const described = document.getElementById(live.getAttribute('aria-describedby')!)!;
    expect(described.textContent).toContain('3 loaded, 2 online');
  });

  it('opens its card when the mouse rests on the pill, and closes it when the mouse leaves', async () => {
    open();
    const live = await pill('Live');
    await settled();
    fireEvent.pointerEnter(live, { pointerType: 'mouse' });
    expect((await screen.findByRole('tooltip')).textContent).toContain('3 loaded, 2 online');
    fireEvent.pointerLeave(live, { pointerType: 'mouse' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });

  it('fades the dot over twice the wait from the load, and a refresh brings back a dot at full', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    open();
    await pill('Live');
    const first = dot()!;
    // The load lands a moment after the refresh started, so the wait it fades over is a little under 60 s.
    expect(ms(first, '--fade-dur')).toBeGreaterThan(2 * REFRESH_MS - 2_000);
    expect(ms(first, '--fade-dur')).toBeLessThanOrEqual(2 * REFRESH_MS);
    expect(ms(first, '--fade-delay')).toBeGreaterThan(-1_000);
    await later(REFRESH_MS);
    await waitFor(() => expect(dot()).not.toBe(first));
    expect(ms(dot()!, '--fade-delay')).toBeGreaterThan(-1_000);
    vi.useRealTimers();
    await settled();
  });

  it('counts down to the next refresh, 60 s after the last one started, a Retry included', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let down = true;
    const { searches } = open(() => down);
    const failed = await pill('Refresh failed');
    expect(searches()).toBe(1);
    expect(await card(failed)).toEqual([
      ['Error', 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.'],
      ['Next try', expect.stringMatching(/^in (59|60)s$/)],
    ]);
    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    // Half a minute later, Retry works: the next refresh is a whole wait after it, not after the page opened.
    await later(REFRESH_MS / 2);
    down = false;
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    const live = await pill('Live');
    const n = searches();
    expect(n).toBe(2);
    expect((await card(live))[1]).toEqual(['Next refresh', expect.stringMatching(/^in (59|60)s$/)]);
    await later(REFRESH_MS - 2_000);
    expect(searches()).toBe(n);
    await later(3_000);
    await waitFor(() => expect(searches()).toBe(n + 1));
    vi.useRealTimers();
    await settled();
  });

  it('says Refresh failed in the alert tone, with a still dot and what the screen still shows', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let down = false;
    open(() => down);
    await pill('Live');
    down = true;
    await later(REFRESH_MS);
    const failed = await pill('Refresh failed');
    expect(failed.querySelector('.v2-spill--alert')).toBeTruthy();
    expect(dot()).toBeNull();
    expect(await card(failed)).toEqual([
      ['Error', 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.'],
      ['Showing data from', '1m ago'],
      ['Next try', expect.stringMatching(/^in (59|60)s$/)],
      ['Devices', '3, from that load'],
    ]);
    // The callout leads with what failed; its detail (the reason, then what the screen still shows) is a part of its
    // own, which moves under it whole when narrow.
    const alert = within(screen.getByRole('main')).getByRole('alert');
    expect(alert.querySelector('.v2-errorstate__detail')!.textContent).toBe(
      'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause. Showing the last data loaded.',
    );
    vi.useRealTimers();
    await settled();
  });
});
