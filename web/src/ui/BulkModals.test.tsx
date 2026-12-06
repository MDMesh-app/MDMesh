// Bulk Return to configured kiosk sends one `kiosk.enter` that the server fills in per device, and only for the
// devices whose configuration has a kiosk: the groups the dialog lists as skipped are not sent.
import { fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { RunActionModal } from './BulkModals';
import { ToastProvider } from './toast';

afterEach(() => vi.restoreAllMocks());

const DEVICES = [
  { id: 1, configurationId: 3 },
  { id: 2, configurationId: 3 },
  { id: 3, configurationId: 4 },
  { id: 4 },
];

describe('bulk Return to configured kiosk', () => {
  it('sends one configured kiosk.enter to the devices whose configuration has a kiosk', async () => {
    const sent: unknown[] = [];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/configurations/search') {
        return [
          { id: 3, name: 'Lobby', kioskMode: true },
          { id: 4, name: 'Office', kioskMode: false },
        ];
      }
      if (p === '/private/configurations/applications/3') {
        return [{ id: 1, name: 'Player', pkg: 'com.acme.player', action: 1, selected: true }];
      }
      if (p === '/private/agent/v1/bulk/commands') {
        sent.push(JSON.parse(String(init?.body)));
        return { queued: 1, skipped: [2] }; // the server skips one it can't build a kiosk for
      }
      return null;
    });
    render(
      <ToastProvider>
        <RunActionModal deviceIds={[1, 2, 3, 4]} devices={DEVICES} onClose={() => undefined} onDone={() => undefined} />
      </ToastProvider>,
    );

    fireEvent.click(await screen.findByRole('button', { name: 'Return to configured kiosk' }));
    const list = await screen.findByRole('list', { name: 'By configuration' });
    expect(within(list).getByText(/kiosk mode is off/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Return 2 devices to configured kiosk' }));

    expect(await screen.findByText('Queued for 1 device (3 skipped).')).toBeTruthy();
    await settled();
    expect(sent).toEqual([{ deviceIds: [1, 2], command: { type: 'kiosk.enter', payload: '{"configured":true}' } }]);
  });
});
