import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import {
  ACTION_TEMPLATES,
  requiresActionDialog,
  type CommandHistoryItem,
} from '../api/commands';
import type { ConfigStatus } from '../api/configSync';
import { render } from '../test/render';
import {
  CommandsCard,
  ConfigPanel,
  RESEND_TEMPLATE_KEY,
  RESENDABLE_TYPES,
} from './DeviceDetailControl';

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

describe('CommandsCard', () => {
  const NOW = Date.UTC(2026, 11, 27, 12, 0, 0);

  function cmd(overrides: Partial<CommandHistoryItem>): CommandHistoryItem {
    return {
      id: 1,
      type: 'device.lock',
      status: 'done',
      createdAt: NOW - 5 * 60_000,
      completedAt: NOW - 4 * 60_000,
      origin: 'user',
      ...overrides,
    };
  }

  it('shows live expiry countdown and disables Cancel while in flight for pending rows', async () => {
    let finishCancel!: () => void;
    const onCancel = vi.fn<(cmd: CommandHistoryItem) => Promise<void>>(
      () => new Promise<void>((resolve) => { finishCancel = resolve; }),
    );

    render(
      <CommandsCard
        title="Commands"
        loaded
        now={NOW}
        items={[
          cmd({ id: 10, type: 'device.reboot', status: 'pending', expiresAt: NOW + 42 * 60_000 }),
          cmd({ id: 11, type: 'device.ring', status: 'pending', expiresAt: NOW + (6 * 24 + 12) * 3600_000 }),
          cmd({ id: 12, type: 'device.lock', status: 'pending', expiresAt: NOW + 30_000 }),
          cmd({ id: 13, type: 'apps.scan', status: 'pending', expiresAt: NOW - 1_000 }),
          cmd({ id: 14, type: 'device.lock', status: 'delivered', expiresAt: NOW + 30 * 60_000 }),
        ]}
        onCancel={onCancel}
      />,
    );

    expect(screen.getByText('Expires in 42m')).toBeTruthy();
    expect(screen.getByText('Expires in 6d 12h')).toBeTruthy();
    expect(screen.getByText('Expires in <1m')).toBeTruthy();
    expect(screen.getByText('Expiring soon')).toBeTruthy();
    expect(screen.queryByText('Expires in 30m')).toBeNull();

    const rows = screen.getAllByRole('row');
    // Header + 5 data rows; only the 4 pending rows have Cancel with contextual command names.
    const cancelButtons = screen.getAllByRole('button', { name: /^Cancel / });
    expect(cancelButtons).toHaveLength(4);
    expect(screen.getByRole('button', { name: 'Cancel Reboot' })).toBe(cancelButtons[0]);
    expect(screen.getByRole('button', { name: 'Cancel Ring' })).toBe(cancelButtons[1]);
    expect(within(rows[5]).queryByRole('button', { name: /^Cancel/ })).toBeNull();

    fireEvent.click(cancelButtons[0]);
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onCancel.mock.calls[0][0].id).toBe(10);
    expect(cancelButtons[0].hasAttribute('disabled')).toBe(true);
    // Other pending rows remain enabled.
    expect(cancelButtons[1].hasAttribute('disabled')).toBe(false);

    finishCancel();
    await waitFor(() => expect(cancelButtons[0].hasAttribute('disabled')).toBe(false));
  });

  it('guards rapid double-click cancel synchronously and disables Re-send/Retry apply while busy or scanning', async () => {
    let finishCancel!: () => void;
    const onCancel = vi.fn<(cmd: CommandHistoryItem) => Promise<void>>(
      () => new Promise<void>((resolve) => { finishCancel = resolve; }),
    );
    const onResend = vi.fn();
    const onRetry = vi.fn();
    const items: CommandHistoryItem[] = [
      cmd({ id: 1, type: 'device.reboot', status: 'pending', expiresAt: NOW + 10 * 60_000 }),
      cmd({ id: 2, type: 'device.lock', status: 'expired' }),
      cmd({ id: 3, type: 'apps.scan', status: 'expired' }),
      cmd({ id: 4, type: 'config.apply', status: 'failed' }),
    ];

    const { rerender, unmount } = render(
      <CommandsCard
        title="Commands"
        loaded
        now={NOW}
        items={items}
        scanning
        onCancel={onCancel}
        onResend={onResend}
        onRetry={onRetry}
      />,
    );

    // scanning disables only apps.scan Re-send; other rows remain enabled.
    expect(screen.getByRole('button', { name: 'Re-send Scan apps' }).hasAttribute('disabled')).toBe(true);
    expect(screen.getByRole('button', { name: 'Re-send Lock' }).hasAttribute('disabled')).toBe(false);
    expect(screen.getByRole('button', { name: 'Retry apply Apply configuration' }).hasAttribute('disabled')).toBe(false);

    // busy disables all Re-send and Retry apply buttons.
    rerender(
      <CommandsCard
        title="Commands"
        loaded
        now={NOW}
        items={items}
        busy
        onCancel={onCancel}
        onResend={onResend}
        onRetry={onRetry}
      />,
    );
    expect(screen.getByRole('button', { name: 'Re-send Lock' }).hasAttribute('disabled')).toBe(true);
    expect(screen.getByRole('button', { name: 'Re-send Scan apps' }).hasAttribute('disabled')).toBe(true);
    expect(screen.getByRole('button', { name: 'Retry apply Apply configuration' }).hasAttribute('disabled')).toBe(true);

    // Two synchronous clicks before re-render fire onCancel only once, and unmounting in flight settles cleanly.
    const cancelBtn = screen.getByRole('button', { name: 'Cancel Reboot' });
    act(() => {
      cancelBtn.click();
      cancelBtn.click();
    });
    expect(onCancel).toHaveBeenCalledTimes(1);

    unmount();
    finishCancel();
    await Promise.resolve();
  });

  it('offers Re-send only for safe zero-secret types and Retry apply for failed/expired config.apply', () => {
    const onResend = vi.fn();
    const onRetry = vi.fn();
    const items: CommandHistoryItem[] = [
      cmd({ id: 1, type: 'device.lock', status: 'expired' }),
      cmd({ id: 2, type: 'device.ring', status: 'failed' }),
      cmd({ id: 3, type: 'device.ringStop', status: 'expired' }),
      cmd({ id: 4, type: 'device.reboot', status: 'failed' }),
      cmd({ id: 5, type: 'apps.scan', status: 'expired' }),
      cmd({ id: 6, type: 'config.apply', status: 'failed' }),
      // Never resendable (secret/input-bearing or destructive):
      cmd({ id: 7, type: 'device.passcodeReset', status: 'failed' }),
      cmd({ id: 8, type: 'kiosk.enter', status: 'expired' }),
      cmd({ id: 9, type: 'device.alert', status: 'failed' }),
      cmd({ id: 10, type: 'device.lockscreenMessage', status: 'expired' }),
      cmd({ id: 11, type: 'app.install', status: 'failed' }),
      cmd({ id: 12, type: 'device.wipe', status: 'failed' }),
      // Completed resendable type should not show Re-send:
      cmd({ id: 13, type: 'device.lock', status: 'done' }),
    ];

    render(
      <CommandsCard
        title="Commands"
        loaded
        now={NOW}
        items={items}
        onResend={onResend}
        onRetry={onRetry}
      />,
    );

    const resendButtons = screen.getAllByRole('button', { name: /^Re-send / });
    expect(resendButtons).toHaveLength(5);
    fireEvent.click(screen.getByRole('button', { name: 'Re-send Reboot' }));
    expect(onResend).toHaveBeenCalledWith(expect.objectContaining({ id: 4, type: 'device.reboot' }));

    const retryButton = screen.getByRole('button', { name: 'Retry apply Apply configuration' });
    fireEvent.click(retryButton);
    expect(onRetry).toHaveBeenCalledTimes(1);

    // Rows 7..13 (indexes 7..13 in rows including header row 0) have no action buttons.
    const rows = screen.getAllByRole('row');
    for (let i = 7; i <= 13; i++) {
      expect(within(rows[i]).queryByRole('button')).toBeNull();
    }
  });

  it('hides Cancel, Re-send, and Retry apply when callbacks are omitted (read-only or wiped)', () => {
    render(
      <CommandsCard
        title="Commands"
        loaded
        now={NOW}
        items={[
          cmd({ id: 1, type: 'device.reboot', status: 'pending', expiresAt: NOW + 10 * 60_000 }),
          cmd({ id: 2, type: 'device.lock', status: 'expired' }),
          cmd({ id: 3, type: 'config.apply', status: 'failed' }),
        ]}
      />,
    );

    expect(screen.getByText('Expires in 10m')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Cancel/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Re-send/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Retry apply/ })).toBeNull();
  });

  it('routes disruptive resendable commands through confirmed ACTION_TEMPLATES', () => {
    const byKey = new Map(ACTION_TEMPLATES.map((t) => [t.key, t]));
    for (const type of RESENDABLE_TYPES) {
      if (type === 'apps.scan') continue;
      const key = RESEND_TEMPLATE_KEY[type];
      expect(key, `${type} must map to an ACTION_TEMPLATES key`).toBeTruthy();
      const template = byKey.get(key);
      expect(template, `template ${key} must exist`).toBeTruthy();
      expect(template!.request.type).toBe(type);
      if (type === 'device.lock' || type === 'device.reboot') {
        expect(requiresActionDialog(template!), `${type} resend must require confirmation`).toBe(true);
      }
    }
    for (const forbidden of [
      'device.passcodeReset',
      'kiosk.enter',
      'device.alert',
      'device.lockscreenMessage',
      'app.install',
      'device.wipe',
    ]) {
      expect(RESENDABLE_TYPES.has(forbidden), `${forbidden} must never be resendable`).toBe(false);
    }
  });
});
