// Enroll: the device the admin just set up shows on the page as it enrolls and checks in, without leaving it.
// Through the real route, against a stubbed API.
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { ARRIVALS_POLL_MS, ARRIVALS_WATCH_MS } from '../enroll/arrivals';
import { renderInConsole, settled, stubApi } from '../test/console';
import { pendingCalls } from '../test/pending';

const LOAD = { timeout: 10_000 };
const CREATED = 1_700_000_000_000;

function api(devices: () => unknown[]) {
  return (path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/configurations/search') return [];
    if (p === '/agent/v1/token' && init?.method === 'POST')
      return { token: 'tok-1', createdAt: CREATED, expiresAt: Date.now() + 24 * 3600_000, maxUses: 1 };
    if (p === '/agent/v1/devices/enrolled') {
      const q = new URL(path, 'http://console').searchParams;
      expect(q.get('since')).toBe(String(CREATED));
      return { serverTime: Date.now(), devices: devices() };
    }
    return null;
  };
}

describe('Enroll: devices enrolled while the page is open', () => {
  it('lists a device that enrolled with the code, not one enrolled before it', async () => {
    stubApi(
      api(() => {
        // One reading: a later last-seen is a check-in, and two calls can straddle a millisecond.
        const now = Date.now();
        return [
          { number: 'new-1', enrollTime: now, lastUpdate: now },
          { number: 'old-1', enrollTime: CREATED - 60_000, lastUpdate: now },
        ];
      }),
    );
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));

    const link = await main.findByRole('link', { name: 'new-1' }, LOAD);
    expect(link.closest('li')?.textContent).toContain('Enrolled, getting its configuration');
    expect(main.queryByRole('link', { name: 'old-1' })).toBeNull();
  });

  it('says it is waiting while no device has enrolled', async () => {
    stubApi(api(() => []));
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));
    await waitFor(() => expect(main.getByText(/No device yet/)).toBeTruthy(), LOAD);
    await settled();
  });
});

describe('Enroll: what a screen reader hears about arrivals', () => {
  it('announces a new device once, in a live region apart from the list', async () => {
    stubApi(
      api(() => {
        const now = Date.now(); // one reading, as above
        return [{ number: 'new-1', enrollTime: now, lastUpdate: now }];
      }),
    );
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));

    const link = await main.findByRole('link', { name: 'new-1' }, LOAD);
    // The list is not live: a look every 5 s would re-read it.
    expect(link.closest('[aria-live], [role="status"], [role="alert"]')).toBeNull();
    expect(main.getByRole('list', { name: 'Enrolled while this page is open' })).toBeTruthy();
    expect(main.getByRole('heading', { level: 2, name: 'Enrolled while this page is open' })).toBeTruthy();
    await waitFor(
      () =>
        expect(main.getAllByRole('status').some((s) => s.textContent === 'new-1: Enrolled, getting its configuration….')).toBe(
          true,
        ),
      LOAD,
    );
  });
});

describe('Enroll: each piece of arrival news is read, repeats too', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  /** The real setTimeout, from before the fake clock. */
  const realTimeout = globalThis.setTimeout.bind(globalThis);
  /**
   * Waits until `check` passes. The page's clock moves only when the test moves it: by `step` ms a look, and only while
   * no answer is on its way, so each answer (real time, see stubApi) lands before the clock passes it. Under
   * shouldAdvanceTime the machine's pace moved the clock too: a busy one ran the looks late and pushed the shell's 30 s
   * device-count poll into the test's last step, still unanswered as it ended.
   */
  async function until(check: () => void, step = 0) {
    for (let looks = 0; ; looks++) {
      try {
        check();
        return;
      } catch (e) {
        if (looks >= 1000) throw e;
      }
      await act(async () => {
        await vi.advanceTimersByTimeAsync(pendingCalls() > 0 ? 0 : step);
        await new Promise((r) => realTimeout(r, 10));
      });
    }
  }

  /** The announcements in the page's live regions right now. */
  const saidNodes = (): HTMLElement[] => [...screen.getByRole('main').querySelectorAll<HTMLElement>('[role="status"] p')];
  const said = (): Array<string | null> => saidNodes().map((p) => p.textContent);
  /** The next look: once the last one has its answer (it schedules the next), one poll interval on. */
  const poll = async () => {
    await until(() => expect(pendingCalls()).toBe(0));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(ARRIVALS_POLL_MS);
    });
  };
  const STOP = `Stopped looking for new devices after ${ARRIVALS_WATCH_MS / 60_000} minutes.`;
  /** The watch's hour passes: the clock jumps, then runs on until the page stops looking. Returns what it says then. */
  const afterWatch = async () => {
    act(() => vi.setSystemTime(Date.now() + ARRIVALS_WATCH_MS));
    await until(() => expect(screen.getByRole('button', { name: 'Look again' })).toBeTruthy(), 100);
    return said();
  };

  it('says it stopped looking, clears that on Look again with focus on the list, and says it again next time', async () => {
    vi.useFakeTimers();
    // Looks so far: the clock jumps only once the page is looking (its watch starts with the first look).
    let looks = 0;
    stubApi(
      api(() => {
        looks += 1;
        return [];
      }),
    );
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    await until(() => expect(screen.getByRole('main')).toBeTruthy());
    const main = within(screen.getByRole('main'));
    await until(() => expect(main.getByText(/No device yet/)).toBeTruthy());
    await until(() => expect(looks).toBeGreaterThan(0));

    expect(await afterWatch()).toEqual([STOP]);
    const first = saidNodes()[0];

    const looked = looks;
    fireEvent.click(main.getByRole('button', { name: 'Look again' }));
    // Look again goes away: focus lands on the list's heading, not on the page.
    expect(document.activeElement).toBe(main.getByRole('heading', { level: 2, name: 'Enrolled while this page is open' }));
    // The old news is gone, so browse mode doesn't find a stop that no longer holds.
    await until(() => expect(said()).toEqual([]));
    await until(() => expect(main.queryByRole('button', { name: 'Look again' })).toBeNull());
    await until(() => expect(looks).toBeGreaterThan(looked));

    expect(await afterWatch()).toEqual([STOP]);
    // A new node: a live region reads an addition, not a text that stayed the same.
    const second = saidNodes()[0];
    expect(second).not.toBe(first);

    // And it leaves the live region once read (the visible line under the heading stays).
    await act(async () => {
      await vi.advanceTimersByTimeAsync(8_000);
    });
    expect(said()).toEqual([]);
    expect(main.getByRole('button', { name: 'Look again' })).toBeTruthy();
  });

  it('announces the same sentence twice when two looks bring the same news', async () => {
    vi.useFakeTimers();
    // Two devices both called "Scanner"; `checkedIn` of them have checked in.
    let checkedIn = 0;
    const enrolled = Date.now();
    stubApi(
      api(() => [
        { number: 's-1', description: 'Scanner', enrollTime: enrolled, lastUpdate: checkedIn >= 1 ? Date.now() : enrolled },
        { number: 's-2', description: 'Scanner', enrollTime: enrolled + 1, lastUpdate: checkedIn >= 2 ? Date.now() : enrolled + 1 },
      ]),
    );
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    // Both in one look: counted, not named one by one.
    await until(() => expect(said()).toEqual(['2 devices enrolled.']));

    checkedIn = 1;
    await poll();
    await until(() => expect(said()).toContain('Scanner: Online.'));
    checkedIn = 2;
    await poll();
    await until(() => expect(said().filter((t) => t === 'Scanner: Online.')).toHaveLength(2));
  });
});
