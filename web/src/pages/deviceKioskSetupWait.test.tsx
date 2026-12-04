// A configured kiosk the device holds for its setup wizard (agent 0.7.0's telemetry `dynamic.kioskWaitsFor`, or agent
// 0.6.2's `deferred` kiosk outcome): the rail says so, and Return to configured kiosk stays on offer with a hint that
// entering now covers the wizard. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { TelemetryTab } from './DeviceDetailTabs';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };
const CONFIG = { id: 3, name: 'Front desk', kioskMode: true, mainAppId: 11 };
const APPS = [{ id: 1, name: 'POS', pkg: 'com.example.pos', action: 1, usedVersionId: 11, selected: true }];
const WAITING = 'Waiting for setup to finish';
const COVERS = 'Setup isn’t finished; entering now covers it.';

function openControl({
  kioskActive = false,
  kioskWaitsFor = 'setupWizard' as string | undefined,
  kioskOutcome = 'applied',
} = {}) {
  stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/state`) {
      return { battery: 80, charging: false, locked: false, kioskActive, agentVersion: '0.7.0', updatedAt: Date.now() };
    }
    if (p === `/agent/v1/devices/${DEVICE.number}/telemetry`) return { dynamic: { kioskActive, kioskWaitsFor } };
    if (p === `/agent/v1/devices/${DEVICE.number}/configStatus`) {
      return {
        configurationId: 3, currentRevision: 'a'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: true, supported: true,
        lastCommand: { id: 5, status: 'done', detail: JSON.stringify({ revision: 'a'.repeat(64), outcomes: { kiosk: kioskOutcome } }) },
      };
    }
    if (p === `/configurations/${CONFIG.id}`) return CONFIG;
    if (p === `/configurations/applications/${CONFIG.id}`) return APPS;
    if (p === `/agent/v1/devices/${DEVICE.number}/commands`) return [];
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}?tab=control` });
}

describe('a configured kiosk held for the setup wizard', () => {
  it('shows Waiting in the rail and offers Return with the hint, also in its dialog', async () => {
    openControl();
    await screen.findByText(WAITING);
    await screen.findByText(COVERS);
    fireEvent.click(await screen.findByRole('button', { name: 'Return to configured kiosk' }));
    const dialog = await screen.findByRole('dialog', { name: 'Return to configured kiosk?' });
    within(dialog).getByText(COVERS);
    await settled();
  });

  it('reads agent 0.6.2’s deferred kiosk outcome the same way', async () => {
    openControl({ kioskWaitsFor: undefined, kioskOutcome: 'deferred: setup wizard not finished: kiosk enters when it is' });
    await screen.findByText(WAITING);
    await settled();
  });

  it('says Running, and no hint, once the kiosk runs', async () => {
    openControl({ kioskActive: true, kioskWaitsFor: undefined });
    await screen.findByText('Running');
    await settled();
    expect(screen.queryByText(WAITING)).toBeNull();
    expect(screen.queryByText(COVERS)).toBeNull();
  });
});

describe('the telemetry tab’s Kiosk row', () => {
  const row = (dynamic: Record<string, unknown>) => {
    const { container } = render(<TelemetryTab telemetry={{ dynamic }} loaded />);
    return container.textContent ?? '';
  };

  it('says Waiting while the device holds the kiosk, and lists the field nowhere else', () => {
    const text = row({ kioskActive: false, kioskWaitsFor: 'setupWizard' });
    expect(text).toContain(WAITING);
    expect(text).not.toContain('kioskWaitsFor');
  });

  it('says Running or Off otherwise', () => {
    expect(row({ kioskActive: true })).toContain('Running');
    expect(row({ kioskActive: false })).not.toContain(WAITING);
  });
});
