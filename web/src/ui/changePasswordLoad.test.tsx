// The Change password dialog is its own chunk. A download that fails (a flaky network, a console updated while the tab
// was open) says so in a toast; the console around it keeps working.
import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

vi.mock('../pages/settings/ChangePasswordModal', () => {
  throw new TypeError('Failed to fetch dynamically imported module: ChangePasswordModal.js');
});

describe('Change password whose chunk fails to load', () => {
  it('keeps the console, and says so in a toast', async () => {
    stubApi(() => null);
    renderInConsole(<AppRoutes />, { path: '/devices' });
    const trigger = await screen.findByRole('button', { name: /Account/ });
    trigger.focus();
    fireEvent.keyDown(trigger, { key: 'Enter' });
    fireEvent.click(within(screen.getByRole('menu')).getByRole('menuitem', { name: 'Change password' }));
    expect(await screen.findByText('Couldn’t open Change password')).toBeTruthy();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeTruthy();
    expect(screen.queryByRole('dialog')).toBeNull();
    await settled();
  });
});
