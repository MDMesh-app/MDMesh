// The Deploy dialog's device list shows each device's presence as the Devices page does: a recent check-in is
// Online, a stale one Offline, a wiped device Wiped, each as a shape-coded dot and a word for screen readers. A wiped
// device can't be picked.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ONLINE_WINDOW_MS } from '../data/presence';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { DeployModal } from './DeployModal';
import { ToastProvider } from './toast';

const NOW = Date.now();
const DEVICES = [
  { id: 1, number: 'WH-1', description: 'Front desk', lastUpdate: NOW - 60_000 },
  { id: 2, number: 'WH-2', description: 'Back office', lastUpdate: NOW - ONLINE_WINDOW_MS - 60_000 },
  { id: 3, number: 'WH-3', description: 'Old scanner', lastUpdate: NOW - 60_000, wipedAt: NOW - 60_000 },
];

afterEach(() => vi.restoreAllMocks());

function open() {
  stubApi((path) =>
    new URL(path, 'http://console').pathname.endsWith('/devices/search') ? { devices: { items: DEVICES } } : null,
  );
  render(
    <ToastProvider>
      <DeployModal
        subject={{ label: 'Scanner', packageName: 'com.acme.scanner', url: 'https://cdn.example.com/scanner.apk' }}
        modes={{ devices: true, configuration: false }}
        onClose={() => undefined}
      />
    </ToastProvider>,
  );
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

describe('DeployModal results', () => {
  it('says why devices failed, each reason its own sentence, and is amber when some were queued', async () => {
    const items = [...DEVICES, { id: 4, number: 'WH-4', description: 'Dock', lastUpdate: NOW - 60_000 }];
    const fetch = stubApi((path) =>
      new URL(path, 'http://console').pathname.endsWith('/devices/search') ? { devices: { items } } : null,
    );
    const base = fetch.getMockImplementation()!;
    // Two different refusals, one a server key the console says in words; the server's own text has no full stop.
    const refusals: Record<string, string> = {
      'WH-2': "Cannot install: the APK's SHA-256 could not be looked up; try again",
      'WH-4': 'error.permission.denied',
    };
    fetch.mockImplementation(async (input, init) => {
      const refusal = Object.entries(refusals).find(([n]) => String(input).includes(`/devices/${n}/commands`));
      return refusal
        ? new Response(JSON.stringify({ status: 'ERROR', message: refusal[1], data: null }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          })
        : base(input, init);
    });
    render(
      <ToastProvider>
        <DeployModal
          subject={{ label: 'Scanner', packageName: 'com.acme.scanner', url: 'https://cdn.example.com/scanner.apk' }}
          modes={{ devices: true, configuration: false }}
          onClose={() => undefined}
        />
      </ToastProvider>,
    );
    await screen.findByText('WH-1');
    await settled();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all 3 shown' }));
    fireEvent.click(screen.getByRole('button', { name: 'Deploy to 3 devices' }));

    const region = await screen.findByRole('region', { name: 'Notifications' });
    const t = await waitFor(() => {
      const el = region.querySelector('.toast');
      expect(el).toBeTruthy();
      return el!;
    });
    expect(t.className).toContain('warn');
    expect(t.textContent).toContain(
      "1 device queued, 2 failed. Cannot install: the APK's SHA-256 could not be looked up; try again. "
        + 'You don’t have permission to do this.',
    );
    await settled();
  });
});
