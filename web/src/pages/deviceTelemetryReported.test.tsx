// The telemetry tab's "Reported" time is the snapshot's own: a check-in without telemetry keeps the last snapshot, so
// the device's last check-in can be newer. Rendered through the real routes against a stubbed API.
import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };
const DAY = 24 * 3600 * 1000;

function openTelemetry(state: Record<string, unknown>) {
  stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/state`) return { battery: 80, charging: false, locked: false, ...state };
    if (p === `/agent/v1/devices/${DEVICE.number}/telemetry`) return { hardware: { model: 'TC52' } };
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}?tab=telemetry` });
}

describe('the telemetry tab’s Reported time', () => {
  it('is when the kept snapshot was reported, not the last check-in', async () => {
    openTelemetry({ updatedAt: Date.now(), telemetryAt: Date.now() - 3 * DAY });
    expect((await screen.findByText(/^Reported/)).textContent).toBe('Reported 3 days ago');
    await settled();
  });

  it('falls back to the last check-in for a server that doesn’t send it', async () => {
    openTelemetry({ updatedAt: Date.now() - 2 * 3600 * 1000 });
    expect((await screen.findByText(/^Reported/)).textContent).toBe('Reported 2 hours ago');
    await settled();
  });
});
