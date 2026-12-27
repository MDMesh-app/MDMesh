import { screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import type { ConfigStatus } from '../api/configSync';
import { render } from '../test/render';
import { ConfigPanel } from './DeviceDetailControl';

const REV_A = 'a'.repeat(64);
const REV_B = 'b'.repeat(64);

function renderPanel(status: ConfigStatus) {
  return render(
    <MemoryRouter>
      <ConfigPanel
        status={status}
        configName="Warehouse"
        isDeviceOwner={true}
        androidSdkInt={34}
        busy={false}
        now={Date.UTC(2026, 11, 27, 12, 0, 0)}
      />
    </MemoryRouter>,
  );
}

describe('ConfigPanel', () => {
  it('excludes stale deferred outcomes for another revision when in sync', () => {
    renderPanel({
      configurationId: 3,
      currentRevision: REV_B,
      appliedRevision: REV_B,
      inSync: true,
      supported: true,
      state: 'in_sync',
      lastCommand: {
        id: 10,
        status: 'done',
        detail: JSON.stringify({
          revision: REV_A,
          outcomes: { 'policies.wifi': 'deferred: only network' },
        }),
      },
    });

    expect(screen.getByRole('heading', { name: 'Configuration in sync' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Configuration out of sync' })).toBeNull();
    expect(screen.queryByText(/only network/i)).toBeNull();
  });

  it('excludes stale deferred outcomes without a revision field when server state is in_sync', () => {
    renderPanel({
      configurationId: 3,
      currentRevision: REV_B,
      appliedRevision: REV_B,
      inSync: true,
      supported: true,
      state: 'in_sync',
      lastCommand: {
        id: 11,
        status: 'done',
        detail: JSON.stringify({
          outcomes: { 'policies.wifi': 'deferred: only network' },
        }),
      },
    });

    expect(screen.getByRole('heading', { name: 'Configuration in sync' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Configuration out of sync' })).toBeNull();
  });

  it('preserves the deferred panel when deferred outcomes describe the current revision', () => {
    renderPanel({
      configurationId: 3,
      currentRevision: REV_B,
      appliedRevision: REV_B,
      inSync: true,
      supported: true,
      state: 'in_sync_deferred',
      lastCommand: {
        id: 12,
        status: 'done',
        detail: JSON.stringify({
          revision: REV_B,
          outcomes: { 'policies.wifi': 'deferred: only network' },
        }),
      },
    });

    expect(screen.getByRole('heading', { name: 'Some settings were deferred' })).toBeTruthy();
    expect(screen.getByText('only network')).toBeTruthy();
  });

  it('keeps unsupported outcomes for the current revision in sync', () => {
    renderPanel({
      configurationId: 3,
      currentRevision: REV_B,
      appliedRevision: REV_B,
      inSync: true,
      supported: true,
      state: 'in_sync',
      lastCommand: {
        id: 13,
        status: 'done',
        detail: JSON.stringify({
          revision: REV_B,
          outcomes: { 'policies.usbStorage': 'applied', 'policies.locationServices': 'unsupported' },
        }),
      },
    });

    expect(screen.getByRole('heading', { name: 'Some settings aren’t supported' })).toBeTruthy();
  });
});
