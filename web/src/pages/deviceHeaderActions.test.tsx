// The device header is a shortcut to the Control tab, not a copy of it: Sync now and Lock as buttons, a "…" menu of
// Ring and Reboot that ends with "All actions", which opens the Control tab at Remote actions. Rendered through the
// real routes, against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { ACTION_TEMPLATES } from '../api/commands';
import { renderInConsole, settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { TelemetryTab } from './DeviceDetailTabs';

const LOAD = { timeout: 10_000 };
const DEVICE = { id: 1, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

function api(path: string, init?: RequestInit): unknown {
  const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
  if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
  if (p === '/devices/number/WH-1') return DEVICE;
  if (p === '/configurations/3') return { id: 3, name: 'Warehouse', kioskMode: false };
  if (p.endsWith('/state')) return { screenOn: true, locked: false, kioskActive: false };
  if (p.endsWith('/events') || p.endsWith('/locations') || (p.endsWith('/commands') && init?.method !== 'POST')) return [];
  return null;
}

afterEach(() => vi.restoreAllMocks());

describe('device header actions', () => {
  it('keeps Sync now and Lock as buttons; its menu is Ring, Reboot, then All actions', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    // By name: Sync now's text holds its hidden progress labels too.
    expect(bar.getAllByRole('button')).toEqual(['Sync now', 'Lock', 'More actions'].map((name) => bar.getByRole('button', { name })));
    fireEvent.click(bar.getByRole('button', { name: 'More actions' }));
    const menu = within(await screen.findByRole('menu'));
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Ring', 'Reboot', 'All actions →']);

    fireEvent.click(menu.getByRole('menuitem', { name: /All actions/ }));
    await waitFor(() => expect(screen.getByRole('tab', { name: /Control/ }).getAttribute('aria-selected')).toBe('true'), LOAD);
    const card = await screen.findByRole('region', { name: 'Remote actions' }, LOAD);
    await waitFor(() => expect(document.activeElement).toBe(card), LOAD);
    // Lock is the header's: Remote actions doesn't offer it a second time.
    expect(within(card).getByRole('button', { name: 'Reboot' })).toBeTruthy();
    expect(within(card).queryByRole('button', { name: 'Lock' })).toBeNull();
    await settled();
  });

  it('names each action and gives it the danger level the action registry does, as the bulk modal and history do', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    const isDanger = (el: HTMLElement) => el.classList.contains('v2-btn--danger') || el.classList.contains('is-danger');
    const header = ACTION_TEMPLATES.filter((t) => ['lock', 'ring', 'reboot'].includes(t.key));
    fireEvent.click(bar.getByRole('button', { name: 'More actions' }));
    const menu = within(await screen.findByRole('menu'));
    const named = (label: string) => bar.queryByRole('button', { name: label }) ?? menu.getByRole('menuitem', { name: label });
    expect(header.map((t) => [t.label, isDanger(named(t.label))])).toEqual(header.map((t) => [t.label, !!t.danger]));

    fireEvent.click(menu.getByRole('menuitem', { name: /All actions/ }));
    const card = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    // Clear PIN lockout is a placeholder until the device's details settle: wait for its button.
    const lockout = ACTION_TEMPLATES.find((t) => t.key === 'kiosk-clear-lockout')!;
    await card.findByRole('button', { name: lockout.label }, LOAD);
    // Every registry action the card shows as a button (the modes are switches; Lock is the header's).
    const tiles = ACTION_TEMPLATES.filter((t) => !/^(lock$|power-|location-)/.test(t.key));
    expect(tiles.map((t) => [t.label, isDanger(card.getByRole('button', { name: t.label }))])).toEqual(
      tiles.map((t) => [t.label, !!t.danger]),
    );
    await settled();
  });

  it('without the Remote actions card, All actions leaves focus on the Control tab, not on the page', async () => {
    stubApi(api);
    const byId = document.getElementById.bind(document);
    vi.spyOn(document, 'getElementById').mockImplementation((id) => (id === 'v2-device-remote-actions' ? null : byId(id)));
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    fireEvent.click(bar.getByRole('button', { name: 'More actions' }));
    fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: /All actions/ }));
    const tab = screen.getByRole('tab', { name: /Control/ });
    await waitFor(() => expect(document.activeElement).toBe(tab), LOAD);
    await settled();
  });

  it('while a command is sending, keeps All actions (navigation) and waits only the commands', async () => {
    const fetch = stubApi(api);
    const base = fetch.getMockImplementation()!;
    let answer = () => {};
    const held = new Promise<void>((r) => (answer = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/sync') && init?.method === 'POST') await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    fireEvent.click(bar.getByRole('button', { name: 'Sync now' }));
    // Sync now shows its request in flight and keeps focus (pending, not disabled).
    await waitFor(() => expect(bar.getByRole('button', { name: 'Sending' }).getAttribute('aria-disabled')).toBe('true'), LOAD);
    fireEvent.click(bar.getByRole('button', { name: 'More actions' }));
    const menu = within(await screen.findByRole('menu'));
    const disabled = Object.fromEntries(
      menu.getAllByRole('menuitem').map((m) => [m.textContent, m.getAttribute('aria-disabled') === 'true']),
    );
    expect(disabled).toEqual({ Ring: true, Reboot: true, 'All actions →': false });
    fireEvent.click(menu.getByRole('menuitem', { name: /All actions/ }));
    await waitFor(() => expect(screen.getByRole('tab', { name: /Control/ }).getAttribute('aria-selected')).toBe('true'), LOAD);
    // The sync answers: Sync now is back, and nothing is left loading.
    answer();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sync now' }).hasAttribute('disabled')).toBe(false), LOAD);
    await settled();
  });

  it('walks Sync now through the device’s check-in, then rests', async () => {
    let synced = false;
    stubApi((path, init) => {
      if (String(path).endsWith('/sync') && init?.method === 'POST') {
        synced = true;
        return { connected: true };
      }
      // The woken device checks in: its state's updatedAt moves on.
      if (String(path).endsWith('/state')) return { ...(api(path, init) as object), updatedAt: synced ? 2_000 : 1_000 };
      return api(path, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    await settled();
    fireEvent.click(bar.getByRole('button', { name: 'Sync now' }));
    const checked = await bar.findByRole('button', { name: 'Checked in' }, LOAD);
    expect(checked.getAttribute('aria-disabled')).toBe('true');
    expect(bar.getByText('Checked in', { selector: '[aria-live=polite]' })).toBeTruthy();
    // Nothing to apply: it rests, with no toast (the button said it all).
    await bar.findByRole('button', { name: 'Sync now' }, LOAD);
    expect(document.querySelector('.toast')).toBeNull();
    await settled();
  });

  it('queues a command the device’s agent doesn’t report yet, and says it waits for it', async () => {
    stubApi((path, init) =>
      String(path).endsWith('/commands') && init?.method === 'POST' ? { id: 42, status: 'pending', missingCapability: 'device.lock' } : api(path, init),
    );
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    await waitFor(() => expect(bar.getByRole('button', { name: 'Lock' }).hasAttribute('disabled')).toBe(false), LOAD);
    fireEvent.click(bar.getByRole('button', { name: 'Lock' }));
    const toast = (await screen.findByText('Lock queued', undefined, LOAD)).closest('.toast');
    expect(toast?.classList.contains('warn')).toBe(true);
    expect(toast?.textContent).toContain('The device’s agent doesn’t report that it can do this yet.');
    await settled();
  });

  it('says why Sync now can’t reach a device in Battery-saver (#373)', async () => {
    const battery = { connected: false, powerMode: 'adaptive' };
    stubApi((path, init) => (String(path).endsWith('/sync') && init?.method === 'POST' ? battery : api(path, init)));
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    fireEvent.click(bar.getByRole('button', { name: 'Sync now' }));
    const toast = (await screen.findByText('WH-1 isn’t connected right now', undefined, LOAD)).closest('.toast');
    expect(toast?.classList.contains('warn')).toBe(true);
    expect(toast?.textContent).toContain(
      'Its connection is set to Battery-saver: it connects only while its screen is on or it’s charging. ' +
        'It syncs at its next check-in, usually within 10 minutes. Always-on keeps it reachable.',
    );
    await settled();
  });

  it('shows the screen as the device last reported it, not the compact state’s locked (#373)', async () => {
    for (const [screenOn, shown] of [[false, 'Off'], [true, 'On']] as const) {
      stubApi((path, init) =>
        String(path).endsWith('/telemetry') ? { dynamic: { screenOn } } : api(path, init),
      );
      const { unmount } = renderInConsole(<AppRoutes />, { path: '/devices/WH-1?tab=activity' });
      const label = await screen.findByText('Screen', { selector: 'dt' }, LOAD);
      await waitFor(() => expect(label.nextElementSibling?.textContent).toBe(shown), LOAD);
      await settled();
      unmount();
    }
  });

  it('has no Lock row in the Telemetry tab: the agent’s locked is the kiosk lock task, the Kiosk row (#373)', () => {
    render(<TelemetryTab telemetry={{ dynamic: { screenOn: false, locked: true, kioskActive: true } }} loaded />);
    const state = within(screen.getByRole('region', { name: 'State' }));
    expect(state.getByText('Kiosk', { selector: 'dt' }).nextElementSibling?.textContent).toBe('Running');
    expect(state.queryByText('Lock', { selector: 'dt' })).toBeNull();
    expect(state.queryByText('Locked')).toBeNull();
  });
});
