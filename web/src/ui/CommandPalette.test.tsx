import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import axe from 'axe-core';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { clearSwr } from '../data/swrCache';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { CommandDeckTrigger, CommandPaletteProvider } from './CommandPalette';

const DEVICE_A = { id: 1, number: 'WH-1', description: 'Warehouse A', configurationId: 3, lastUpdate: Date.now() };
const DEVICE_B = { id: 2, number: 'LAB-2', description: 'Lab B', configurationId: 3, lastUpdate: Date.now() };

afterEach(() => {
  vi.restoreAllMocks();
});

function renderDeck(user = ROLES.admin) {
  return renderInConsole(
    <CommandPaletteProvider>
      <CommandDeckTrigger />
      <button type="button">Outside button</button>
    </CommandPaletteProvider>,
    { user },
  );
}

describe('CommandPalette', () => {
  it('CommandDeckTrigger passes axe label-content-name-mismatch and button-name', async () => {
    const { container } = renderDeck();
    const trigger = screen.getByRole('button', { name: 'Search' });
    expect(trigger.getAttribute('aria-label')).toBeNull();
    const res = await axe.run(container, {
      runOnly: { type: 'rule', values: ['label-content-name-mismatch', 'button-name'] },
    });
    expect(res.violations).toEqual([]);
  });

  it('gates protected fetches and navigation entries by role permissions', async () => {
    const fetch = stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: [DEVICE_A], totalItemsCount: 1 }, configurations: {} };
      }
      if (path.includes('/applications/search')) {
        return [{ id: 9, name: 'Scanner', pkg: 'com.acme.scan' }];
      }
      if (path.includes('/configurations/search')) {
        return [{ id: 3, name: 'Warehouse' }];
      }
      return null;
    });

    // Observer has applications + files, but not configurations, edit_devices, or settings.
    renderDeck(ROLES.observer);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    const dialog = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await dialog.findByRole('option', { name: /WH-1/ });
    await settled();

    const calledUrls = fetch.mock.calls.map(([u]) => String(u));
    expect(calledUrls.some((u) => u.includes('/configurations/search'))).toBe(false);
    expect(calledUrls.some((u) => u.includes('/applications/search'))).toBe(true);

    // Search for restricted pages/entities: none of them appear for Observer.
    const input = dialog.getByRole('textbox', { name: 'Search fleet and commands' });
    fireEvent.change(input, { target: { value: 'Configurations' } });
    expect(dialog.queryByRole('option', { name: /Configurations/ })).toBeNull();

    fireEvent.change(input, { target: { value: 'Enroll' } });
    expect(dialog.queryByRole('option', { name: /Enroll device/ })).toBeNull();

    fireEvent.change(input, { target: { value: 'Users' } });
    expect(dialog.queryByRole('option', { name: /^Users/ })).toBeNull();

    fireEvent.change(input, { target: { value: 'Apps' } });
    expect(dialog.getByRole('option', { name: /Apps/ })).toBeTruthy();

    fireEvent.change(input, { target: { value: 'Settings' } });
    expect(dialog.getByRole('option', { name: /Settings/ })).toBeTruthy();
  });

  it('displays totalItemsCount instead of the 100-item page slice length', async () => {
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: [DEVICE_A], totalItemsCount: 250 }, configurations: {} };
      }
      if (path.includes('/configurations/search')) return [{ id: 3, name: 'Warehouse' }];
      if (path.includes('/applications/search')) return [];
      return null;
    });

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    const dialog = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await dialog.findByText(/250 devices/);
    expect(dialog.getByRole('option', { name: /250 enrolled/ })).toBeTruthy();
    await settled();
  });

  it('uses SWR cache so clearSwr() purges previous session data', async () => {
    let currentDevice = DEVICE_A;
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: [currentDevice], totalItemsCount: 1 }, configurations: {} };
      }
      return [];
    });

    const first = renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d1 = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await d1.findByRole('option', { name: /WH-1/ });
    await settled();
    first.unmount();

    clearSwr();
    currentDevice = DEVICE_B;

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d2 = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await d2.findByRole('option', { name: /LAB-2/ });
    expect(d2.queryByRole('option', { name: /WH-1/ })).toBeNull();
    await settled();
  });

  it('closes on window Escape and traps Tab inside the dialog', async () => {
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: [DEVICE_A], totalItemsCount: 1 }, configurations: {} };
      }
      return [];
    });

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const dialogEl = await screen.findByRole('dialog', { name: 'MDMesh command palette' });
    const dialog = within(dialogEl);
    const input = dialog.getByRole('textbox', { name: 'Search fleet and commands' });
    await dialog.findByRole('option', { name: /WH-1/ });
    await settled();

    const options = dialog.getAllByRole('option');
    const lastOption = options[options.length - 1];

    // Shift+Tab from the first focusable element wraps to the last focusable element inside the dialog.
    act(() => {
      input.focus();
    });
    fireEvent.keyDown(window, { key: 'Tab', shiftKey: true });
    expect(document.activeElement).toBe(lastOption);

    // Tab from the last focusable element wraps back to the input.
    fireEvent.keyDown(window, { key: 'Tab' });
    expect(document.activeElement).toBe(input);

    // Escape on window closes even when focus is on an option (not the input).
    act(() => {
      lastOption.focus();
    });
    fireEvent.keyDown(window, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'MDMesh command palette' })).toBeNull());
  });

  it('hits the SWR cache on reopen with zero loading state or duplicate fetch', async () => {
    clearSwr();
    const fetch = stubApi((path) => {
      if (path.includes('/devices/search')) {
        return { devices: { items: [DEVICE_A], totalItemsCount: 1 }, configurations: {} };
      }
      if (path.includes('/configurations/search')) return [{ id: 3, name: 'Warehouse' }];
      if (path.includes('/applications/search')) return [];
      return null;
    });

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d1 = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await d1.findByRole('option', { name: /Warehouse A/ });
    await settled();
    const callsAfterFirst = fetch.mock.calls.length;

    fireEvent.keyDown(window, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'MDMesh command palette' })).toBeNull());

    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d2 = within(screen.getByRole('dialog', { name: 'MDMesh command palette' }));
    // Cached immediately on first render without showing "Syncing" or re-fetching.
    expect(d2.queryByText('Syncing')).toBeNull();
    expect(d2.getByRole('option', { name: /Warehouse A/ })).toBeTruthy();
    expect(fetch.mock.calls.length).toBe(callsAfterFirst);
  });

  it('surfaces enriched device, configuration, and app metadata with SVG return icons', async () => {
    clearSwr();
    const offlineAt = Date.now() - 2 * 60 * 60 * 1000;
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return {
          devices: {
            items: [
              {
                id: 1,
                number: 'WH-01',
                description: 'Dock Scanner',
                configurationId: 3,
                lastUpdate: Date.now(),
                kioskMode: true,
                agentVersion: '0.7.0',
                androidVersion: '14',
                publicIp: '198.51.100.42',
              },
              {
                id: 2,
                number: 'WH-02',
                configurationId: 3,
                lastUpdate: offlineAt,
              },
            ],
            totalItemsCount: 2,
          },
          configurations: {},
        };
      }
      if (path.includes('/configurations/search')) {
        return [{ id: 3, name: 'Warehouse', kioskMode: true }];
      }
      if (path.includes('/applications/search')) {
        return [
          { id: 9, name: 'Scanner', pkg: 'com.acme.scan', version: '2.1.0', type: 'app', system: false },
          { id: 10, name: 'Portal', pkg: 'com.acme.web', type: 'web' },
        ];
      }
      return null;
    });

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const dialogEl = await screen.findByRole('dialog', { name: 'MDMesh command palette' });
    const dialog = within(dialogEl);

    // Device leads with description, shows mono code wrapped inside .v2-cmd__primary so narrow layouts stack it cleanly instead of hiding it.
    const devRow = await dialog.findByRole('option', { name: /Dock Scanner/ });
    const primary = devRow.querySelector('.v2-cmd__primary');
    expect(primary).toBeTruthy();
    expect(primary?.querySelector('.v2-cmd__label')?.textContent).toBe('Dock Scanner');
    expect(primary?.querySelector('.v2-cmd__code')?.textContent).toBe('WH-01');
    expect(devRow.querySelector('.v2-cmd__pill')?.textContent).toBe('Kiosk');
    expect(devRow.textContent).toContain('Agent 0.7.0');

    // Offline device shows recency.
    const offlineRow = dialog.getByRole('option', { name: /WH-02/ });
    expect(offlineRow.querySelector('.v2-cmd__recency')?.textContent).toContain('2h ago');

    // Configuration shows derived assigned & online counts plus Kiosk pill.
    const cfgGroup = within(dialog.getByRole('group', { name: 'Configurations' }));
    const cfgRow = cfgGroup.getByRole('option', { name: /Warehouse/ });
    expect(cfgRow.querySelector('.v2-cmd__pill')?.textContent).toBe('Kiosk');
    expect(cfgRow.textContent).toContain('2 devices · 1 online');

    // Return keycap uses an SVG icon, never raw Unicode ↵.
    expect(dialogEl.textContent).not.toContain('↵');
    expect(dialogEl.querySelector('.v2-cmd__enter svg')).toBeTruthy();
    expect(dialogEl.querySelector('.v2-cmd__foot kbd svg')).toBeTruthy();

    // Searching by publicIp finds the device.
    const input = dialog.getByRole('textbox', { name: 'Search fleet and commands' });
    fireEvent.change(input, { target: { value: '198.51.100.42' } });
    expect(dialog.getByRole('option', { name: /Dock Scanner/ })).toBeTruthy();

    // Searching for apps shows mono pkg, version, and category.
    fireEvent.change(input, { target: { value: 'Scanner' } });
    const appGroup = within(dialog.getByRole('group', { name: 'Apps' }));
    const appRow = appGroup.getByRole('option', { name: /Scanner/ });
    expect(appRow.textContent).toContain('com.acme.scan · v2.1.0 · Uploaded');
    await settled();
  });

  it('omits derived configuration device counts when the fleet exceeds the 100-device page limit', async () => {
    clearSwr();
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        return {
          devices: {
            items: [
              { id: 1, number: 'WH-01', configurationId: 3, lastUpdate: Date.now() },
              { id: 2, number: 'WH-02', configurationId: 3, lastUpdate: Date.now() },
            ],
            totalItemsCount: 150,
          },
          configurations: {},
        };
      }
      if (path.includes('/configurations/search')) {
        return [{ id: 3, name: 'Warehouse', description: 'Floor scanners' }];
      }
      if (path.includes('/applications/search')) return [];
      return null;
    });

    renderDeck(ROLES.admin);
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    const cfgGroup = within(await dialog.findByRole('group', { name: 'Configurations' }));
    const cfgRow = cfgGroup.getByRole('option', { name: /Warehouse/ });
    expect(cfgRow.textContent).not.toContain('devices');
    expect(cfgRow.textContent).toContain('Floor scanners');
    await settled();
  });

  it('scopes the SWR cache key by signed-in user so switching accounts never shows stale items', async () => {
    clearSwr();
    let activeTenant = 'A';
    stubApi((path) => {
      if (path.includes('/devices/search')) {
        const dev = activeTenant === 'A' ? DEVICE_A : DEVICE_B;
        return { devices: { items: [dev], totalItemsCount: 1 }, configurations: {} };
      }
      if (path.includes('/configurations/search')) return [];
      if (path.includes('/applications/search')) return [];
      return null;
    });

    const first = renderDeck({ ...ROLES.admin, id: 101, login: 'alice' });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d1 = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await d1.findByRole('option', { name: /Warehouse A/ });
    await settled();
    first.unmount();

    activeTenant = 'B';
    renderDeck({ ...ROLES.admin, id: 202, login: 'bob' });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    const d2 = within(await screen.findByRole('dialog', { name: 'MDMesh command palette' }));
    await d2.findByRole('option', { name: /Lab B/ });
    expect(d2.queryByRole('option', { name: /Warehouse A/ })).toBeNull();
    await settled();
  });
});
