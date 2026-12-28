import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DeviceView } from '../api/devices';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { DeviceInspectorDrawer, InspectorStage } from './DeviceInspectorDrawer';
import { UndoProvider } from './UndoBar';

const DEV_A: DeviceView = {
  id: 1,
  number: 'WH-1',
  description: 'Warehouse 1',
  configurationId: 4,
  lastUpdate: Date.now(),
};

const DEV_B: DeviceView = {
  id: 2,
  number: 'WH-2',
  description: 'Warehouse 2',
  configurationId: 5,
  lastUpdate: Date.now(),
};

const CONFIGS = [
  { id: 4, name: 'Warehouse' },
  { id: 5, name: 'Kiosk' },
];

afterEach(() => {
  vi.restoreAllMocks();
});

describe('DeviceInspectorDrawer & InspectorStage', () => {
  it('sets inert on closed docked slot and returns focus when closing from inside', async () => {
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 80 };
      if (path.endsWith('/telemetry')) return { hardware: { manufacturer: 'Acme', model: 'X1' } };
      if (path.endsWith('/commands')) return [];
      return null;
    });

    function Harness() {
      const [open, setOpen] = useState(false);
      return (
        <UndoProvider>
          <InspectorStage
            open={open}
            inspector={
              <DeviceInspectorDrawer
                device={DEV_A}
                configurations={CONFIGS}
                canEdit
                placement="docked"
                open={open}
                onClose={() => setOpen(false)}
              />
            }
          >
            <button type="button" onClick={() => setOpen(true)}>
              Open inspector
            </button>
          </InspectorStage>
        </UndoProvider>
      );
    }

    const { container } = renderInConsole(<Harness />, { user: ROLES.admin });
    const slot = container.querySelector('.v2-inspect-stage__slot') as HTMLElement;
    const trigger = screen.getByRole('button', { name: 'Open inspector' });

    // Closed: slot is both aria-hidden and inert so Tab cannot enter invisible controls.
    expect(slot.getAttribute('aria-hidden')).toBe('true');
    expect(slot.hasAttribute('inert')).toBe(true);

    act(() => {
      trigger.focus();
    });
    fireEvent.click(trigger);
    expect(slot.hasAttribute('inert')).toBe(false);
    expect(slot.getAttribute('aria-hidden')).toBeNull();
    await settled();

    // Move focus into the drawer, then close via Close inspector button: focus returns to trigger.
    const closeBtn = within(slot).getByRole('button', { name: 'Close inspector' });
    act(() => {
      closeBtn.focus();
    });
    fireEvent.click(closeBtn);

    await waitFor(() => expect(slot.hasAttribute('inert')).toBe(true));
    expect(document.activeElement).toBe(trigger);
  });

  it('still returns focus to trigger if blur with relatedTarget null fires before open flips false', async () => {
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 80 };
      if (path.endsWith('/telemetry')) return { hardware: { manufacturer: 'Acme', model: 'X1' } };
      if (path.endsWith('/commands')) return [];
      return null;
    });

    function Harness() {
      const [open, setOpen] = useState(false);
      return (
        <UndoProvider>
          <InspectorStage
            open={open}
            inspector={
              <DeviceInspectorDrawer
                device={DEV_A}
                configurations={CONFIGS}
                canEdit
                placement="docked"
                open={open}
                onClose={() => setOpen(false)}
              />
            }
          >
            <button type="button" onClick={() => setOpen(true)}>
              Open inspector
            </button>
          </InspectorStage>
        </UndoProvider>
      );
    }

    const { container } = renderInConsole(<Harness />, { user: ROLES.admin });
    const slot = container.querySelector('.v2-inspect-stage__slot') as HTMLElement;
    const trigger = screen.getByRole('button', { name: 'Open inspector' });

    act(() => {
      trigger.focus();
    });
    fireEvent.click(trigger);
    await settled();

    const closeBtn = within(slot).getByRole('button', { name: 'Close inspector' });
    act(() => {
      closeBtn.focus();
    });
    expect(slot.contains(document.activeElement)).toBe(true);

    // Real browsers drop focus to body (blur with relatedTarget: null) when inert is applied
    // to the slot on commit before the close effect runs.
    fireEvent.blur(closeBtn, { relatedTarget: null });
    act(() => {
      closeBtn.blur();
    });
    expect(slot.contains(document.activeElement)).toBe(false);

    fireEvent.click(closeBtn);
    await waitFor(() => expect(slot.hasAttribute('inert')).toBe(true));
    expect(document.activeElement).toBe(trigger);
  });

  it('does not contaminate newly selected device when an earlier device action resolves late', async () => {
    let resolveRing!: () => void;
    const ringHeld = new Promise<void>((r) => {
      resolveRing = r;
    });

    const fetch = stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 75 };
      if (path.endsWith('/telemetry')) return {};
      if (path.includes('/WH-2/commands')) return [{ id: 200, type: 'device.sync', status: 'done', createdAt: Date.now() }];
      if (path.endsWith('/commands')) return [];
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/WH-1/commands') && init?.method === 'POST') {
        await ringHeld;
        return new Response(JSON.stringify({ status: 'OK', message: null, data: { id: 99, status: 'queued' } }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        });
      }
      return base(input, init);
    });

    function Switcher() {
      const [dev, setDev] = useState<DeviceView>(DEV_A);
      return (
        <UndoProvider>
          <button type="button" onClick={() => setDev(DEV_B)}>
            Switch to WH-2
          </button>
          <DeviceInspectorDrawer device={dev} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
        </UndoProvider>
      );
    }

    renderInConsole(<Switcher />, { user: ROLES.admin });
    await screen.findByText('No recent commands queued for this device.');
    await settled();

    // Trigger Ring on WH-1 while held, then switch to WH-2 before WH-1's POST resolves.
    fireEvent.click(screen.getByRole('button', { name: 'Ring' }));
    fireEvent.click(screen.getByRole('button', { name: 'Switch to WH-2' }));
    await screen.findByText('WH-2');
    await screen.findByText('Sync configuration');

    // Now let WH-1's Ring resolve: it must NOT appear in WH-2's live command stream.
    resolveRing();
    await settled();
    const stream = within(screen.getByRole('region', { name: 'Command stream' }));
    expect(stream.queryByText('Ring')).toBeNull();
    expect(stream.getByText('Sync configuration')).toBeTruthy();
  });

  it('keeps loaded vitals and avoids refetching when parent passes a refreshed device object for the same device', async () => {
    const fetch = stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 88, charging: false };
      if (path.endsWith('/telemetry')) return { hardware: { manufacturer: 'Zebra', model: 'TC52' } };
      if (path.endsWith('/commands')) return [];
      return null;
    });

    function Refresher() {
      const [dev, setDev] = useState<DeviceView>(DEV_A);
      return (
        <UndoProvider>
          <button type="button" onClick={() => setDev({ ...DEV_A, lastUpdate: Date.now() + 1000 })}>
            Refresh device ref
          </button>
          <DeviceInspectorDrawer device={dev} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
        </UndoProvider>
      );
    }

    renderInConsole(<Refresher />, { user: ROLES.admin });
    await screen.findByText('88%');
    await screen.findByText('Zebra TC52');
    await settled();

    const callsBefore = fetch.mock.calls.length;
    fireEvent.click(screen.getByRole('button', { name: 'Refresh device ref' }));
    expect(screen.getByText('88%')).toBeTruthy();
    expect(screen.getByText('Zebra TC52')).toBeTruthy();
    expect(fetch.mock.calls.length).toBe(callsBefore);
  });

  it('gates Edit policy link on configurations permission and preserves Lock prompt copy while closing', async () => {
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 50 };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      return null;
    });

    // Observer lacks configurations permission: Edit policy link must be hidden.
    const obs = renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit={false} placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.observer },
    );
    await screen.findByText('WH-1');
    expect(screen.queryByRole('link', { name: /Edit policy/ })).toBeNull();
    await settled();
    obs.unmount();

    // Admin has configurations permission: Edit policy link shows, and Lock opens ActionDialog instead of inline text.
    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByRole('link', { name: /Edit policy/ });
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Lock' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Lock device?' });
    expect(dialog.textContent).toContain('WH-1');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog', { name: 'Lock device?' })).toBeNull());
  });

  it('falls back to device.agentVersion when live state reports an empty string', async () => {
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 70, agentVersion: '' };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer
          device={{ ...DEV_A, agentVersion: '0.7.0', publicIp: '10.0.0.5' }}
          configurations={CONFIGS}
          canEdit
          placement="docked"
          onClose={() => {}}
        />
      </UndoProvider>,
      { user: ROLES.admin },
    );

    await screen.findByText('v0.7.0');
    await settled();
  });

  it('renders LiveChannelBadge for live/offline states, hides it when wsConnected is absent or device is wiped, and sends ?mode=interactive on Sync now', async () => {
    let syncUrl = '';
    const fetch = stubApi((path, init) => {
      if (init?.method === 'POST' && path.includes('/sync')) {
        syncUrl = path;
        return { connected: true, powerMode: 'alwaysOn' };
      }
      if (path.endsWith('/state')) return { battery: 72, wsConnected: false, powerMode: 'alwaysOn' };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      return null;
    });

    const first = renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );

    expect(await screen.findByRole('button', { name: 'No live channel' })).toBeTruthy();
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Sync now' }));
    await waitFor(() => expect(syncUrl).toContain('/devices/WH-1/sync?mode=interactive'));
    // Optimistically updates live channel status from the sync response.
    expect(await screen.findByRole('button', { name: 'Live' })).toBeTruthy();
    await settled();
    first.unmount();

    // Older server (wsConnected omitted) renders no live channel badge.
    fetch.mockReset();
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 72, powerMode: 'adaptive' };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      return null;
    });
    const legacy = renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByText('72%');
    expect(screen.queryByRole('button', { name: /Live|Checks in|No live channel|Polling/ })).toBeNull();
    await settled();
    legacy.unmount();

    // Wiped device suppresses the live channel badge even if state still has wsConnected.
    stubApi((path) => {
      if (path.endsWith('/state')) return { battery: 72, wsConnected: false, powerMode: 'adaptive' };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      return null;
    });
    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer
          device={{ ...DEV_A, wipedAt: Date.now() }}
          configurations={CONFIGS}
          canEdit
          placement="docked"
          onClose={() => {}}
        />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByText('72%');
    expect(screen.queryByRole('button', { name: /Live|Checks in|No live channel|Polling/ })).toBeNull();
    await settled();
  });

  it('cancels a pending command from the Live Command Stream and switches Ring inverse between Cancel ring and Stop ringing', async () => {
    const cancelled: number[] = [];
    const queued: Array<{ type: string }> = [];
    let commands: Array<{ id: number; type: string; status: string; createdAt: number }> = [
      { id: 41, type: 'device.ring', status: 'pending', createdAt: Date.now() - 5_000 },
    ];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname;
      if (p.endsWith('/state')) return { battery: 80 };
      if (p.endsWith('/telemetry')) return {};
      if (p.endsWith('/commands') && (!init?.method || init.method === 'GET')) return commands;
      if (p.endsWith('/commands/41/cancel') && init?.method === 'POST') {
        cancelled.push(41);
        commands = [{ id: 41, type: 'device.ring', status: 'cancelled', createdAt: Date.now() - 5_000 }];
        return {};
      }
      if (p.endsWith('/commands') && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as { type: string };
        queued.push(body);
        return { id: 42 };
      }
      if (p.includes('/sync') && init?.method === 'POST') return { connected: true };
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );

    // Pending device.ring command surfaces both per-row Cancel button and context-aware "Cancel ring" quick action.
    const cancelRingBtn = await screen.findByRole('button', { name: 'Cancel ring' });
    const rowCancelBtn = screen.getByRole('button', { name: /Cancel Ring/ });
    expect(rowCancelBtn).toBeTruthy();

    fireEvent.click(cancelRingBtn);
    await waitFor(() => expect(cancelled).toEqual([41]));
    expect(queued).toEqual([]);

    // Once no ring is pending, the inverse quick action switches to "Stop ringing" (device.ringStop).
    const stopBtn = await screen.findByRole('button', { name: 'Stop ringing' });
    fireEvent.click(stopBtn);
    await waitFor(() => expect(queued.map((q) => q.type)).toEqual(['device.ringStop']));
    await settled();
  });

  it('wakes the device via forceSync after queueing a command and warns on missingCapability or offline device', async () => {
    const syncs: string[] = [];
    stubApi((path, init) => {
      if (path.endsWith('/state')) return { battery: 80 };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands') && (!init?.method || init.method === 'GET')) return [];
      if (path.endsWith('/commands') && init?.method === 'POST') {
        return { id: 99, missingCapability: 'device.ring' };
      }
      if (path.includes('/sync') && init?.method === 'POST') {
        syncs.push(path);
        return { connected: false };
      }
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByText('80%');
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Ring' }));
    await waitFor(() => expect(syncs.length).toBeGreaterThanOrEqual(1));
    const alerts = await screen.findByRole('region', { name: 'Notifications' });
    expect(alerts.textContent).toContain('Ring device queued');
    expect(alerts.textContent).toContain('agent doesn’t report');
    await settled();
  });

  it('does not push a broken null-config Undo entry when assigning a previously unassigned device', async () => {
    const updates: Array<{ configurationId: unknown }> = [];
    stubApi((path, init) => {
      if (path.endsWith('/state')) return { battery: 80 };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands')) return [];
      if (path.endsWith('/devices') && init?.method === 'PUT') {
        updates.push(JSON.parse(String(init.body)));
        return {};
      }
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer
          device={{ ...DEV_A, configurationId: undefined }}
          configurations={CONFIGS}
          canEdit
          placement="docked"
          onClose={() => {}}
        />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByText('80%');
    await settled();

    const picker = screen.getByRole('combobox', { name: 'Device configuration' });
    fireEvent.click(picker);
    fireEvent.click(await screen.findByRole('option', { name: 'Warehouse' }));

    expect(await screen.findByText('Assigned Warehouse')).toBeTruthy();
    expect(updates).toHaveLength(1);
    expect(screen.queryByRole('button', { name: 'Undo' })).toBeNull();
    await settled();
  });

  it('does not let drawer Escape close a busy Lock ActionDialog, keeps pending Ring focusable, and closes confirmation when drawer closes', async () => {
    let releaseLock!: () => void;
    let releaseRing!: () => void;
    const fetch = stubApi((path, init) => {
      if (path.endsWith('/state')) return { battery: 80 };
      if (path.endsWith('/telemetry')) return {};
      if (path.endsWith('/commands') && (!init?.method || init.method === 'GET')) return [];
      if (path.includes('/sync') && init?.method === 'POST') return { connected: true };
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (String(input).endsWith('/commands') && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as { type: string };
        if (body.type === 'device.lock') {
          return new Promise<Response>((resolve) => {
            releaseLock = () =>
              resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: { id: 51 } }), { status: 200 }));
          });
        }
        if (body.type === 'device.ring') {
          return new Promise<Response>((resolve) => {
            releaseRing = () =>
              resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: { id: 52 } }), { status: 200 }));
          });
        }
      }
      return base(input, init);
    });

    const onClose = vi.fn();
    let setDrawerOpen!: (next: boolean) => void;
    function Harness() {
      const [drawerOpen, setOpen] = useState(true);
      setDrawerOpen = setOpen;
      return (
        <UndoProvider>
          <DeviceInspectorDrawer open={drawerOpen} device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={onClose} />
        </UndoProvider>
      );
    }
    renderInConsole(<Harness />, { user: ROLES.admin });
    await screen.findByText('80%');
    await settled();

    // 1) Ring button stays focusable (aria-disabled, NOT native disabled) while pending.
    const ringBtn = screen.getByRole('button', { name: 'Ring' });
    fireEvent.click(ringBtn);
    await waitFor(() => expect(ringBtn.getAttribute('aria-disabled')).toBe('true'));
    expect(ringBtn.hasAttribute('disabled')).toBe(false);
    releaseRing();
    await waitFor(() => expect(ringBtn.getAttribute('aria-disabled')).toBeNull());
    await settled();

    // 2) Opening Lock confirmation and closing the drawer closes the confirmation too.
    fireEvent.click(screen.getByRole('button', { name: 'Lock' }));
    const dlg = await screen.findByRole('alertdialog', { name: 'Lock device?' });
    act(() => setDrawerOpen(false));
    await waitFor(() => expect(screen.queryByRole('alertdialog', { name: 'Lock device?' })).toBeNull());
    expect(dlg).toBeTruthy();

    // 3) Reopen drawer, start a busy Lock request, and verify Escape does NOT dismiss the busy dialog or drawer.
    act(() => setDrawerOpen(true));
    await new Promise((r) => setTimeout(r, 950));
    fireEvent.click(screen.getByRole('button', { name: 'Lock' }));
    const busyDlg = await screen.findByRole('alertdialog', { name: 'Lock device?' });
    const lockConfirmBtn = within(busyDlg).getByRole('button', { name: 'Lock' });
    fireEvent.click(lockConfirmBtn);
    await waitFor(() => expect(lockConfirmBtn.getAttribute('aria-disabled')).toBe('true'));

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.getByRole('alertdialog', { name: 'Lock device?' })).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();

    releaseLock();
    await waitFor(() => expect(screen.queryByRole('alertdialog', { name: 'Lock device?' })).toBeNull());
    await settled();
  }, 15_000);

  it('allows Stop ringing immediately after Ring (bypassing 900ms cooldown) and decays recentRingDelivered after 60s', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const queued: string[] = [];
    const now = Date.now();
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname;
      if (p.endsWith('/state')) return { battery: 80 };
      if (p.endsWith('/telemetry')) return {};
      if (p.endsWith('/commands') && (!init?.method || init.method === 'GET')) {
        return [{ id: 88, type: 'device.ring', status: 'done', completedAt: now - 5_000, createdAt: now - 10_000 }];
      }
      if (p.endsWith('/commands') && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as { type: string };
        queued.push(body.type);
        return { id: 89 + queued.length };
      }
      if (p.includes('/sync') && init?.method === 'POST') return { connected: true };
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer open device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );

    const stopBtn = await screen.findByRole('button', { name: 'Stop ringing' });
    // Recently delivered ring elevates Stop ringing to primary variant.
    await waitFor(() => expect(stopBtn.className).toContain('v2-btn--primary'));

    // Fire Ring, wait for its request to finish, then immediately click Stop ringing within the 900ms cooldown window — must NOT be dropped.
    fireEvent.click(screen.getByRole('button', { name: 'Ring' }));
    await waitFor(() => expect(queued).toEqual(['device.ring']));
    await waitFor(() => expect((screen.getByRole('button', { name: 'Stop ringing' }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole('button', { name: 'Stop ringing' }));
    await waitFor(() => expect(queued).toEqual(['device.ring', 'device.ringStop']));

    vi.useRealTimers();
    await settled();
  });

  it('automatically decays recentRingDelivered emphasis after 60 seconds via useNow', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: false });
    const start = Date.now();
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname;
      if (p.endsWith('/state')) return { battery: 80 };
      if (p.endsWith('/telemetry')) return {};
      if (p.endsWith('/commands') && (!init?.method || init.method === 'GET')) {
        return [{ id: 91, type: 'device.ring', status: 'done', completedAt: start - 5_000, createdAt: start - 8_000 }];
      }
      return null;
    });

    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer open device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );

    await vi.waitFor(() => {
      expect(screen.getByRole('button', { name: 'Stop ringing' }).className).toContain('v2-btn--primary');
    });

    await vi.advanceTimersByTimeAsync(62_000);
    expect(screen.getByRole('button', { name: 'Stop ringing' }).className).not.toContain('v2-btn--primary');
    vi.useRealTimers();
  });
});
