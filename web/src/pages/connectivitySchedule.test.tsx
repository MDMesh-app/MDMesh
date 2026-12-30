import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DeviceView } from '../api/devices';
import { AppRoutes } from '../App';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { ActionDialog } from '../ui/ActionDialog';
import { RunActionModal } from '../ui/BulkModals';
import { DeployModal } from '../ui/DeployModal';
import { ToastProvider } from '../ui/toast';
import { ConfigPanel, TEMPLATE } from './DeviceDetailControl';

afterEach(() => vi.restoreAllMocks());

const MIN = 60_000;
const HOUR = 60 * MIN;
const LOAD = { timeout: 10_000 };

describe('Overview honesty with outsideSchedule devices', () => {
  it('never claims "Every device is online" or "All online" when the entire fleet is outside schedule', async () => {
    const now = Date.now();
    const quietFrom = now - 20 * MIN;
    const quietUntil = now + 8 * HOUR;
    const items: DeviceView[] = [
      { id: 1, number: 'Q-1', description: 'Classroom 1', configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
      { id: 2, number: 'Q-2', description: 'Classroom 2', configurationId: 3, lastUpdate: quietFrom - 10 * MIN, quietFrom, quietUntil },
    ];
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items, totalItemsCount: 2 }, configurations: { 3: { id: 3, name: 'School' } } };
      }
      if (path.includes('/syncSummary')) {
        return [{ configurationId: 3, total: 2, inSync: 2, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
      }
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/', user: ROLES.admin });
    const main = within(await screen.findByRole('main'));
    const legendLink = await main.findByRole('link', { name: /Outside schedule/ }, LOAD);
    await settled();

    const text = legendLink.closest('main')?.textContent ?? '';
    expect(text).not.toMatch(/Every device is online/i);
    expect(text).not.toMatch(/All online/i);
    expect(text).toContain('All 2 devices are outside their connectivity schedule.');
    expect(legendLink.textContent).toContain('Outside schedule');
    expect(legendLink.textContent).toContain('2');
  });

  it('preserves >1,000 loaded-vs-total honesty when totalItemsCount exceeds the loaded slice', async () => {
    const now = Date.now();
    const quietFrom = now - 15 * MIN;
    const quietUntil = now + 6 * HOUR;
    const items: DeviceView[] = [
      { id: 1, number: 'Q-1', configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
      { id: 2, number: 'O-1', configurationId: 3, lastUpdate: now - 2 * MIN },
    ];
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items, totalItemsCount: 1450 }, configurations: { 3: { id: 3, name: 'Fleet' } } };
      }
      if (path.includes('/syncSummary')) {
        return [{ configurationId: 3, total: 1450, inSync: 1450, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
      }
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/', user: ROLES.admin });
    const main = within(await screen.findByRole('main'));
    await waitFor(() => expect(main.getAllByText(/among the first loaded of 1450 enrolled/).length).toBeGreaterThanOrEqual(1), LOAD);
    await settled();
    expect(main.getByRole('link', { name: /Outside schedule/ })).toBeTruthy();
  });
});

describe('DevicesPage unified presence for dead-at-noon, just-closed, and opening grace', () => {
  it('renders dead-before-close as Offline, just-closed as Outside schedule, and opening grace as Waiting for check-in', async () => {
    const now = Date.now();
    const quietFrom = now - 10 * MIN;
    const quietUntil = now + 6 * HOUR;
    const graceFrom = now - 10 * HOUR;
    const graceUntil = now - 10 * MIN; // opened 10 min ago, inside 30-min grace
    const items: DeviceView[] = [
      // Dead 3 hours before close -> stays Offline
      { id: 1, number: 'DEAD-1', description: 'Dead at noon', configurationId: 3, lastUpdate: quietFrom - 3 * HOUR, quietFrom, quietUntil },
      // Seen 5 min before close -> Outside schedule immediately
      { id: 2, number: 'QUIET-1', description: 'Just closed', configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
      // Window opened 10 min ago, unseen since opening -> Outside schedule + "Waiting for check-in"
      { id: 3, number: 'GRACE-1', description: 'Opening grace', configurationId: 3, lastUpdate: graceFrom - 5 * MIN, quietFrom: graceFrom, quietUntil: graceUntil },
    ];
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items, totalItemsCount: 3 }, configurations: { 3: { id: 3, name: 'School' } } };
      }
      if (path.includes('/syncSummary')) {
        return [{ configurationId: 3, total: 3, inSync: 3, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
      }
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices', user: ROLES.admin });
    const deadRow = (await screen.findByText('DEAD-1', {}, LOAD)).closest('tr')!;
    const quietRow = screen.getByText('QUIET-1').closest('tr')!;
    const graceRow = screen.getByText('GRACE-1').closest('tr')!;
    await settled();

    expect(within(deadRow).getByText('Offline')).toBeTruthy();
    expect(within(deadRow).queryByText('Outside schedule')).toBeNull();

    expect(within(quietRow).getByText('Outside schedule')).toBeTruthy();
    expect(within(quietRow).getByText(/Opens around/)).toBeTruthy();

    expect(within(graceRow).getByText('Outside schedule')).toBeTruthy();
    expect(within(graceRow).getByText('Waiting for check-in')).toBeTruthy();
    expect(within(graceRow).queryByText(/Opens around/)).toBeNull();
  });
});

