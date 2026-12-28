// Principle 6 & 9 — Bottom-left AccountMenu telemetry, width-lock class, and crisp menu item icons.
import { fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { SupervisorProvider } from '../data/useSupervisor';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { Sidebar } from './Sidebar';

afterEach(() => vi.restoreAllMocks());

describe('Sidebar AccountMenu telemetry and icons', () => {
  it('renders live host telemetry, supervisor version/channel/update badge, role/email, and menu item icons', async () => {
    const fetch = stubApi(() => null);
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/update/status')) {
        return new Response(
          JSON.stringify({
            current: '0.6.5',
            latest: '0.7.0',
            updateAvailable: true,
            channel: 'stable',
            verified: true,
            checkedAt: Date.now(),
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      return base(input, init);
    });

    renderInConsole(
      <SupervisorProvider>
        <Sidebar />
      </SupervisorProvider>,
      {
        user: {
          ...ROLES.admin,
          login: 'opsadmin',
          email: 'ops@acme.example',
        },
      },
    );
    await settled();

    const trigger = screen.getByRole('button', { name: /opsadmin/ });
    fireEvent.click(trigger);

    const menu = await screen.findByRole('menu');
    expect(menu.className).toContain('v2-acctmenu');
    expect(menu.textContent).toContain('v0.6.5 · stable');
    expect(menu.textContent).toContain('Update 0.7.0');
    expect(menu.textContent).toContain('ops@acme.example');

    const changePw = within(menu).getByRole('menuitem', { name: 'Change password' });
    const signOut = within(menu).getByRole('menuitem', { name: 'Sign out' });
    expect(changePw.querySelector('svg')).toBeTruthy();
    expect(signOut.querySelector('svg')).toBeTruthy();
  });
});
