import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { AGENT_VERSION_NONE, type DeviceView } from '../api/devices';
import { clearSwr } from '../data/swrCache';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { chooseOption } from '../test/select';

const LOAD = { timeout: 10_000 };
const SLOW = 20_000;
const NOW = Date.now();

const DEVICES: DeviceView[] = [
  { id: 1, number: 'D-1', description: 'Alpha', configurationId: 3, lastUpdate: NOW, androidVersion: '14', agentVersion: '0.6.5' },
  { id: 2, number: 'D-2', description: 'Bravo', configurationId: 3, lastUpdate: NOW, androidVersion: '14', agentVersion: '0.7.0' },
  { id: 3, number: 'D-3', description: 'Charlie', configurationId: 3, lastUpdate: NOW, androidVersion: '13', agentVersion: '0.6.10' },
  { id: 4, number: 'D-4', description: 'Delta', configurationId: 3, lastUpdate: NOW, androidVersion: '12' },
  { id: 5, number: 'D-5', description: 'Echo', configurationId: 3, lastUpdate: NOW, androidVersion: '14', agentVersion: '0.7.0-rc.1' },
  { id: 6, number: 'D-6', description: 'Foxtrot', configurationId: 3, lastUpdate: NOW, androidVersion: '14', agentVersion: '0.10.0' },
  { id: 7, number: 'D-7', description: 'Golf', configurationId: 3, lastUpdate: NOW, androidVersion: '14', agentVersion: '0.9.0' },
];

const NAMES = /Alpha|Bravo|Charlie|Delta|Echo|Foxtrot|Golf/;
const main = () => within(screen.getByRole('main'));
const order = () =>
  main()
    .getAllByRole('link', { name: NAMES })
    .map((a) => NAMES.exec(a.textContent ?? '')?.[0]);
const filterButton = () =>
  within(document.querySelector('.v2-devices-toolbar') as HTMLElement).getByRole('button', { name: /^Filter/ });

function stubFleet({
  latestApk = '0.7.0',
  apkAvailable = true,
  versions = ['0.10.0', '0.9.0', '0.7.0', '0.7.0-rc.1', '0.6.10', '0.6.5', '0.5.0'],
}: {
  latestApk?: string | null;
  apkAvailable?: boolean;
  versions?: string[];
} = {}) {
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname;
    if (p === '/update/status') {
      return null;
    }
    const apiPath = p.replace('/rest/private', '');
    if (apiPath === '/devices/agentVersions') return versions;
    if (apiPath === '/devices/search') {
      const body = init?.body ? (JSON.parse(String(init.body)) as { agentVersion?: string }) : {};
      let items = DEVICES;
      if (body.agentVersion === AGENT_VERSION_NONE) {
        items = DEVICES.filter((d) => !d.agentVersion);
      } else if (body.agentVersion) {
        items = DEVICES.filter((d) => d.agentVersion === body.agentVersion);
      }
      return {
        devices: { items, totalItemsCount: items.length },
        configurations: { 3: { id: 3, name: 'Warehouse' } },
      };
    }
    if (apiPath === '/configurations/search') return [{ id: 3, name: 'Warehouse' }];
    if (apiPath === '/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 3, total: DEVICES.length, inSync: DEVICES.length, outOfSync: 0, unsupported: 0, neverSeen: 0, deferred: 0 }];
    }
    if (apiPath.endsWith('/configStatus')) {
      return { configurationId: 3, currentRevision: 'a', appliedRevision: 'a', inSync: true, supported: true };
    }
    return null;
  });
  if (latestApk) {
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/update/status')) {
        return new Response(
          JSON.stringify({
            current: latestApk,
            latest: latestApk,
            updateAvailable: false,
            verified: true,
            channel: 'stable',
            checkedAt: NOW,
            error: null,
            apply: null,
            auto: false,
            apk: { version: latestApk, versionCode: 70, sha256: 'abc', available: apkAvailable },
            release: null,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      return base(input, init);
    });
  }
  return fetch;
}

afterEach(() => {
  clearSwr();
  localStorage.clear();
  vi.restoreAllMocks();
});