describe('DeviceDetailPage live state refresh & older-agent section support', () => {
  it('clears stale quiet bounds from DeviceView when polled DeviceState returns no quiet window', async () => {
    const now = Date.now();
    const staleQuiet: DeviceView = {
      id: 10,
      number: 'WH-10',
      description: 'Dock scanner',
      configurationId: 3,
      lastUpdate: now - 3 * MIN,
      quietFrom: now - 20 * MIN,
      quietUntil: now + 5 * HOUR,
    };

    stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [staleQuiet], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
      if (p === '/devices/number/WH-10') return staleQuiet;
      if (p === '/configurations/3') return { id: 3, name: 'Warehouse' };
      // Fresh state explicitly omits quietFrom/quietUntil (schedule removed or window opened)
      if (p.endsWith('/state')) return { screenOn: true, locked: false, kioskActive: false, wsConnected: true };
      if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices/WH-10', user: ROLES.admin });
    const main = within(await screen.findByRole('main'));
    await waitFor(() => expect(main.getByText('Online')).toBeTruthy(), LOAD);
    await settled();
    expect(main.queryByText('Outside schedule')).toBeNull();
    expect(main.getByRole('button', { name: 'Live' })).toBeTruthy();
  });

  it('renders configSection.checkInSchedule cleanly for older agents with sections_unsupported', () => {
    const REV = 'c'.repeat(64);
    render(
      <MemoryRouter>
        <ConfigPanel
          status={{
            configurationId: 3,
            currentRevision: REV,
            appliedRevision: REV,
            inSync: false,
            supported: true,
            state: 'sections_unsupported',
            lastCommand: {
              id: 21,
              status: 'done',
              detail: JSON.stringify({
                revision: REV,
                outcomes: { 'policies.wifi': 'applied', 'policies.checkInSchedule': 'unsupported' },
              }),
            },
          }}
          configName="Warehouse"
          isDeviceOwner={true}
          androidSdkInt={34}
          busy={false}
          now={Date.UTC(2026, 11, 27, 12, 0, 0)}
        />
      </MemoryRouter>,
    );

    expect(screen.getByRole('heading', { name: 'Some configuration sections not applied' })).toBeTruthy();
    expect(screen.getByText('Connectivity schedule')).toBeTruthy();
    expect(screen.getByText('Not supported')).toBeTruthy();
    expect(screen.queryByRole('heading', { name: /failed/i })).toBeNull();
  });
});

