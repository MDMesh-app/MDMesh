// The Deploy dialog's device list shows each device's presence as the Devices page does: a recent check-in is
// Online, a stale one Offline, a wiped device Wiped, each as a shape-coded dot and a word for screen readers. A wiped
// device can't be picked.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ONLINE_WINDOW_MS } from '../data/presence';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import type { DeployModes, DeploySubject } from '../data/apps';
import { DeployModal } from './DeployModal';
import { ToastProvider } from './toast';

const NOW = Date.now();
const DEVICES = [
  { id: 1, number: 'WH-1', description: 'Front desk', lastUpdate: NOW - 60_000 },
  { id: 2, number: 'WH-2', description: 'Back office', lastUpdate: NOW - ONLINE_WINDOW_MS - 60_000 },
  { id: 3, number: 'WH-3', description: 'Old scanner', lastUpdate: NOW - 60_000, wipedAt: NOW - 60_000 },
];

afterEach(() => vi.restoreAllMocks());

const SCANNER: DeploySubject = {
  label: 'Scanner',
  packageName: 'com.acme.scanner',
  url: 'https://cdn.example.com/scanner.apk',
};
const PUSH_ONLY: DeployModes = { devices: true, configuration: false };
const ERROR = (message: string) => ({ status: 'ERROR', message, data: null });

/**
 * The dialog for `subject` with the role's `modes`, over `routes` (path to data; a function's own Response wins) and
 * the device list. Returns the fetch mock.
 */
function open(
  { subject = SCANNER, modes = PUSH_ONLY }: { subject?: DeploySubject; modes?: DeployModes } = {},
  routes: (path: string) => unknown = () => null,
) {
  const fetch = stubApi((path) =>
    new URL(path, 'http://console').pathname.endsWith('/devices/search')
      ? { devices: { items: DEVICES } }
      : routes(path),
  );
  const base = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) => {
    const own = routes(String(input));
    return own instanceof Response ? own : base(input, init);
  });
  render(
    <ToastProvider>
      <DeployModal subject={subject} modes={modes} onClose={() => undefined} />
    </ToastProvider>,
  );
  return fetch;
}

const json = (body: unknown) =>
  new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });

async function toast() {
  const region = await screen.findByRole('region', { name: 'Notifications' });
  return waitFor(() => {
    const el = region.querySelector('.toast');
    expect(el).toBeTruthy();
    return el!;
  });
}

describe('DeployModal device presence', () => {
  it('shows recent, stale and wiped devices as Online, Offline and Wiped', async () => {
    open();
    await screen.findByText('WH-1');
    await settled();
    const row = (number: string) => {
      const label = screen.getByText(number).closest('label')!;
      return { said: label.querySelector('.v2-visually-hidden')?.textContent, dot: label.querySelector('.v2-sdot')!.className };
    };
    expect(row('WH-1').said).toBe('Online, ');
    expect(row('WH-1').dot).toContain('v2-sdot--circle');
    expect(row('WH-2').said).toBe('Offline, ');
    expect(row('WH-2').dot).toContain('v2-sdot--ring');
    expect(row('WH-3').said).toBe('Wiped, ');
    expect(row('WH-3').dot).toContain('v2-sdot--square');
  });

  it('leaves wiped devices out of the selection, as the Devices page does', async () => {
    open();
    await screen.findByText('WH-1');
    await settled();
    const box = (number: string) =>
      within(screen.getByText(number).closest('label')!).getByRole<HTMLInputElement>('checkbox');
    expect(box('WH-3').disabled).toBe(true);
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all 2 shown' }));
    expect([box('WH-1').checked, box('WH-2').checked, box('WH-3').checked]).toEqual([true, true, false]);
  });
});

