import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import type { AuthUser } from '../api/auth';
import type { DeviceView } from '../api/devices';
import { clearSwr } from '../data/swrCache';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import * as csvModule from '../ui/csv';

const LOAD = { timeout: 10_000 };
const SLOW = 20_000;
const NOW = Date.now();

const DEVICES: DeviceView[] = [
  {
    id: 1,
    number: 'WH-1',
    description: 'Front desk',
    configurationId: 3,
    lastUpdate: NOW,
    androidVersion: '14',
    agentVersion: '0.7.0',
    reportedImeis: ['351111111111111', '352222222222222'],
  },
  {
    id: 2,
    number: 'WH-2',
    description: 'Back office',
    configurationId: 3,
    lastUpdate: NOW - 2 * 3600_000,
    androidVersion: '13',
    agentVersion: '0.6.5',
    imei: '353333333333333',
  },
];

const main = () => within(screen.getByRole('main'));

function stubFleet({
  devices = DEVICES,
  total = devices.length,
}: {
  devices?: DeviceView[];
  total?: number;
} = {}) {
  return stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') {
      return {
        devices: { items: devices, totalItemsCount: total },
        configurations: { 3: { id: 3, name: 'Warehouse' } },
      };
    }
    if (p === '/configurations/search') return [{ id: 3, name: 'Warehouse' }];
    if (p === '/devices/agentVersions') return ['0.7.0', '0.6.5'];
    if (p === '/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 3, total: devices.length, inSync: devices.length, outOfSync: 0, unsupported: 0, neverSeen: 0, deferred: 0 }];
    }
    if (p.endsWith('/configStatus')) {
      return { configurationId: 3, currentRevision: 'a', appliedRevision: 'a', inSync: true, supported: true };
    }
    return null;
  });
}

function openDevices({
  devices = DEVICES,
  total = devices.length,
  user = ROLES.admin,
}: {
  devices?: DeviceView[];
  total?: number;
  user?: AuthUser;
} = {}) {
  stubFleet({ devices, total });
  renderInConsole(<AppRoutes />, { path: '/devices', user });
}

afterEach(() => {
  clearSwr();
  localStorage.clear();
  vi.restoreAllMocks();
});

describe('DevicesPage fleet CSV export', () => {
  it('exports matching devices from the PageHeader button and disables it when zero rows match', async () => {
    const download = vi.spyOn(csvModule, 'downloadCsv').mockImplementation(() => {});
    openDevices();
    await main().findByText('Front desk', {}, LOAD);
    await settled();

    const headerBtn = main().getByRole('button', { name: 'Export CSV' }) as HTMLButtonElement;
    expect(headerBtn.disabled).toBe(false);
    fireEvent.click(headerBtn);

    expect(download).toHaveBeenCalledTimes(1);
    const [filename, content] = download.mock.calls[0];
    expect(filename).toMatch(/^mdmesh-devices-\d{4}-\d{2}-\d{2}\.csv$/);
    const lines = content.split('\r\n');
    expect(lines[0]).toContain('agentVersion');
    expect(lines[1]).toContain('WH-1');
    expect(lines[1]).toContain('351111111111111; 352222222222222');
    expect(lines[2]).toContain('WH-2');
    expect(screen.queryByText(/Partial CSV exported/)).toBeNull();

    // Filter down to zero matching rows -> button becomes disabled.
    fireEvent.change(main().getByRole('searchbox', { name: 'Search devices' }), { target: { value: 'does-not-exist' } });
    await waitFor(() => expect(headerBtn.disabled).toBe(true), LOAD);
    await settled();
  }, SLOW);

  it('describes the cap in a tooltip and shows a caveat toast when exporting a capped fleet', async () => {
    const download = vi.spyOn(csvModule, 'downloadCsv').mockImplementation(() => {});
    openDevices({ devices: DEVICES, total: 1500 });
    await main().findByText('Front desk', {}, LOAD);
    await settled();

    const headerBtn = main().getByRole('button', { name: 'Export CSV' });
    const descId = headerBtn.getAttribute('aria-describedby');
    expect(descId).toBeTruthy();
    expect(document.getElementById(descId!)?.textContent).toBe(
      'Exports the 2 matching devices from the first 2 of 1500 loaded.',
    );

    fireEvent.click(headerBtn);
    expect(download).toHaveBeenCalledTimes(1);
    expect(await screen.findByText('Partial CSV exported', {}, LOAD)).toBeTruthy();
    expect(screen.getByText('Exported 2 devices (from first 2 of 1500 loaded)')).toBeTruthy();
  }, SLOW);

  it('lets a viewer without edit_devices export via both the header button and BulkSelectionBar', async () => {
    const download = vi.spyOn(csvModule, 'downloadCsv').mockImplementation(() => {});
    openDevices({ user: ROLES.observer });
    await main().findByText('Front desk', {}, LOAD);
    await settled();

    // No edit actions for Observer, but Export CSV header button and row selection are available.
    expect(main().queryByRole('link', { name: 'Enroll device' })).toBeNull();
    expect(main().queryByRole('button', { name: 'Sync now: WH-1' })).toBeNull();
    expect(main().getByRole('button', { name: 'Export CSV' })).toBeTruthy();

    // Select a single device -> bulk bar shows ONLY Export CSV (no write actions).
    fireEvent.click(main().getByRole('checkbox', { name: 'Select WH-2' }));
    const bar = within(await screen.findByRole('region', { name: 'Selection' }, LOAD));
    const actionLabels = bar
      .getAllByRole('button')
      .map((b) => b.textContent)
      .filter((t) => !/^(Select all|Clear)/.test(t ?? ''));
    expect(actionLabels).toEqual(['Export CSV']);

    fireEvent.click(bar.getByRole('button', { name: 'Export CSV' }));
    expect(download).toHaveBeenCalledTimes(1);
    const [filename, content] = download.mock.calls[0];
    expect(filename).toMatch(/^mdmesh-devices-selected-\d{4}-\d{2}-\d{2}\.csv$/);
    const lines = content.split('\r\n').filter(Boolean);
    expect(lines).toHaveLength(2);
    expect(lines[1]).toContain('WH-2');
    expect(lines[1]).not.toContain('WH-1');
  }, SLOW);
});
