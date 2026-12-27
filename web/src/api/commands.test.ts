import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, UNREACHABLE } from './client';
import {
  ACTION_TEMPLATES,
  bulkForceSync,
  commandErrorText,
  forceSync,
  isBulkForbidden,
  mayHaveBeenQueued,
  requiresActionDialog,
  type CommandTemplateExt,
} from './commands';
import { apiErrorText } from './errorText';

describe('isBulkForbidden', () => {
  it('refuses what the server refuses in bulk, in any case', () => {
    for (const type of ['device.wipe', 'device.passcodeReset', 'app.uninstall', ' App.Uninstall ', 'app.setHidden']) {
      expect(isBulkForbidden(type)).toBe(true);
    }
  });

  it('lets the bulk actions through', () => {
    for (const type of ['device.lock', 'device.reboot', 'kiosk.enter', 'kiosk.exit', 'app.install', 'apps.scan']) {
      expect(isBulkForbidden(type)).toBe(false);
    }
  });
});

describe('commandErrorText', () => {
  it('says why a wiped device takes no command', () => {
    expect(commandErrorText(new ApiError('error.agent.command.wiped', 'ERROR', 200))).toBe(
      'The device was wiped, so it takes no more commands.',
    );
  });

  it('says what each refusal means in plain words', () => {
    const text = (key: string) => commandErrorText(new ApiError(key, 'ERROR', 200));
    expect(text('error.agent.command.noConfiguration')).toBe(
      'The device has no configuration, so there is no configured kiosk to return to.',
    );
    expect(text('error.agent.command.serverOwned')).toBe(
      'The server sends the configuration itself. Use Retry apply on the device page.',
    );
    expect(text('error.agent.command.bulkForbidden')).toBe(
      'Wipe, passcode reset and app uninstall are sent from the device’s page only.',
    );
    expect(text('error.agent.device.unknown')).toBe('The server has no device with this number. It may have been deleted.');
  });

  it('shows a server sentence as it is', () => {
    const noKiosk = 'The device\'s configuration doesn\'t use kiosk mode, so there is no configured kiosk to return to.';
    expect(commandErrorText(new ApiError(noKiosk, 'ERROR', 200))).toBe(noKiosk);
  });

  it('passes other messages through', () => {
    expect(commandErrorText(new Error('Network error'))).toBe('Network error');
    expect(commandErrorText('nope')).toBe('');
  });
});

describe('mayHaveBeenQueued', () => {
  it('may have when the server went away, the recovery page answering included, or failed; not when it refused', () => {
    expect(mayHaveBeenQueued(new ApiError(UNREACHABLE, 'ERROR', 0))).toBe(true);
    expect(mayHaveBeenQueued(new ApiError(UNREACHABLE, 'ERROR', 200))).toBe(true);
    expect(mayHaveBeenQueued(new ApiError('error.internal.server', 'ERROR', 500))).toBe(true);
    expect(mayHaveBeenQueued(new ApiError('error.permission.denied', 'ERROR', 200))).toBe(false);
    expect(mayHaveBeenQueued(new ApiError('error.request.refused', 'ERROR', 404))).toBe(false);
  });
});

