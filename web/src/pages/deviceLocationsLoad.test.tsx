// The device page loads the location history once when it opens, and again only for a later state report.
// Rendered through the real routes against a stubbed API.
import { act, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

function openDevice({ reported = true } = {}) {
  let reportAt: number | null = reported ? Date.now() - 60_000 : null;
  const fetch = stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/state`) {
      return reportAt == null ? null : { battery: 80, charging: false, locked: false, updatedAt: reportAt };
    }
    if (p.endsWith('/events') || p.endsWith('/commands') || p.endsWith('/locations')) return [];
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}` });
  const locationCalls = () => fetch.mock.calls.filter(([url]) => String(url).includes('/locations')).length;
  return { locationCalls, newReport: () => (reportAt = (reportAt ?? Date.now()) + 30_000) };
}

describe('the device page’s location history', () => {
  it('loads once when the page opens', async () => {
    const { locationCalls } = openDevice();
    await screen.findByRole('heading', { name: 'Front desk' });
    await settled();
    expect(locationCalls()).toBe(1);
  });

  it('loads again for a newer state report', async () => {
    const { locationCalls, newReport } = openDevice();
    await screen.findByRole('heading', { name: 'Front desk' });
    await settled();
    newReport();
    // Back to the tab: the page polls at once.
    act(() => document.dispatchEvent(new Event('visibilitychange')));
    await settled();
    expect(locationCalls()).toBe(2);
  });

  it('loads again when a device that had no report sends its first one', async () => {
    const { locationCalls, newReport } = openDevice({ reported: false });
    await screen.findByRole('heading', { name: 'Front desk' });
    await settled();
    expect(locationCalls()).toBe(1);
    newReport();
    act(() => document.dispatchEvent(new Event('visibilitychange')));
    await settled();
    expect(locationCalls()).toBe(2);
  });
});
