// The configuration editor's Wi-Fi networks (Network section): the stored ones with their passwords shown on request,
// adding, changing and removing them, the changed count, and a save that a network the agent would refuse stops.
// Rendered through the real routes against a stubbed API.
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

const field = (name: string) => screen.getByRole<HTMLInputElement>('textbox', { name });
const password = (n: number) => screen.getByLabelText<HTMLInputElement>(`Network ${n} password`);
const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });

async function save() {
  const button = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
  await waitFor(() => expect(button.disabled).toBe(false));
  fireEvent.click(button);
}

describe('configuration Wi-Fi networks', () => {
  it('shows a stored password only on request', async () => {
    open();
    await waitFor(() => expect(field('Network 1 name (SSID)').value).toBe('Depot'));
    expect(password(1).type).toBe('password');
    expect(password(1).value).toBe('depot-passphrase');
    fireEvent.click(screen.getByRole('button', { name: 'Show network 1 password' }));
    expect(password(1).type).toBe('text');
  });

  it('adds a network, counts the change, and saves the list', async () => {
    const { puts } = open();
    await waitFor(() => expect(field('Network 1 name (SSID)').value).toBe('Depot'));
    fireEvent.click(screen.getByRole('button', { name: 'Add network' }));
    fireEvent.change(field('Network 2 name (SSID)'), { target: { value: 'Guest' } });
    chooseOption(screen.getByRole('combobox', { name: 'Network 2 security' }), { value: 'open' });
    fireEvent.click(screen.getByRole('checkbox', { name: 'Network 2 is hidden' }));
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].wifiNetworks).toEqual([DEPOT, { ssid: 'Guest', security: 'open', password: '', hidden: true }]);
  });

  it('a network the agent would refuse stops the save and says why', async () => {
    const { puts } = open();
    await waitFor(() => expect(field('Network 1 name (SSID)').value).toBe('Depot'));
    fireEvent.change(password(1), { target: { value: 'short' } });
    expect(await screen.findByText(/Enter a password of 8 to 63 characters/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Add network' }));
    await save();
    expect(await screen.findByText('Enter a name of 1 to 32 bytes.')).toBeTruthy();
    expect(puts).toEqual([]);
  });

  it('removes a network', async () => {
    const { puts } = open();
    await waitFor(() => expect(field('Network 1 name (SSID)').value).toBe('Depot'));
    fireEvent.click(screen.getByRole('button', { name: 'Remove network 1' }));
    expect(screen.getByText('None. Networks people saved on a device stay.')).toBeTruthy();
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].wifiNetworks).toEqual([]);
  });
});
