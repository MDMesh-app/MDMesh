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
});