describe('ActionDialog schedule warnings & typed WIPE preservation', () => {
  it('preserves typed WIPE confirmation AND warns immediately at closing even if seen 5 min ago', () => {
    const now = Date.UTC(2026, 11, 27, 15, 46, 0);
    const device = {
      number: 'WH-7',
      description: 'Dock tablet',
      lastUpdate: now - 5 * MIN,
      quietFrom: now - MIN,
      quietUntil: now + 15 * HOUR,
    };
    const onSend = vi.fn();

    render(
      <ActionDialog
        open
        template={TEMPLATE.wipe}
        device={device}
        busy={false}
        now={now}
        onCancel={() => undefined}
        onSend={onSend}
      />,
    );

    const dialog = screen.getByRole('alertdialog');
    expect(dialog.textContent).toContain('Outside connectivity schedule');
    expect(dialog.textContent).toContain('will not pick up the command until its window opens around');

    // Typed WIPE confirmation is intact: button disabled until "WIPE" is typed.
    const confirmBtn = within(dialog).getByRole<HTMLButtonElement>('button', { name: 'Factory reset' });
    expect(confirmBtn.disabled).toBe(true);
    const input = within(dialog).getByRole('textbox');
    fireEvent.change(input, { target: { value: 'WIPE' } });
    expect(confirmBtn.disabled).toBe(false);
    fireEvent.click(confirmBtn);
    expect(onSend).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['reboot', TEMPLATE.reboot],
    ['ring', TEMPLATE.ring],
    ['ring-stop', TEMPLATE['ring-stop']],
    ['alert', TEMPLATE.alert],
  ])('warns that 60-minute ephemeral command (%s) will expire before opening when quietUntil > now + 60m', (_, tmpl) => {
    const now = Date.UTC(2026, 11, 27, 16, 0, 0);
    const device = {
      number: 'WH-8',
      lastUpdate: now - 10 * MIN,
      quietFrom: now - 15 * MIN,
      quietUntil: now + 4 * HOUR,
    };

    render(
      <ActionDialog
        open
        template={tmpl}
        device={device}
        busy={false}
        now={now}
        onCancel={() => undefined}
        onSend={() => undefined}
      />,
    );

    const dialog = screen.getByRole(tmpl.danger ? 'alertdialog' : 'dialog');
    expect(dialog.textContent).toContain('expires after 60 minutes, before the connectivity window opens');
  });

  it('shows "Waiting for check-in" during opening grace and never names a past opening time', () => {
    const now = Date.UTC(2026, 11, 28, 7, 25, 0);
    const quietFrom = now - 15 * HOUR;
    const quietUntil = now - 10 * MIN; // 10 min ago
    const device = {
      number: 'WH-9',
      lastUpdate: quietFrom - 5 * MIN,
      quietFrom,
      quietUntil,
    };

    render(
      <ActionDialog
        open
        template={TEMPLATE.reboot}
        device={device}
        busy={false}
        now={now}
        onCancel={() => undefined}
        onSend={() => undefined}
      />,
    );

    const dialog = screen.getByRole('alertdialog');
    expect(dialog.textContent).toContain('Waiting for check-in');
    expect(dialog.textContent).not.toContain('opens around');
  });
});

describe('BulkModals and DeployModal schedule delay warnings', () => {
  it('warns about quiet selected devices on bulk Lock and 60-min expiry on bulk Reboot', async () => {
    const now = Date.now();
    const quietFrom = now - 15 * MIN;
    const quietUntil = now + 5 * HOUR;
    stubApi(() => null);
    render(
      <ToastProvider>
        <RunActionModal
          deviceIds={[1, 2, 3]}
          devices={[
            { id: 1, configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
            { id: 2, configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
            { id: 3, configurationId: 3, lastUpdate: now - MIN },
          ]}
          onClose={() => undefined}
          onDone={() => undefined}
        />
      </ToastProvider>,
    );

    fireEvent.click(await screen.findByRole('button', { name: /^Lock\b/ }));
    const lockDlg = await screen.findByRole('dialog', { name: 'Lock device?' });
    expect(lockDlg.textContent).toContain('2 of 3 selected devices are outside their connectivity schedule');

    fireEvent.click(within(lockDlg).getByRole('button', { name: 'Back' }));
    fireEvent.click(await screen.findByRole('button', { name: /^Reboot\b/ }));
    const rebootDlg = await screen.findByRole('dialog', { name: 'Reboot device?' });
    expect(rebootDlg.textContent).toContain('expires after 60 minutes');
    expect(rebootDlg.textContent).toContain('2 selected devices are outside their connectivity schedule');
    await settled();
  });

  it('shows Outside schedule dot and APK wait notice in DeployModal when quiet devices are picked', async () => {
    const now = Date.now();
    const quietFrom = now - 15 * MIN;
    const quietUntil = now + 5 * HOUR;
    stubApi((path) =>
      path.includes('/devices/search')
        ? {
            devices: {
              items: [
                { id: 1, number: 'Q-1', description: 'Classroom', lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
                { id: 2, number: 'ON-1', description: 'Lobby', lastUpdate: now - MIN },
              ],
            },
          }
        : null,
    );

    render(
      <ToastProvider>
        <DeployModal
          subject={{ label: 'Scanner', packageName: 'com.acme.scanner', url: 'https://cdn.example.com/scanner.apk' }}
          modes={{ devices: true, configuration: false }}
          onClose={() => undefined}
        />
      </ToastProvider>,
    );

    const qRow = (await screen.findByText('Q-1')).closest('label')!;
    await settled();
    expect(qRow.querySelector('.v2-visually-hidden')?.textContent).toBe('Outside schedule, ');
    expect(qRow.querySelector('.v2-sdot')?.className).toContain('v2-sdot--half');

    fireEvent.click(within(qRow).getByRole('checkbox'));
    expect(screen.getByText(/1 selected device is outside their connectivity schedule/)).toBeTruthy();
    expect(screen.getByText(/APK downloads and installs wait until their connectivity window opens/)).toBeTruthy();
  });
});