describe('DeployModal install once', () => {
  it('queues the install for every picked device in one request, by device id, and counts the skipped', async () => {
    const result = { queued: 1, skipped: [2], withoutCapability: [] };
    const fetch = open({}, (path) => (path.endsWith('/bulk/commands') ? result : null));
    await screen.findByText('WH-1');
    await settled();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all 2 shown' }));
    fireEvent.click(screen.getByRole('button', { name: 'Deploy to 2 devices' }));

    const t = await toast();
    // One request for every device, none of the per-device /devices/{id}/commands.
    const sends = fetch.mock.calls.filter(([input]) => String(input).includes('/commands'));
    expect(sends.map(([input]) => new URL(String(input), 'http://console').pathname)).toEqual([
      '/rest/private/agent/v1/bulk/commands',
    ]);
    const body = JSON.parse(String(sends[0][1]!.body));
    expect(body.deviceIds).toEqual([1, 2]);
    expect(body.command.type).toBe('app.install');
    expect(t.className).toContain('warn');
    expect(t.textContent).toContain('Install queued');
    expect(t.textContent).toContain('Scanner → 1 device (1 skipped).');
    await settled();
  });

  it('says why when the server refuses the install', async () => {
    open({}, (path) => (path.endsWith('/bulk/commands') ? json(ERROR('error.permission.denied')) : null));
    await screen.findByText('WH-1');
    await settled();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all 2 shown' }));
    fireEvent.click(screen.getByRole('button', { name: 'Deploy to 2 devices' }));

    const t = await toast();
    expect(t.className).toContain('err');
    expect(t.textContent).toContain('Install failed');
    expect(t.textContent).toContain('You don’t have permission to do this.');
    await settled();
  });

  it('opens an app outside the library on Install once, and says it is not part of a configuration', async () => {
    open({ modes: { devices: true, configuration: true } });
    await screen.findByText('WH-1');
    await settled();
    expect(screen.getByRole('tab', { name: 'Install once' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole<HTMLButtonElement>('tab', { name: 'Add to a configuration' }).disabled).toBe(true);
    expect(screen.getByText(/^Not part of a configuration: a kiosk won’t show it/)).toBeTruthy();
  });
});

describe('DeployModal add to a configuration', () => {
  const LIBRARY = { ...SCANNER, applicationId: 7, versionCode: 135, versionName: '1.63.6' };
  const BOTH = { devices: true, configuration: true };

  it('opens a library app on Add to a configuration, with its version name', async () => {
    open({ subject: LIBRARY, modes: BOTH }, (path) => (path.endsWith('/configurations/list') ? [] : null));
    const dialog = await screen.findByRole('dialog', { name: 'Deploy Scanner' });
    await settled();
    expect(screen.getByRole('tab', { name: 'Add to a configuration' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.queryByRole('list', { name: 'Devices' })).toBeNull();
    expect(dialog.textContent).toContain('com.acme.scanner · version 1.63.6');
    expect(dialog.textContent).not.toContain('135');
  });

  it('says when the configuration’s devices get the app', async () => {
    const fetch = open({ subject: LIBRARY, modes: BOTH }, (path) => {
      if (path.endsWith('/configurations/list')) return [{ id: 5, name: 'Warehouse' }];
      if (path.endsWith('/applications/configurations/7')) return [];
      return null;
    });
    const dialog = within(await screen.findByRole('dialog', { name: 'Deploy Scanner' }));
    await settled();
    expect(dialog.getByText(/^Devices on it with a live connection install the app within seconds/)).toBeTruthy();
    fireEvent.click(dialog.getByRole('combobox'));
    fireEvent.click(await screen.findByRole('option', { name: 'Warehouse' }));
    fireEvent.click(dialog.getByRole('button', { name: 'Add to configuration' }));

    const t = await toast();
    expect(t.className).toContain('ok');
    expect(t.textContent).toContain(
      'Warehouse: devices with a live connection get it within seconds; others install it at their next check-in '
        + '(usually within 10 minutes, or when their connectivity window opens if in quiet hours).',
    );
    const post = fetch.mock.calls.find(
      ([input, init]) => init?.method === 'POST' && String(input).endsWith('/applications/configurations'),
    );
    expect(JSON.parse(String(post![1]!.body)).configurations).toEqual([
      { configurationId: 5, applicationId: 7, action: 1, showIcon: true, remove: false, notify: true },
    ]);
    await settled();
  });

  it('says when the configuration list failed to load, and Retry loads it', async () => {
    let fail = true;
    const list = () => (fail ? json(ERROR('error.internal.server')) : [{ id: 5, name: 'Warehouse' }]);
    open({ subject: LIBRARY, modes: BOTH }, (path) => (path.endsWith('/configurations/list') ? list() : null));
    const dialog = within(await screen.findByRole('dialog', { name: 'Deploy Scanner' }));
    const alert = await dialog.findByRole('alert');
    expect(alert.textContent).toContain('Couldn’t load configurations.');
    expect(dialog.queryByRole('combobox')).toBeNull();

    fail = false;
    fireEvent.click(within(alert).getByRole('button', { name: 'Retry' }));
    fireEvent.click(await dialog.findByRole('combobox'));
    expect(await screen.findByRole('option', { name: 'Warehouse' })).toBeTruthy();
    expect(dialog.queryByRole('alert')).toBeNull();
    await settled();
  });
});
