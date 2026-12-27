import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import type { AuthUser } from '../api/auth';
import type { DeviceView } from '../api/devices';
import { clearSwr } from '../data/swrCache';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };
const SLOW = 20_000;
const NOW = Date.now();

const DEVICES: DeviceView[] = [
  { id: 10, number: 'WH-10', description: 'Loading dock', configurationId: 3, lastUpdate: NOW },
  { id: 20, number: 'WH-20', description: 'Packing bench', configurationId: 3, lastUpdate: NOW - 60_000 },
];

const main = () => within(screen.getByRole('main'));

function openDevices({
  user = ROLES.admin,
  onBulkSync = () => ({ woken: 1, notConnected: 1, skipped: 0 }),
}: {
  user?: AuthUser;
  onBulkSync?: (body: unknown) => unknown | Promise<unknown>;
} = {}) {
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') {
      return {
        devices: { items: DEVICES, totalItemsCount: DEVICES.length },
        configurations: { 3: { id: 3, name: 'Warehouse' } },
      };
    }
    if (p === '/configurations/search') return [{ id: 3, name: 'Warehouse' }];
    if (p === '/devices/agentVersions') return [];
    if (p === '/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 3, total: 2, inSync: 2, outOfSync: 0, unsupported: 0, neverSeen: 0, deferred: 0 }];
    }
    if (p.endsWith('/configStatus')) {
      return { configurationId: 3, currentRevision: 'a', appliedRevision: 'a', inSync: true, supported: true };
    }
    if (p === '/agent/v1/bulk/sync' && init?.method === 'POST') {
      return onBulkSync(JSON.parse(String(init.body)));
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/devices', user });
  return fetch;
}

afterEach(() => {
  clearSwr();
  localStorage.clear();
  vi.restoreAllMocks();
});

describe('DevicesPage bulk force sync', () => {
  it('sends POST /private/agent/v1/bulk/sync for selected devices, guards double-click, and shows an honest toast', async () => {
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    const payloads: unknown[] = [];

    const fetch = openDevices();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/agent/v1/bulk/sync') && init?.method === 'POST') {
        payloads.push(JSON.parse(String(init.body)));
        await held;
        return new Response(
          JSON.stringify({ status: 'OK', message: null, data: { woken: 1, notConnected: 1, skipped: 0 } }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      return base(input, init);
    });

    await main().findByText('Loading dock', {}, LOAD);
    await settled();

    fireEvent.click(main().getByRole('checkbox', { name: 'Select all on this page' }));
    const bar = within(await screen.findByRole('region', { name: 'Selection' }, LOAD));
    const syncBtn = bar.getByRole('button', { name: 'Sync' });

    // Synchronous double-click fires only one request while in flight.
    fireEvent.click(syncBtn);
    fireEvent.click(syncBtn);
    await waitFor(() => expect(syncBtn.getAttribute('aria-disabled')).toBe('true'), LOAD);
    expect(payloads).toEqual([{ deviceIds: [10, 20] }]);

    await act(async () => release());
    expect(await screen.findByText('Sync requested', {}, LOAD)).toBeTruthy();
    expect(screen.getByText('Woke 1 device; 1 not connected (syncs at next check-in).')).toBeTruthy();
    await waitFor(() => expect(syncBtn.getAttribute('aria-disabled')).toBeNull(), LOAD);
  }, SLOW);

  it('hides bulk Sync from a viewer without edit_devices while keeping Export CSV', async () => {
    openDevices({ user: ROLES.observer });
    await main().findByText('Loading dock', {}, LOAD);
    await settled();

    fireEvent.click(main().getByRole('checkbox', { name: 'Select WH-10' }));
    const bar = within(await screen.findByRole('region', { name: 'Selection' }, LOAD));
    expect(bar.queryByRole('button', { name: 'Sync' })).toBeNull();
    expect(bar.getByRole('button', { name: 'Export CSV' })).toBeTruthy();
  }, SLOW);
});
