// Until the device's first state report has come, the page shows placeholders, not "none" answers that flip a moment
// later. Rendered through the real routes against a stubbed API whose state answer is held.
import { screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };
const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

describe('the device page before its first state report', () => {
  it('shows placeholders for the status, location, Clear PIN lockout and power use, then the answers', async () => {
    const fetch = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
      if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
      if (p === `/agent/v1/devices/${DEVICE.number}/state`) {
        return { battery: 80, charging: false, locked: false, updatedAt: Date.now(), powerMode: 'adaptive', agentVersion: '0.1.0' };
      }
      if (p.endsWith('/events') || p.endsWith('/commands') || p.endsWith('/locations')) return [];
      return null;
    });
    const base = fetch.getMockImplementation()!;
    let answer = () => {};
    const held = new Promise<void>((r) => (answer = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/state')) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}` });
    const actions = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    const power = within(screen.getByRole('region', { name: 'Power & reporting' }));
    const rail = within(screen.getByRole('complementary', { name: 'Device' }));
    expect(rail.queryByText('No fix reported yet')).toBeNull();
    expect(actions.queryByRole('button', { name: 'Clear PIN lockout' })).toBeNull();
    expect(power.queryByRole('radiogroup', { name: 'Connection' })).toBeNull();
    expect(document.querySelector('.v2-device-presence .v2-skel')).not.toBeNull();

    answer();
    await settled();
    expect(rail.getByText('No fix reported yet')).toBeTruthy();
    // Agent 0.1.0 is too old for it: the placeholder goes and the row says why, rather than offering it and then not.
    expect(actions.queryByRole('button', { name: 'Clear PIN lockout' })).toBeNull();
    expect(actions.getByText(/Clear PIN lockout needs agent/)).toBeTruthy();
    expect(within(power.getByRole('radiogroup', { name: 'Connection' })).getByRole('radio', { name: 'Battery-saver' }).getAttribute('aria-checked')).toBe('true');
    expect(document.querySelector('.v2-device-presence .v2-skel')).toBeNull();
  });

  it('waits for the saved locations before saying no fix was reported', async () => {
    const fetch = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
      if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
      if (p === `/agent/v1/devices/${DEVICE.number}/state`) return { battery: 80, updatedAt: Date.now(), agentVersion: '0.1.0' };
      if (p.endsWith('/events') || p.endsWith('/commands') || p.endsWith('/locations')) return [];
      return null;
    });
    const base = fetch.getMockImplementation()!;
    let answer = () => {};
    const held = new Promise<void>((r) => (answer = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/locations')) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}` });
    const actions = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    // The state round is in: the row says why there is no Clear PIN lockout.
    await actions.findByText(/Clear PIN lockout needs agent/, undefined, LOAD);
    const rail = within(screen.getByRole('complementary', { name: 'Device' }));
    expect(rail.queryByText('No fix reported yet')).toBeNull();

    answer();
    await settled();
    expect(rail.getByText('No fix reported yet')).toBeTruthy();
  });
});