describe('ACTION_TEMPLATES confirmation invariants', () => {
  it('requires confirmation (or a custom dialog) and title on every disruptive or destructive action', () => {
    const guarded = ACTION_TEMPLATES.filter((t) => t.group === 'disruptive' || t.group === 'destructive');
    expect(guarded.length).toBeGreaterThan(0);

    for (const t of guarded) {
      expect(requiresActionDialog(t), `${t.key} must gate on a dialog`).toBe(true);
      if (t.customDialog) {
        expect(t.group).toBe('disruptive');
      } else {
        expect(t.confirm, `${t.key} must specify confirm`).toMatch(/^(simple|type-to-confirm)$/);
        expect(t.title?.trim(), `${t.key} must have a non-empty dialog title`).toBeTruthy();
      }
      if (t.group === 'destructive') {
        expect(t.danger, `${t.key} must set danger: true`).toBe(true);
      }
    }
  });

  it('confirms Lock and Exit kiosk and marks Custom kiosk as a custom dialog', () => {
    const byKey = Object.fromEntries(ACTION_TEMPLATES.map((t) => [t.key, t]));
    expect(byKey.lock).toMatchObject({ group: 'disruptive', confirm: 'simple', title: 'Lock device?', danger: true });
    expect(byKey['kiosk-exit']).toMatchObject({
      group: 'disruptive',
      confirm: 'simple',
      title: 'Exit kiosk mode?',
      danger: true,
    });
    expect(byKey['kiosk-enter']).toMatchObject({ group: 'disruptive', customDialog: true, danger: true });
  });

  it('keeps parameterless safe actions immediate while gating parameterized safe actions', () => {
    const byKey = Object.fromEntries(ACTION_TEMPLATES.map((t) => [t.key, t]));
    expect(requiresActionDialog(byKey.ring)).toBe(false);
    expect(requiresActionDialog(byKey['ring-stop'])).toBe(false);
    expect(requiresActionDialog(byKey['power-adaptive'])).toBe(false);
    expect(requiresActionDialog(byKey.alert)).toBe(true);
    expect(requiresActionDialog(byKey['lockscreen-message'])).toBe(true);
  });

  it('gates disruptive/destructive templates at runtime even if confirm is omitted dynamically', () => {
    const forged = {
      key: 'forged',
      label: 'Forged',
      description: 'Forged disruptive action',
      group: 'disruptive',
      request: { type: 'device.lock' },
    } as unknown as CommandTemplateExt;
    expect(requiresActionDialog(forged)).toBe(true);
  });
});

describe('forceSync', () => {
  afterEach(() => vi.restoreAllMocks());

  it('omits query param by default and sends ?mode=interactive when requested', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL) =>
      new Response(JSON.stringify({ status: 'OK', message: null, data: { connected: true } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await forceSync('WH-1');
    await forceSync('WH-1', 'commands');
    await forceSync('WH-1', 'interactive');

    expect(fetchMock.mock.calls.map(([url]) => String(url))).toEqual([
      '/rest/private/agent/v1/devices/WH-1/sync',
      '/rest/private/agent/v1/devices/WH-1/sync',
      '/rest/private/agent/v1/devices/WH-1/sync?mode=interactive',
    ]);
  });

  it('translates error.agent.sync.* keys through apiErrorText', () => {
    expect(apiErrorText(new ApiError('error.agent.sync.invalidMode', 'ERROR', 400))).toBe(
      'The sync mode isn’t recognized. Reload the page and try again.',
    );
    expect(apiErrorText(new ApiError('error.agent.sync.invalidTarget', 'ERROR', 200))).toBe(
      'Select devices or a configuration to sync, then try again.',
    );
    expect(apiErrorText(new ApiError('error.agent.sync.tooMany', 'ERROR', 200))).toBe(
      'You can sync at most 1,000 devices at once. Narrow the selection and try again.',
    );
  });
});

describe('bulkForceSync', () => {
  afterEach(() => vi.restoreAllMocks());

  it('posts deviceIds or configurationId to /private/agent/v1/bulk/sync', async () => {
    const fetchMock = vi.fn<typeof fetch>(async () =>
      new Response(JSON.stringify({ status: 'OK', message: null, data: { woken: 2, notConnected: 1, skipped: 0 } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const byIds = await bulkForceSync({ deviceIds: [1, 2, 3] });
    expect(byIds).toEqual({ woken: 2, notConnected: 1, skipped: 0 });
    await bulkForceSync({ configurationId: 7, mode: 'interactive' });

    expect(fetchMock.mock.calls.map(([url, init]) => [String(url), JSON.parse(String(init?.body))])).toEqual([
      ['/rest/private/agent/v1/bulk/sync', { deviceIds: [1, 2, 3] }],
      ['/rest/private/agent/v1/bulk/sync', { configurationId: 7, mode: 'interactive' }],
    ]);
  });
});
