// A number the console doesn't know shows as "—" or not at all, never as 0, and a check that can't run says so. A page
// with nothing loaded offers no filters, and an empty one a single primary action.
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

/** The counts the options show (the radios', not the segmented control's unseen measuring copy). */
const shownCounts = (group: HTMLElement) =>
  Array.from(group.querySelectorAll('[role="radio"] .v2-seg__count')).map((c) => c.textContent);
const statusCounts = () => shownCounts(screen.getByRole('radiogroup', { name: 'Status' }));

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

  it('are off, with Filter, while the list failed to load; search stays, to change what is asked for', async () => {
    stubFailing(/\/devices\/search/);
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByRole('button', { name: 'Retry' });
    await settled();
    const status = screen.getByRole('radiogroup', { name: 'Status' });
    expect(status.getAttribute('aria-disabled')).toBe('true');
    expect(within(status).getAllByRole('radio').every((r) => (r as HTMLButtonElement).disabled)).toBe(true);
    expect((main().getByRole('button', { name: /^Filter/ }) as HTMLButtonElement).disabled).toBe(true);
    expect((main().getByRole('searchbox', { name: 'Search devices' }) as HTMLInputElement).disabled).toBe(false);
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

describe('an empty page’s one primary action', () => {
  const noDevices = (path: string) =>
    path.endsWith('/devices/search') ? { devices: { items: [], totalItemsCount: 0 }, configurations: {} } : null;
  /** The page's Enroll device buttons, by weight: the header's stays primary, the empty state's is secondary. */
  const enrollWeights = () =>
    main()
      .getAllByRole('link', { name: 'Enroll device' })
      .map((a) => (a.classList.contains('v2-btn--primary') ? 'primary' : 'secondary'));

  it('is the header’s Enroll device on an empty Devices page', async () => {
    stubApi(noDevices);
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByText('No devices yet');
    await settled();
    expect(enrollWeights()).toEqual(['primary', 'secondary']);
  });

  it('is the header’s Enroll device on the first-run Overview', async () => {
    stubApi(noDevices);
    renderInConsole(<AppRoutes />, { path: '/' });
    await main().findByRole('heading', { name: 'Enroll your first device' });
    await settled();
    expect(enrollWeights()).toEqual(['primary', 'secondary']);
  });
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
    stubApi((path) =>
      path.includes('/devices/search') ? { devices: { items, totalItemsCount: items.length }, configurations: {} } : null,
    );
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
    const counts = async () => shownCounts(await main().findByRole('radiogroup', { name: 'Show' }));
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
