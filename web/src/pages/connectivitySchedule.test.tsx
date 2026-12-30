import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { createIntl, createIntlCache } from 'react-intl';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { bulkToast, capabilityWaitText } from '../api/commands';
import { configReachMessages } from '../api/configurations';
import type { DeviceView } from '../api/devices';
import { AppRoutes } from '../App';
import { notConnected } from '../data/presence';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { ActionDialog } from '../ui/ActionDialog';
import { RunActionModal } from '../ui/BulkModals';
import { CommandPaletteProvider, useCommandPalette } from '../ui/CommandPalette';
import { DeployModal } from '../ui/DeployModal';
import { ToastProvider } from '../ui/toast';
import { ConfigPanel, RemoteActions, TEMPLATE } from './DeviceDetailControl';

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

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

describe('Round 1 review regressions (closing boundaries, Ring/syncApps, capped Overview, forced-colors, reach copy)', () => {
  it('blocks WIPE dispatch and displays schedule warning when quietFrom passes before Confirm click, then allows explicit second Confirm', () => {
    vi.useFakeTimers();
    const t0 = Date.UTC(2026, 11, 27, 15, 44, 57, 500);
    vi.setSystemTime(t0);
    const quietFrom = t0 + 2500;
    const quietUntil = quietFrom + 5 * HOUR;
    const onSend = vi.fn();

    render(
      <ActionDialog
        open
        template={TEMPLATE.wipe}
        device={{ number: 'WH-7', description: 'Dock', lastUpdate: t0 - 60_000, quietFrom, quietUntil }}
        busy={false}
        onCancel={() => undefined}
        onSend={onSend}
      />,
    );

    const dialog = screen.getByRole('alertdialog');
    expect(dialog.textContent).not.toContain('Outside connectivity schedule');
    fireEvent.change(within(dialog).getByRole('textbox'), { target: { value: 'WIPE' } });

    // System clock crosses quietFrom before Confirm click (simulating click right after closing).
    vi.setSystemTime(quietFrom + 500);
    const confirmBtn = within(dialog).getByRole('button', { name: 'Factory reset' });
    fireEvent.click(confirmBtn);
    expect(onSend).not.toHaveBeenCalled();
    expect(dialog.textContent).toContain('Outside connectivity schedule');

    // Explicit second Confirm after seeing the rendered warning dispatches.
    fireEvent.click(confirmBtn);
    expect(onSend).toHaveBeenCalledTimes(1);
  });

  it('updates ActionDialog warning banner live via boundary timer when quietFrom arrives while open', () => {
    vi.useFakeTimers();
    const t0 = Date.UTC(2026, 11, 27, 15, 44, 57, 500);
    vi.setSystemTime(t0);
    const quietFrom = t0 + 2500;
    const quietUntil = quietFrom + 5 * HOUR;

    render(
      <ActionDialog
        open
        template={TEMPLATE.wipe}
        device={{ number: 'WH-7', lastUpdate: t0 - 60_000, quietFrom, quietUntil }}
        busy={false}
        onCancel={() => undefined}
        onSend={() => undefined}
      />,
    );

    const dialog = screen.getByRole('alertdialog');
    expect(dialog.textContent).not.toContain('Outside connectivity schedule');

    act(() => {
      vi.advanceTimersByTime(2600);
    });
    expect(dialog.textContent).toContain('Outside connectivity schedule');
  });

  it('blocks bulk Lock submit when a selected device enters quiet hours while BulkModals is open, then sends on re-confirm', async () => {
    vi.useFakeTimers();
    const t0 = Date.UTC(2026, 11, 27, 15, 44, 57, 500);
    vi.setSystemTime(t0);
    const quietFrom = t0 + 2500;
    const quietUntil = quietFrom + 5 * HOUR;
    const bulkPosts: unknown[] = [];
    stubApi((url, init) => {
      if (url.includes('/bulk/commands') && init?.method === 'POST') {
        bulkPosts.push(JSON.parse(String(init.body)));
        return { queued: 2, skipped: [] };
      }
      return null;
    });

    render(
      <ToastProvider>
        <RunActionModal
          deviceIds={[1, 2]}
          devices={[
            { id: 1, configurationId: 3, lastUpdate: t0 - 60_000, quietFrom, quietUntil },
            { id: 2, configurationId: 3, lastUpdate: t0 - 60_000 },
          ]}
          onClose={() => undefined}
          onDone={() => undefined}
        />
      </ToastProvider>,
    );

    fireEvent.click(screen.getByRole('button', { name: /^Lock\b/ }));
    const lockDlg = screen.getByRole('dialog', { name: 'Lock device?' });
    expect(lockDlg.textContent).not.toContain('outside their connectivity schedule');

    // Cross quietFrom without waiting for timer, then click confirm -> blocked and warning appears.
    vi.setSystemTime(quietFrom + 500);
    const sendBtn = within(lockDlg).getByRole('button', { name: 'Lock 2 devices' });
    fireEvent.click(sendBtn);
    expect(bulkPosts).toHaveLength(0);
    expect(lockDlg.textContent).toContain('1 of 2 selected devices is outside their connectivity schedule');

    // Second click after seeing the warning dispatches.
    vi.useRealTimers();
    fireEvent.click(sendBtn);
    await waitFor(() => expect(bulkPosts).toHaveLength(1));
    await settled();
  });

  it('opens review dialog immediately when Ring is clicked 700ms after quietFrom without waiting for the 30s clock poll', async () => {
    const t0 = Date.now();
    // Device loads 500ms BEFORE quietFrom; page renders while open, then clock crosses quietFrom + 700ms.
    const quietFrom = t0 + 500;
    const quietUntil = quietFrom + 5 * HOUR;
    const dev: DeviceView = {
      id: 24,
      number: 'RING-EDGE',
      description: 'Boundary scanner',
      configurationId: 3,
      lastUpdate: t0 - 2 * MIN,
      quietFrom,
      quietUntil,
    };
    const posted: unknown[] = [];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [dev], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
      if (p === '/devices/number/RING-EDGE') return dev;
      if (p === '/configurations/3') return { id: 3, name: 'Warehouse' };
      if (p.endsWith('/state')) return { screenOn: true, locked: false, kioskActive: false, wsConnected: true, quietFrom, quietUntil };
      if (p.endsWith('/commands') && init?.method === 'POST') {
        posted.push(JSON.parse(String(init.body)));
        return { id: 101, type: 'device.ring', status: 'pending' };
      }
      if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices/RING-EDGE', user: ROLES.admin });
    const ringBtn = await screen.findByRole('button', { name: 'Ring' }, LOAD);
    await settled();

    // Advance Date.now() to 700ms past quietFrom without waiting for the 30s useNow poll.
    vi.spyOn(Date, 'now').mockReturnValue(quietFrom + 700);
    fireEvent.click(ringBtn);
    const dlg = await screen.findByRole('dialog', { name: 'Ring' }, LOAD);
    expect(dlg.textContent).toContain('expires after 60 minutes');
    expect(posted).toHaveLength(0);
    await settled();
  });

  it('opens review dialog on Ring 30m before opening AND right after quietFrom without waiting 30s; 5h-away Ring toast never promises pickup at opening', async () => {
    const baseNow = Date.now();
    // Case A: quiet window opens in 30 minutes (< 60 min). Ring must STILL open review dialog!
    const quietFromA = baseNow - 10 * MIN;
    const quietUntilA = baseNow + 30 * MIN;
    const devA: DeviceView = {
      id: 21,
      number: 'RING-30',
      description: 'Dock 30',
      configurationId: 3,
      lastUpdate: quietFromA - 5 * MIN,
      quietFrom: quietFromA,
      quietUntil: quietUntilA,
    };
    const postedA: string[] = [];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [devA], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
      if (p === '/devices/number/RING-30') return devA;
      if (p === '/configurations/3') return { id: 3, name: 'Warehouse' };
      if (p.endsWith('/state')) return { screenOn: false, locked: true, kioskActive: false, wsConnected: false, quietFrom: quietFromA, quietUntil: quietUntilA };
      if (p.endsWith('/commands') && init?.method === 'POST') {
        postedA.push(String(init.body));
        return { id: 99, type: 'device.ring', status: 'pending', expiresAt: Date.now() + 60 * MIN };
      }
      if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
      return null;
    });

    const { unmount } = renderInConsole(<AppRoutes />, { path: '/devices/RING-30', user: ROLES.admin });
    const ringBtn = await screen.findByRole('button', { name: 'Ring' }, LOAD);
    await settled();
    fireEvent.click(ringBtn);
    const dlg = await screen.findByRole('dialog', { name: 'Ring' }, LOAD);
    expect(dlg.textContent).toContain('Outside connectivity schedule');
    expect(postedA).toHaveLength(0);
    unmount();

    // Case B: quiet window opens in 5 hours (> 60 min). Confirming Ring must NOT promise pickup at opening.
    const quietFromB = baseNow - 5 * MIN;
    const quietUntilB = baseNow + 5 * HOUR;
    const devB: DeviceView = {
      id: 22,
      number: 'RING-5H',
      description: 'Dock 5H',
      configurationId: 3,
      lastUpdate: quietFromB - 5 * MIN,
      quietFrom: quietFromB,
      quietUntil: quietUntilB,
    };
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [devB], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
      if (p === '/devices/number/RING-5H') return devB;
      if (p === '/configurations/3') return { id: 3, name: 'Warehouse' };
      if (p.endsWith('/state')) return { screenOn: false, locked: true, kioskActive: false, wsConnected: false, quietFrom: quietFromB, quietUntil: quietUntilB };
      if (p.endsWith('/commands') && init?.method === 'POST') {
        return { id: 100, type: 'device.ring', status: 'pending', expiresAt: baseNow + 60 * MIN };
      }
      if (p.endsWith('/sync') && init?.method === 'POST') {
        return { connected: false, powerMode: 'alwaysOn', quietFrom: quietFromB, quietUntil: quietUntilB };
      }
      if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices/RING-5H', user: ROLES.admin });
    const ringBtnB = await screen.findByRole('button', { name: 'Ring' }, LOAD);
    await settled();
    fireEvent.click(ringBtnB);
    const dlgB = await screen.findByRole('dialog', { name: 'Ring' }, LOAD);
    expect(dlgB.textContent).toContain('expires after 60 minutes');
    fireEvent.click(within(dlgB).getByRole('button', { name: 'Send' }));
    const toastRegion = await screen.findByText(/expires after 60 minutes, before the window opens/i, {}, LOAD);
    expect(toastRegion.textContent).not.toContain('It will pick up the command when its window opens');
    await settled();
  });

  it('gives schedule-aware delayed feedback when Install configuration apps (/syncApps) runs on a quiet device', async () => {
    const now = Date.now();
    const quietFrom = now - 10 * MIN;
    const quietUntil = now + 4 * HOUR;
    const dev: DeviceView = {
      id: 23,
      number: 'APPS-Q',
      description: 'Quiet kiosk',
      configurationId: 3,
      lastUpdate: quietFrom - 5 * MIN,
      quietFrom,
      quietUntil,
    };
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [dev], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
      if (p === '/devices/number/APPS-Q') return dev;
      if (p === '/configurations/3') return { id: 3, name: 'Warehouse' };
      if (p.endsWith('/state')) return { screenOn: false, locked: true, kioskActive: false, wsConnected: false, quietFrom, quietUntil };
      if (p.endsWith('/syncApps') && init?.method === 'POST') return { queued: 2, failed: 0 };
      if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices/APPS-Q', user: ROLES.admin });
    const installBtn = await screen.findByRole('button', { name: /Install configuration apps/i }, LOAD);
    await settled();
    fireEvent.click(installBtn);
    expect(
      await screen.findByText(/app installs wait until the window opens.*safety check-ins skip app installs/i, {}, LOAD),
    ).toBeTruthy();
    await settled();
  });

  it('qualifies capped 2,500-device Overview copy (all 1,000 online AND 998/1/1 mixed) and renders uncounted track bar', async () => {
    const now = Date.now();
    const quietFrom = now - 10 * MIN;
    const quietUntil = now + 4 * HOUR;

    // Case 1: 1,000 loaded (all online) out of 2,500 enrolled (0 quiet)
    const allOnlineItems: DeviceView[] = Array.from({ length: 10 }, (_, i) => ({
      id: i + 1,
      number: `ON-${i + 1}`,
      configurationId: 3,
      lastUpdate: now - 2 * MIN,
    }));
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: allOnlineItems, totalItemsCount: 2500 }, configurations: { 3: { id: 3, name: 'Fleet' } } };
      }
      if (path.includes('/syncSummary')) {
        return [{ configurationId: 3, total: 2500, inSync: 2500, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
      }
      return null;
    });

    const first = renderInConsole(<AppRoutes />, { path: '/', user: ROLES.admin });
    const main1 = within(await screen.findByRole('main'));
    await waitFor(() => expect(main1.getAllByText(/All 10 loaded devices are online and in sync \(2500 enrolled\)/).length).toBeGreaterThanOrEqual(1), LOAD);
    await settled();
    const text1 = screen.getByRole('main').textContent ?? '';
    expect(text1).not.toContain('Every device is online');
    expect(text1).not.toContain('All clear');
    expect(text1).not.toContain('Most of the fleet is healthy');
    // FleetSummary stacked bar renders an uncounted track segment for the unloaded devices.
    const trackSeg1 = document.querySelector<HTMLElement>('.v2-stack__seg.v2-bar--track');
    expect(trackSeg1).toBeTruthy();
    expect(parseFloat(trackSeg1?.style.flexGrow || '0')).toBe(2490);
    first.unmount();

    // Case 2: mixed loaded (8 online, 1 quiet, 1 offline) out of 2,500 enrolled
    const mixedItems: DeviceView[] = [
      ...Array.from({ length: 8 }, (_, i) => ({
        id: i + 1,
        number: `ON-${i + 1}`,
        configurationId: 3,
        lastUpdate: now - 2 * MIN,
      })),
      { id: 9, number: 'Q-1', configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
      { id: 10, number: 'OFF-1', configurationId: 3, lastUpdate: now - 5 * HOUR },
    ];
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: mixedItems, totalItemsCount: 2500 }, configurations: { 3: { id: 3, name: 'Fleet' } } };
      }
      if (path.includes('/syncSummary')) {
        return [{ configurationId: 3, total: 2500, inSync: 2500, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
      }
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/', user: ROLES.admin });
    const main2 = within(await screen.findByRole('main'));
    await waitFor(() => expect(main2.getByText(/among the first 10 of 2500 enrolled/)).toBeTruthy(), LOAD);
    await settled();
    const text2 = screen.getByRole('main').textContent ?? '';
    expect(text2).not.toContain('Most of the fleet is healthy');
    const trackSeg2 = document.querySelector<HTMLElement>('.v2-stack__seg.v2-bar--track');
    expect(parseFloat(trackSeg2?.style.flexGrow || '0')).toBe(2490);
  });

  it('exposes accessible presence labels in CommandPalette options and forced-colors safe CSS rules', async () => {
    const now = Date.now();
    const quietFrom = now - 10 * MIN;
    const quietUntil = now + 4 * HOUR;
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return {
          devices: {
            items: [
              { id: 1, number: 'WH-1', description: 'Tablet WH-1', lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil },
              { id: 2, number: 'WH-2', description: 'Tablet WH-2', lastUpdate: now - 4 * HOUR },
              { id: 3, number: 'WH-3', description: 'Tablet WH-3', lastUpdate: now - 2 * MIN },
            ],
            totalItemsCount: 3,
          },
        };
      }
      if (path.includes('/configurations/search') || path.includes('/applications/search')) return [];
      return null;
    });

    function Trigger() {
      const { openPalette } = useCommandPalette();
      return (
        <button type="button" onClick={openPalette}>
          Open deck
        </button>
      );
    }

    renderInConsole(
      <CommandPaletteProvider>
        <Trigger />
      </CommandPaletteProvider>,
      { path: '/', user: ROLES.admin },
    );

    fireEvent.click(screen.getByRole('button', { name: 'Open deck' }));
    const listbox = await screen.findByRole('listbox', { name: 'Results' }, LOAD);
    await waitFor(() => expect(within(listbox).getByRole('option', { name: /Tablet WH-1.*Outside schedule/i })).toBeTruthy(), LOAD);
    expect(within(listbox).getByRole('option', { name: /Tablet WH-2.*Offline/i })).toBeTruthy();
    expect(within(listbox).getByRole('option', { name: /Tablet WH-3.*Online/i })).toBeTruthy();

    // Verify forced-colors CSS rules exist and avoid linear-gradient for half-dot
    const cmdCss = readFileSync(resolve(import.meta.dirname, '../ui/CommandPalette.css'), 'utf8');
    const segCss = readFileSync(resolve(import.meta.dirname, '../ui/Segmented.css'), 'utf8');
    const navCss = readFileSync(resolve(import.meta.dirname, '../ui/SectionNav.css'), 'utf8');
    const inpCss = readFileSync(resolve(import.meta.dirname, '../ui/Input.css'), 'utf8');
    expect(cmdCss).not.toContain('linear-gradient');
    expect(cmdCss).toContain('@media (forced-colors: active)');
    expect(segCss).toMatch(/\.v2-seg__opt\.is-selected:focus-visible/);
    expect(navCss).toMatch(/\.v2-secnav__item\.is-current:focus-visible/);
    expect(inpCss).toMatch(/\.v2-input:focus-visible/);
    await settled();
  });

  it('qualifies configReachMessages and notConnected for quiet-hours delivery and 60-minute expiry', () => {
    const intl = createIntl({ locale: 'en', messages: {} }, createIntlCache());
    const savedText = intl.formatMessage(configReachMessages.saved, { name: 'Warehouse' });
    expect(savedText).toContain('quiet hours');
    expect(savedText).toContain('safety check-in');

    const appAddedText = intl.formatMessage(configReachMessages.appAdded, { name: 'Warehouse' });
    expect(appAddedText).toContain('connectivity window opens');
    expect(appAddedText).not.toContain('safety check-in');

    const now = Date.UTC(2026, 11, 27, 16, 0, 0);
    const quiet = { quietFrom: now - 10 * MIN, quietUntil: now + 5 * HOUR };
    const [, ringBody] = notConnected(intl, 'WH-1', 'command', 'alwaysOn', quiet, now, {
      type: 'device.ring',
      expiresAt: now + 60 * MIN,
    });
    expect(ringBody).toContain('expires after 60 minutes');
    expect(ringBody).not.toContain('will pick up the command when its window opens');

    const [, lockBody] = notConnected(intl, 'WH-1', 'command', 'alwaysOn', quiet, now, {
      type: 'device.lock',
      expiresAt: now + 7 * 24 * HOUR,
    });
    expect(lockBody).toContain('will pick up the command when its window opens');
  });

  it('clears the 60-minute expiry warning live in ActionDialog and BulkModals when crossing quietUntil - 60m', async () => {
    vi.useFakeTimers();
    const base = Date.UTC(2026, 11, 27, 20, 0, 0);
    vi.setSystemTime(base);
    const quietFrom = base - 2 * HOUR;
    const quietUntil = base + HOUR + 2_000; // 3,602s until opening

    const onSend = vi.fn();
    const single = render(
      <ActionDialog
        template={TEMPLATE.ring}
        device={{ number: 'WH-1', quietFrom, quietUntil, lastUpdate: quietFrom - 5 * MIN }}
        busy={false}
        onCancel={() => undefined}
        onSend={onSend}
      />,
    );
    expect(screen.getByRole('alert').textContent).toContain('expires after 60 minutes');

    // Advance 5s so 3,597s remain (< 60m): expiry warning clears live without reopening the dialog
    await act(async () => {
      vi.advanceTimersByTime(5_000);
    });
    const updatedAlert = screen.getByRole('alert').textContent ?? '';
    expect(updatedAlert).not.toContain('expires after 60 minutes');
    expect(updatedAlert).toContain('Outside connectivity schedule');
    single.unmount();

    // Now test BulkModals crossing the same quietUntil - 60m threshold on Ring
    vi.setSystemTime(base);
    render(
      <ToastProvider>
        <RunActionModal
          deviceIds={[1]}
          devices={[{ id: 1, quietFrom, quietUntil, lastUpdate: quietFrom - 5 * MIN }]}
          onClose={() => undefined}
          onDone={() => undefined}
        />
      </ToastProvider>,
    );
    fireEvent.click(screen.getByRole('button', { name: /^Ring\b/ }));
    expect(screen.getByRole('alert').textContent).toContain('expires after 60 minutes');

    await act(async () => {
      vi.advanceTimersByTime(5_000);
    });
    const bulkAlert = screen.getByRole('alert').textContent ?? '';
    expect(bulkAlert).not.toContain('expires after 60 minutes');
    expect(bulkAlert).toContain('outside their connectivity schedule');
    vi.useRealTimers();
  });

  it('shows a quiet-hours app-install tooltip on RemoteActions instead of promising delivery at a safety check-in', async () => {
    render(
      <RemoteActions
        busy={false}
        onAction={() => undefined}
        onEnterKiosk={() => undefined}
        kioskReturn={{ offered: false, onReturn: () => undefined }}
        onInstallConfigApps={() => undefined}
        outsideSchedule={true}
        powerMode="alwaysOn"
        powerPending={false}
        configPowerMode={undefined}
        locationMode="passive"
        locationPending={false}
        locationUnknown={false}
        doNotTrack={false}
      />,
    );
    const btn = screen.getByRole('button', { name: 'Install configuration apps' });
    fireEvent.keyDown(document, { key: 'Tab' });
    fireEvent.focus(btn);
    const tip = await screen.findByRole('tooltip');
    expect(tip.textContent).toContain('next scheduled connectivity window opens');
    expect(tip.textContent).toContain('quiet-hours safety check-ins skip app installs');
    expect(tip.textContent).not.toContain('at the next check-in');
  });

  it('uses server expiresAt for single-device missingCapability and avoids hardcoded 1h deadlines in bulk', async () => {
    const intl = createIntl({ locale: 'en', messages: {} }, createIntlCache());
    const now = Date.UTC(2026, 11, 27, 16, 0, 0);
    const sevenDays = now + 7 * 24 * HOUR;
    const singleWithExpiry = capabilityWaitText(intl, undefined, sevenDays, now);
    expect(singleWithExpiry).toContain('stays queued until');
    expect(singleWithExpiry).not.toContain('up to an hour');

    const singleNoExpiry = capabilityWaitText(intl);
    expect(singleNoExpiry).toContain('until it expires');
    expect(singleNoExpiry).not.toContain('up to an hour');

    const [, , bulkBody] = bulkToast(intl, 'Lock', 3, 0, 'Queued for 3 devices.', 2);
    expect(bulkBody).toContain('stays queued for them until it expires');
    expect(bulkBody).not.toContain('up to an hour');

    // End-to-end DeviceDetailPage: missingCapability + 7-day expiresAt + quiet sync response
    const liveNow = Date.now();
    const quietFrom = liveNow - 15 * MIN;
    const quietUntil = liveNow + 5 * HOUR;
    const cmdExpiresAt = liveNow + 7 * 24 * HOUR;
    stubApi((path, init) => {
      if (path.includes('/devices/search')) {
        return {
          devices: {
            items: [{ id: 1, number: 'WH-1', configurationId: 3, lastUpdate: quietFrom - 5 * MIN, quietFrom, quietUntil }],
            totalItemsCount: 1,
          },
          configurations: { 3: { id: 3, name: 'Warehouse' } },
        };
      }
      if (path.endsWith('/state')) {
        return { deviceId: 1, wsConnected: false, powerMode: 'alwaysOn', quietFrom, quietUntil };
      }
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands') && (!init?.method || init.method === 'GET')) return [];
      if (path.endsWith('/commands') && init?.method === 'POST') {
        return { id: 91, status: 'pending', missingCapability: 'device.lock', expiresAt: cmdExpiresAt };
      }
      if (path.includes('/sync') && init?.method === 'POST') {
        return { connected: false, powerMode: 'alwaysOn', quietFrom, quietUntil };
      }
      return null;
    });

    renderInConsole(<AppRoutes />, { path: '/devices/WH-1', user: ROLES.admin });
    const lockBtn = await screen.findByRole('button', { name: 'Lock' }, LOAD);
    fireEvent.click(lockBtn);
    const dlg = await screen.findByRole('alertdialog', { name: 'Lock device?' }, LOAD);
    fireEvent.click(within(dlg).getByRole('button', { name: 'Lock' }));
    const toastRegion = await screen.findByRole('region', { name: 'Notifications' }, LOAD);
    await waitFor(() => expect(toastRegion.textContent).toContain('Lock queued'), LOAD);
    expect(toastRegion.textContent).toContain('stays queued until');
    expect(toastRegion.textContent).not.toContain('up to an hour');
    await settled();
  });
});
