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

    // Admin has configurations permission: Edit policy link shows, and cancelling Lock keeps Lock copy while collapsing.
    renderInConsole(
      <UndoProvider>
        <DeviceInspectorDrawer device={DEV_A} configurations={CONFIGS} canEdit placement="docked" onClose={() => {}} />
      </UndoProvider>,
      { user: ROLES.admin },
    );
    await screen.findByRole('link', { name: /Edit policy/ });
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Lock' }));
    expect(screen.getByText('Lock WH-1’s screen now?')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByText(/Restart WH-1/)).toBeNull();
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
});
