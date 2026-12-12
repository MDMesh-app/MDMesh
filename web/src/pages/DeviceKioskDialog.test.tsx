// Return to configured kiosk on one device queues a `kiosk.enter` the server fills in from the device's configuration:
// the console sends no kiosk of its own.
import { fireEvent, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { ToastProvider } from '../ui/toast';
import { ConfiguredKioskDialog } from './DeviceKioskDialog';

afterEach(() => vi.restoreAllMocks());

describe('Return to configured kiosk', () => {
  it('queues the configured kiosk.enter for the device', async () => {
    const sent: unknown[] = [];
    stubApi((path, init) => {
      if (init?.method === 'POST' && new URL(path, 'http://console').pathname.endsWith('/devices/WH-1/commands')) {
        sent.push(JSON.parse(String(init.body)));
        return { id: 42, status: 'pending' };
      }
      return null;
    });
    const onQueued = vi.fn();
    render(
      <ToastProvider>
        <ConfiguredKioskDialog
          device={{ number: 'WH-1' }}
          configName="Lobby"
          kiosk={{ mode: 'single', pinPackage: 'com.acme.player', exitMode: 'gesture', hasPin: true, lockVolume: false,
            apps: [{ pkg: 'com.acme.player', name: 'Player' }], mainAppLeftOut: false }}
          history={[]}
          agentVersion="0.6.0"
          agentReported
          onClose={() => undefined}
          onQueued={onQueued}
        />
      </ToastProvider>,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Return to kiosk' }));
    expect(await screen.findByText('Return to configured kiosk queued')).toBeTruthy();
    await settled();
    expect(sent).toEqual([{ type: 'kiosk.enter', payload: '{"configured":true}' }]);
    expect(onQueued).toHaveBeenCalledTimes(1);
  });
});
