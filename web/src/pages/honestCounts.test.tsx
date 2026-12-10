// A number the console doesn't know shows as "—" or not at all, never as 0, and a check that can't run says so.
// Rendered through the real routes against a stubbed API, with some requests failing.
import { screen, within } from '@testing-library/react';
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

  it('with no devices at all, leave only the empty state: no status or view choices', async () => {
    stubApi((path) => (path.endsWith('/devices/search') ? { devices: { items: [], totalItemsCount: 0 }, configurations: {} } : null));
    renderInConsole(<AppRoutes />, { path: '/devices' });
    await main().findByText('No devices yet');
    await settled();
    expect(screen.queryByRole('radiogroup', { name: 'Status' })).toBeNull();
    expect(screen.queryByRole('radiogroup', { name: 'View' })).toBeNull();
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
    expect(main().queryByText('Checking…')).toBeNull();
    await settled();
  });
});
