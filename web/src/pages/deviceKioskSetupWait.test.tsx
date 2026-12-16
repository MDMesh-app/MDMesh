// A configured kiosk the device holds for its setup wizard (agent 0.7.0's telemetry `dynamic.kioskWaitsFor`, or agent
// 0.6.2's `deferred` kiosk outcome): the rail says so, and Return to configured kiosk stays on offer with a hint that
// entering now covers the wizard. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };
const CONFIG = { id: 3, name: 'Front desk', kioskMode: true, mainAppId: 11 };
const APPS = [{ id: 1, name: 'POS', pkg: 'com.example.pos', action: 1, usedVersionId: 11, selected: true }];
const WAITING = 'Waiting for setup to finish';
const COVERS = 'Setup isn’t finished; entering now covers it.';

function openControl({
  kioskActive = false,
  kioskWaitsFor = 'setupWizard' as string | null,
  kioskOutcome = 'applied',
  agentVersion = '0.7.0',
  dynamic = { kioskActive, kioskWaitsFor } as Record<string, unknown>,
  tab = 'control',
  config = CONFIG as Record<string, unknown>,
  apps = APPS as unknown[],
} = {}) {
  stubApi((path) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/state`) {
      return { battery: 80, charging: false, locked: false, kioskActive, agentVersion, updatedAt: Date.now() };
    }
    if (p === `/agent/v1/devices/${DEVICE.number}/telemetry`) return { dynamic };
    if (p === `/agent/v1/devices/${DEVICE.number}/configStatus`) {
      return {
        configurationId: 3, currentRevision: 'a'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: true, supported: true,
        lastCommand: { id: 5, status: 'done', detail: JSON.stringify({ revision: 'a'.repeat(64), outcomes: { kiosk: kioskOutcome } }) },
      };
    }
    if (p === `/configurations/${CONFIG.id}`) return config;
    if (p === `/configurations/applications/${CONFIG.id}`) return apps;
    if (p === `/agent/v1/devices/${DEVICE.number}/commands`) return [];
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/devices/${DEVICE.number}?tab=${tab}` });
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
    openControl({ kioskWaitsFor: null, kioskOutcome: 'deferred: setup wizard not finished: kiosk enters when it is', agentVersion: '0.6.2' });
    await screen.findByText(WAITING);
    await settled();
  });

  it('says Running, and no hint, once the kiosk runs', async () => {
    openControl({ kioskActive: true, kioskWaitsFor: null });
    await screen.findByText('Running');
    await settled();
    expect(screen.queryByText(WAITING)).toBeNull();
    expect(screen.queryByText(COVERS)).toBeNull();
  });
});

describe('a website kiosk with no app shown in kiosk', () => {
  it('offers Return to configured kiosk', async () => {
    openControl({ kioskWaitsFor: null, config: { id: 3, name: 'Front desk', kioskMode: true, kioskWebUrl: 'https://example.com/' }, apps: [] });
    await screen.findByRole('button', { name: 'Return to configured kiosk' });
    await settled();
    expect(screen.queryByText(/nothing to show/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Return to configured kiosk' }));
    await screen.findByRole('dialog', { name: 'Return to configured kiosk?' });
    await settled();
  });
});

describe('the rail and the telemetry tab’s Kiosk row read the same decision', () => {
  const DEFERRED = 'deferred: setup wizard not finished: kiosk enters when it is';
  it.each([
    ['agent 0.7.0’s kioskWaitsFor', {}, true],
    ['agent 0.6.2’s deferred outcome', { dynamic: { kioskActive: false }, kioskOutcome: DEFERRED, agentVersion: '0.6.2' }, true],
    ['agent 0.7.0 after a deferred outcome from 0.6.2', { dynamic: { kioskActive: false }, kioskOutcome: DEFERRED }, false],
    ['telemetry without kioskActive', { dynamic: { kioskWaitsFor: 'setupWizard' } }, true],
    ['kioskWaitsFor absent', { dynamic: { kioskActive: false } }, false],
    ['kioskWaitsFor null', { kioskWaitsFor: null }, false],
    ['an unknown kioskWaitsFor', { kioskWaitsFor: 'somethingNew' }, false],
  ])('%s', async (_, input, waits) => {
    openControl({ ...input, tab: 'telemetry' });
    const state = await screen.findByRole('region', { name: 'State' });
    await settled();
    expect(within(state).queryByText(WAITING) != null).toBe(waits);
    expect(screen.queryAllByText(WAITING)).toHaveLength(waits ? 2 : 0); // the rail too
    expect(state.textContent).not.toContain('kioskWaitsFor');
  });
});