describe('DevicesPage agent version column, filter, and sort', () => {
  it('renders agent versions with an outdated mark (including pre-releases) when an APK is available, in table and cards', async () => {
    stubFleet({ latestApk: '0.7.0', apkAvailable: true });
    renderInConsole(<AppRoutes />, { path: '/devices', user: ROLES.admin });
    await main().findByText('Bravo', {}, LOAD);
    await settled();

    // Table shows Agent header, versions, pre-release flagged outdated, and dash for unreported.
    expect(main().getByRole('button', { name: 'Agent' })).toBeTruthy();
    const alphaRow = main().getByText('Alpha').closest('tr')!;
    const echoRow = main().getByText('Echo').closest('tr')!;
    const bravoRow = main().getByText('Bravo').closest('tr')!;
    const deltaRow = main().getByText('Delta').closest('tr')!;
    expect(within(alphaRow).getByText('0.6.5')).toBeTruthy();
    expect(within(alphaRow).getByText(/Outdated \(latest 0\.7\.0\)/)).toBeTruthy();
    expect(within(echoRow).getByText('0.7.0-rc.1')).toBeTruthy();
    expect(within(echoRow).getByText(/Outdated \(latest 0\.7\.0\)/)).toBeTruthy();
    expect(within(bravoRow).getByText('0.7.0')).toBeTruthy();
    expect(within(bravoRow).queryByText(/Outdated/)).toBeNull();
    expect(within(deltaRow).queryByText(/Outdated/)).toBeNull();

    // Switch to Cards view: Agent fact shows in each card.
    fireEvent.click(main().getByRole('radio', { name: /Cards/ }));
    expect(main().getAllByText('Agent')).toHaveLength(DEVICES.length);
    expect(main().getByText('0.6.5')).toBeTruthy();
    expect(main().getByText('0.7.0')).toBeTruthy();
  }, SLOW);

  it('does not flag devices outdated when the supervisor APK is not available', async () => {
    stubFleet({ latestApk: '0.7.0', apkAvailable: false });
    renderInConsole(<AppRoutes />, { path: '/devices', user: ROLES.admin });
    await main().findByText('Alpha', {}, LOAD);
    await settled();

    expect(main().queryByText(/Outdated/)).toBeNull();
  }, SLOW);

  it('sorts devices by semver and keeps unreported rows last in both DESC and ASC', async () => {
    stubFleet({ latestApk: null });
    renderInConsole(<AppRoutes />, { path: '/devices', user: ROLES.admin });
    await main().findByText('Bravo', {}, LOAD);
    await settled();

    // First click on Agent sorts descending: 0.10.0, 0.9.0, 0.7.0, 0.7.0-rc.1, 0.6.10, 0.6.5, then unreported LAST.
    fireEvent.click(main().getByRole('button', { name: 'Agent' }));
    expect(order()).toEqual(['Foxtrot', 'Golf', 'Bravo', 'Echo', 'Charlie', 'Alpha', 'Delta']);

    // Second click reverses to ascending: 0.6.5, 0.6.10, 0.7.0-rc.1, 0.7.0, 0.9.0, 0.10.0, and unreported STILL LAST.
    fireEvent.click(main().getByRole('button', { name: /^Agent/ }));
    expect(order()).toEqual(['Alpha', 'Charlie', 'Echo', 'Bravo', 'Golf', 'Foxtrot', 'Delta']);

    // Sort picker shows "Agent version, reversed" and can restore default descending Agent version.
    fireEvent.click(filterButton());
    const picker = screen.getByRole('combobox', { name: 'Sort' });
    expect(picker.textContent).toBe('Agent version, reversed');
    chooseOption(picker, 'Agent version');
    expect(order()).toEqual(['Foxtrot', 'Golf', 'Bravo', 'Echo', 'Charlie', 'Alpha', 'Delta']);
  }, SLOW);

  it('filters by exact version, Not reported, and empty server match; persists in saved views', async () => {
    const fetch = stubFleet({ latestApk: null });
    renderInConsole(<AppRoutes />, { path: '/devices', user: ROLES.admin });
    await main().findByText('Bravo', {}, LOAD);
    await settled();

    // 2-step Filter popover lists versions in descending semver order (0.10.0 > 0.9.0 > 0.7.0 > 0.7.0-rc.1 > 0.6.10 > 0.6.5 > 0.5.0).
    fireEvent.click(filterButton());
    fireEvent.click(screen.getByRole('button', { name: /Agent version/ }));
    const listbox = screen.getByRole('listbox', { name: 'Agent version' });
    const optionTexts = within(listbox).getAllByRole('option').map((o) => o.textContent);
    expect(optionTexts).toEqual([
      'All versions',
      '0.10.0',
      '0.9.0',
      '0.7.0',
      '0.7.0-rc.1',
      '0.6.10',
      '0.6.5',
      '0.5.0',
      'Not reported',
    ]);
    // Select 0.6.5 from the open listbox.
    fireEvent.click(within(listbox).getByRole('button', { name: '0.6.5' }));
    await settled();

    expect(order()).toEqual(['Alpha']);
    expect(filterButton().textContent).toBe('Filter1');
    expect(screen.getByRole('region', { name: 'Active filters' }).textContent).toContain('0.6.5');
    expect(
      fetch.mock.calls.some(
        ([path, init]) =>
          String(path).endsWith('/devices/search') &&
          (JSON.parse(String(init?.body)) as { agentVersion?: string }).agentVersion === '0.6.5',
      ),
    ).toBe(true);

    // Save this filter as a named view.
    fireEvent.click(main().getByRole('button', { name: /^Views/ }));
    fireEvent.change(screen.getByPlaceholderText('Name this view'), { target: { value: 'Old agents' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    // Filter by Not reported (__none__).
    fireEvent.click(filterButton());
    fireEvent.click(screen.getByRole('button', { name: /Agent version/ }));
    fireEvent.click(within(screen.getByRole('listbox', { name: 'Agent version' })).getByRole('button', { name: 'Not reported' }));
    await settled();
    expect(order()).toEqual(['Delta']);
    expect(
      fetch.mock.calls.some(
        ([path, init]) =>
          String(path).endsWith('/devices/search') &&
          (JSON.parse(String(init?.body)) as { agentVersion?: string }).agentVersion === AGENT_VERSION_NONE,
      ),
    ).toBe(true);

    // Filter by a version with 0 matching devices: shows filter-empty state (not "No devices yet").
    fireEvent.click(filterButton());
    fireEvent.click(screen.getByRole('button', { name: /Agent version/ }));
    fireEvent.click(within(screen.getByRole('listbox', { name: 'Agent version' })).getByRole('button', { name: '0.5.0' }));
    await settled();
    expect(main().getByText('No devices match these filters')).toBeTruthy();
    expect(main().queryByText('No devices yet')).toBeNull();

    // Clear filters restores the full fleet.
    fireEvent.click(main().getByRole('button', { name: 'Clear filters' }));
    await waitFor(() => expect(order()).toHaveLength(DEVICES.length));
    await settled();

    // Re-apply the saved view: restores agentVersion 0.6.5 filter.
    fireEvent.click(main().getByRole('button', { name: /^Views/ }));
    fireEvent.click(screen.getByRole('menuitemradio', { name: 'Old agents' }));
    await waitFor(() => expect(order()).toEqual(['Alpha']));
    await settled();
  }, SLOW);
});
