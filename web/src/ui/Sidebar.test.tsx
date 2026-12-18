// The sidebar's two labelled groups (Fleet, then Admin; extensions pick one) and the account row with its menu.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { SupervisorProvider } from '../data/useSupervisor';
import { ORDER } from '../ext/core/order';
import { defineExtension, lazyComponent, type Contribution } from '../ext/types';
import { ROLES, registryOf, renderInConsole, settled, stubApi } from '../test/console';
import { IconPulse } from './icons';
import { Sidebar } from './Sidebar';

const render = (opts: Parameters<typeof renderInConsole>[1] = {}) => {
  stubApi();
  return renderInConsole(
    <SupervisorProvider>
      <Sidebar />
    </SupervisorProvider>,
    opts,
  );
};
/** The link labels in the list named `group`. */
const group = (name: string) =>
  within(screen.getByRole('list', { name }))
    .getAllByRole('link')
    .map((a) => a.textContent);

afterEach(() => localStorage.clear());

describe('sidebar groups', () => {
  it('lists the fleet work, then the admin pages, each list named by its label', async () => {
    render();
    expect(group('Fleet')).toEqual(['Overview', 'Devices', 'Configurations', 'Apps', 'Enroll']);
    expect(group('Admin')).toEqual(['Users & roles', 'Settings']);
    await settled();
  });

  it('puts an extension item in Fleet unless it asks for Admin, in its ORDER place either way', async () => {
    const page = (id: string): Contribution => ({
      slot: 'route.page',
      id,
      path: `/${id}`,
      component: lazyComponent(async () => ({ P: () => null }), 'P'),
    });
    const ext = defineExtension({
      id: 'plug',
      apiVersion: 1,
      title: 'Plug',
      contributions: [
        page('net'),
        page('audit'),
        { slot: 'nav.item', id: 'net', order: ORDER.navItem.devices + 50, label: 'Network', icon: IconPulse, to: '/net' },
        {
          slot: 'nav.item',
          id: 'audit',
          order: ORDER.navItem.settings - 50,
          label: 'Audit log',
          icon: IconPulse,
          to: '/audit',
          group: 'admin',
        },
      ],
    });
    render({ registry: registryOf(ext) });
    expect(group('Fleet')).toEqual(['Overview', 'Devices', 'Network', 'Configurations', 'Apps', 'Enroll']);
    expect(group('Admin')).toEqual(['Users & roles', 'Audit log', 'Settings']);
    await settled();
  });
});

describe('account row and menu', () => {
  const open = () => {
    const trigger = screen.getByRole('button', { name: /Account/ });
    trigger.focus();
    fireEvent.keyDown(trigger, { key: 'Enter' });
    return within(screen.getByRole('menu'));
  };

  it('names the user and their role', async () => {
    render({ user: ROLES.user });
    const row = screen.getByRole('button', { name: /Account/ });
    expect(row.textContent).toContain('role-3');
    expect(row.textContent).toContain('User');
    await settled();
  });

  it('says which server you are signed in to, and offers the theme, Change password and Sign out', async () => {
    render();
    const menu = open();
    // Arrow keys never reach the server line, so the menu is described by it.
    const who = document.getElementById(screen.getByRole('menu').getAttribute('aria-describedby') ?? '');
    expect(who?.textContent).toBe(`Signed in to ${window.location.host}`);
    expect(who?.querySelector('code')?.textContent).toBe(window.location.host);
    // The same names as Settings → Appearance.
    expect(menu.getAllByRole('menuitemradio').map((r) => [r.textContent, r.getAttribute('aria-checked')])).toEqual([
      ['Light', 'false'],
      ['Dark', 'false'],
      ['Match system', 'true'],
    ]);
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Change password', 'Sign out']);
    await settled();
  });

  it('keeps "Match system" as a choice, and stays open so each pick shows at once', async () => {
    render();
    const menu = open();
    fireEvent.click(menu.getByRole('menuitemradio', { name: 'Dark' }));
    await waitFor(() => expect(document.documentElement.getAttribute('data-theme')).toBe('dark'));
    expect(localStorage.getItem('mdmesh-theme')).toBe('dark');
    expect(menu.getByRole('menuitemradio', { name: 'Dark' }).getAttribute('aria-checked')).toBe('true');
    fireEvent.click(menu.getByRole('menuitemradio', { name: 'Match system' }));
    await waitFor(() => expect(localStorage.getItem('mdmesh-theme')).toBe('system'));
    expect(menu.getByRole('menuitemradio', { name: 'Match system' }).getAttribute('aria-checked')).toBe('true');
    await settled();
  });

  it('opens Change password from the sidebar, on any page', async () => {
    render();
    fireEvent.click(open().getByRole('menuitem', { name: 'Change password' }));
    expect(await screen.findByRole('dialog', { name: 'Change password' })).toBeTruthy();
    await settled();
  });
});
