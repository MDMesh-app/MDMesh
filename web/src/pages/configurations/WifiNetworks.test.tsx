// The configuration editor's Wi-Fi networks (Network section): one line per network with Edit and Remove, the dialog
// that adds or edits one (checked as the agent checks it, a stored password shown on request), the changed count, and
// a save that a network the agent would refuse stops. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../App';
import { chooseOption } from '../../test/select';
import { renderInConsole } from '../../test/console';

const DEPOT = { ssid: 'Depot', security: 'wpa', password: 'depot-passphrase', hidden: false };

/** Configuration 7 with these stored networks; returns the PUT bodies. */
function open(wifiNetworks: unknown[] = [DEPOT]) {
  const puts: Record<string, unknown>[] = [];
  const answer = (path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return body;
    }
    if (p === '/private/configurations/7') return { id: 7, name: 'Warehouse', kioskMode: false, extensions: {}, wifiNetworks };
    if (p === '/private/configurations/applications/7') return [];
    if (p.startsWith('/private/applications/search')) return [];
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 7, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
    }
    return null;
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) =>
      new Response(JSON.stringify({ status: 'OK', message: null, data: answer(String(input), init) ?? null }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    ),
  );
  renderInConsole(<AppRoutes />, { path: '/configurations/7' });
  return { puts };
}

const lines = () =>
  [...document.querySelectorAll('.v2-cfged-wifi__row')].map((r) => r.querySelector('.v2-cfged-wifi__text')?.textContent);
const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });
const dialog = (name: string) => screen.findByRole('dialog', { name });
const nameField = (d: HTMLElement) => within(d).getByLabelText<HTMLInputElement>('Network name (SSID)');
const passwordField = (d: HTMLElement) => within(d).getByLabelText<HTMLInputElement>('Password');
const submit = (d: HTMLElement, name: string) => within(d).getByRole<HTMLButtonElement>('button', { name });

async function save() {
  const button = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
  await waitFor(() => expect(button.disabled).toBe(false));
  fireEvent.click(button);
}

describe('configuration Wi-Fi networks', () => {
  it('lists each network on one line, and Edit shows a stored password only on request', async () => {
    open([DEPOT, { ssid: 'Guest', security: 'open', hidden: true }]);
    await waitFor(() => expect(lines()).toEqual(['DepotWPA/WPA2', 'GuestOpenHidden']));
    fireEvent.click(screen.getByRole('button', { name: 'Edit Depot' }));
    const d = await dialog('Edit the Wi-Fi network');
    expect(passwordField(d).type).toBe('password');
    expect(passwordField(d).value).toBe('depot-passphrase');
    fireEvent.click(within(d).getByRole('button', { name: 'Show password' }));
    expect(passwordField(d).type).toBe('text');
  });

  it('adds a network through the dialog, counts the change, and saves the list', async () => {
    const { puts } = open();
    fireEvent.click(await screen.findByRole('button', { name: 'Add network' }));
    const d = await dialog('Add a Wi-Fi network');
    expect(submit(d, 'Add network').disabled).toBe(true);
    fireEvent.change(nameField(d), { target: { value: 'Guest' } });
    chooseOption(within(d).getByRole('combobox', { name: 'Security' }), { value: 'open' });
    fireEvent.click(within(d).getByRole('checkbox', { name: /Hidden network/ }));
    fireEvent.click(submit(d, 'Add network'));
    await waitFor(() => expect(lines()).toEqual(['DepotWPA/WPA2', 'GuestOpenHidden']));
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].wifiNetworks).toEqual([DEPOT, { ssid: 'Guest', security: 'open', password: '', hidden: true }]);
  });

  it('the dialog says what the agent would refuse and keeps its button off', async () => {
    open();
    fireEvent.click(await screen.findByRole('button', { name: 'Add network' }));
    const d = await dialog('Add a Wi-Fi network');
    fireEvent.change(nameField(d), { target: { value: 'Depot' } });
    expect(within(d).getByText('Another network has this name.')).toBeTruthy();
    fireEvent.change(nameField(d), { target: { value: 'Yard' } });
    fireEvent.change(passwordField(d), { target: { value: 'short' } });
    expect(within(d).getByText(/Enter a password of 8 to 63 characters/)).toBeTruthy();
    expect(submit(d, 'Add network').disabled).toBe(true);
    fireEvent.change(passwordField(d), { target: { value: 'yard-passphrase' } });
    expect(submit(d, 'Add network').disabled).toBe(false);
  });

  it('edits a network in place', async () => {
    const { puts } = open();
    fireEvent.click(await screen.findByRole('button', { name: 'Edit Depot' }));
    const d = await dialog('Edit the Wi-Fi network');
    fireEvent.change(passwordField(d), { target: { value: 'new-depot-passphrase' } });
    fireEvent.click(submit(d, 'Done'));
    await waitFor(() => expect(saveBar()?.textContent).toContain('1 unsaved change'));
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].wifiNetworks).toEqual([{ ...DEPOT, password: 'new-depot-passphrase' }]);
  });

  it('a stored network the agent would refuse stops the save and says why', async () => {
    const { puts } = open([{ ssid: 'Depot', security: 'wpa', password: 'short', hidden: false }]);
    await waitFor(() => expect(lines()).toEqual(['DepotWPA/WPA2']));
    fireEvent.click(screen.getByRole('button', { name: 'Add network' }));
    const d = await dialog('Add a Wi-Fi network');
    fireEvent.change(nameField(d), { target: { value: 'Guest' } });
    chooseOption(within(d).getByRole('combobox', { name: 'Security' }), { value: 'open' });
    fireEvent.click(submit(d, 'Add network'));
    await save();
    expect(await screen.findByText(/Enter a password of 8 to 63 characters/)).toBeTruthy();
    expect(puts).toEqual([]);
  });

  it('removes a network', async () => {
    const { puts } = open();
    fireEvent.click(await screen.findByRole('button', { name: 'Remove Depot' }));
    expect(screen.getByText('None. Networks people saved on a device stay.')).toBeTruthy();
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].wifiNetworks).toEqual([]);
  });
});
