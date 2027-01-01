// The device page's Control tab: Clear PIN lockout (queued as kiosk.clearPinLockout, gated on the agent's version and
// capability), Retry apply, which asks the server to send the configuration now instead of after the hour it
// waits after a failure, Install configuration apps, and Reset and wipe closed at the end. Rendered through the real
// routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole, settled, stubApi, usable } from '../test/console';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

function openControl({
  agentVersion = '0.5.0' as string | null,
  failed = false,
  retry = { result: 'queued', connected: true } as Record<string, unknown>,
  syncApps = { queued: 1, failed: 0 } as Record<string, unknown>,
  user = ROLES.superAdmin,
} = {}) {
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    const post = init?.method === 'POST';
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/state`) {
      return { battery: 80, charging: false, locked: false, kioskActive: true, agentVersion, updatedAt: Date.now() };
    }
    if (p === `/agent/v1/devices/${DEVICE.number}/configStatus` && failed) {
      return {
        configurationId: 3, currentRevision: 'b'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: false, supported: true,
        lastCommand: { id: 5, status: 'failed', detail: 'policies.camera: failed', completedAt: Date.now() },
      };
    }
    if (p === `/agent/v1/devices/${DEVICE.number}/commands`) return post ? { id: 42, status: 'pending' } : [];
    if (p === `/agent/v1/devices/${DEVICE.number}/retryConfig` && post) return retry;
    if (p === `/agent/v1/devices/${DEVICE.number}/syncApps` && post) return syncApps;
    if (p === `/agent/v1/devices/${DEVICE.number}/sync` && post) return { connected: true };
    return null;
  });
  renderInConsole(<AppRoutes />, { user, path: `/devices/${DEVICE.number}?tab=control` });
  return fetch;
}

const posts = (fetch: ReturnType<typeof stubApi>, suffix: string) =>
  fetch.mock.calls.filter(([input, init]) => String(input).endsWith(suffix) && init?.method === 'POST');

const toasts = () => Array.from(screen.getByRole('region', { name: 'Notifications' }).querySelectorAll('.toast'));
const toastText = () =>
  toasts()
    .map((t) => t.textContent)
    .join(' | ');

describe('Clear PIN lockout', () => {
  it('queues kiosk.clearPinLockout, gated on the agent capability that handles it', async () => {
    const fetch = openControl();
    const button = (await screen.findByRole('button', { name: 'Clear PIN lockout' })) as HTMLButtonElement;
    await waitFor(() => expect(usable(button)).toBe(true));
    fireEvent.click(button);
    await waitFor(() => expect(posts(fetch, `/devices/${DEVICE.number}/commands`)).toHaveLength(1));
    expect(JSON.parse(String(posts(fetch, `/devices/${DEVICE.number}/commands`)[0][1]?.body))).toEqual({
      type: 'kiosk.clearPinLockout',
      requiresCapability: 'device.kioskClearPinLockout',
    });
    await settled();
  });

  it('is left out on an agent before 0.5.0, and the row says why', async () => {
    openControl({ agentVersion: '0.4.2' });
    await screen.findByText(/Clear PIN lockout needs agent 0\.5\.0 or later/);
    await settled();
    expect(screen.queryByRole('button', { name: 'Clear PIN lockout' })).toBeNull();
  });
});

describe('Reset and wipe', () => {
  it('keeps Reset passcode and Factory reset in a closed card below Remote actions', async () => {
    openControl();
    const actions = await screen.findByRole('region', { name: 'Remote actions' });
    await settled();
    const summary = screen.getByText('Reset and wipe');
    const reset = summary.closest('details') as HTMLDetailsElement;
    expect(reset).not.toBeNull();
    expect(reset.open).toBe(false);
    expect(actions.contains(reset)).toBe(false);
    for (const name of ['Reset passcode', 'Factory reset']) {
      expect(screen.getByRole('button', { name, hidden: true }).closest('details')).toBe(reset);
    }
    expect(within(actions).queryByText('Destructive')).toBeNull();
    expect(within(reset).queryByText('Destructive')).toBeNull();
  });

  it('asks before Reset passcode and Factory reset, and sends nothing until confirmed', async () => {
    const fetch = openControl();
    await screen.findByRole('region', { name: 'Remote actions' });
    await settled();
    const commands = () => posts(fetch, `/devices/${DEVICE.number}/commands`);

    fireEvent.click(screen.getByRole('button', { name: 'Reset passcode', hidden: true }));
    let dialog = await screen.findByRole('alertdialog', { name: 'Reset passcode?' });
    within(dialog).getByText('WH-1');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(commands()).toHaveLength(0);

    fireEvent.click(screen.getByRole('button', { name: 'Factory reset', hidden: true }));
    dialog = await screen.findByRole('alertdialog', { name: 'Factory reset?' });
    const confirm = within(dialog).getByRole('button', { name: 'Factory reset' }) as HTMLButtonElement;
    expect(confirm.disabled).toBe(true);
    fireEvent.change(within(dialog).getByRole('textbox'), { target: { value: 'WIPE' } });
    expect(confirm.disabled).toBe(false);
    expect(commands()).toHaveLength(0);
    fireEvent.click(confirm);
    await waitFor(() => expect(commands()).toHaveLength(1));
    expect(JSON.parse(String(commands()[0][1]?.body))).toMatchObject({ type: 'device.wipe' });
    await settled();
  });
});

describe('Retry apply', () => {
  it('asks the server to send the configuration now, not just for a check-in', async () => {
    const fetch = openControl({ failed: true });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(posts(fetch, `/devices/${DEVICE.number}/retryConfig`)).toHaveLength(1));
    expect(posts(fetch, `/devices/${DEVICE.number}/sync`)).toHaveLength(0);
    await waitFor(() => expect(toastText()).toContain('Configuration sent again'));
    await settled();
  });

  it('says when the device is not connected, so it applies at its next check-in', async () => {
    openControl({ failed: true, retry: { result: 'queued', connected: false } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('isn’t connected right now'));
    await settled();
  });

  it('says when the server can’t build the configuration', async () => {
    openControl({ failed: true, retry: { result: 'buildFailed', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('The configuration can’t be built. See the server log.'));
    expect(toastText()).not.toContain('Configuration sent again');
    await settled();
  });

  it('on a device that applied all but the app permission rules, says why instead of offering it', async () => {
    const fetch = openControl();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (!String(input).endsWith(`/devices/${DEVICE.number}/configStatus`)) return base(input, init);
      const status = {
        configurationId: 3, currentRevision: 'b'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: false, supported: true,
        appPermissionsUnsupported: true, lastCommand: { id: 5, status: 'done', completedAt: Date.now() },
      };
      return new Response(JSON.stringify({ status: 'OK', message: null, data: status }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
    expect(await screen.findByText('App permission rules not applied', undefined, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText(/except its app permission rules, which its agent can’t apply/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Settings → Updates' })).toBeTruthy();
    expect(screen.queryByText('Configuration out of sync')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Retry apply' })).toBeNull();
    await settled();
  });

  it('says when sending it again would change nothing', async () => {
    openControl({ failed: true, retry: { result: 'appPermissionsUnsupported', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('which its agent can’t apply. Sending it again changes nothing.'));
    expect(toastText()).not.toContain('Already applied');
    await settled();
  });

  it('on a device with unsupported sections, lists the withheld sections instead of falling back to out_of_sync', async () => {
    const fetch = openControl();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (!String(input).endsWith(`/devices/${DEVICE.number}/configStatus`)) return base(input, init);
      const status = {
        configurationId: 3, currentRevision: 'b'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: false, supported: true,
        state: 'sections_unsupported', unsupportedSections: ['connectivity', 'appPermissions'],
        lastCommand: { id: 5, status: 'done', completedAt: Date.now() },
      };
      return new Response(JSON.stringify({ status: 'OK', message: null, data: status }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
    expect(await screen.findByText('Some configuration sections not applied', undefined, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText(/except Connectivity, App permissions, which its agent can’t apply/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Settings → Updates' })).toBeTruthy();
    expect(screen.queryByText('Configuration out of sync')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Retry apply' })).toBeNull();
    await settled();
  });

  it('says when sending again changes nothing for unsupported sections', async () => {
    openControl({ failed: true, retry: { result: 'sectionsUnsupported', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('except sections its agent can’t apply. Sending it again changes nothing.'));
    expect(toastText()).not.toContain('Already applied');
    await settled();
  });

  it('says when there was nothing to send', async () => {
    openControl({ failed: true, retry: { result: 'inSync', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('Already applied'));
    await settled();
  });
});

describe('Edit configuration', () => {
  it('wraps the configuration’s name rather than widening the page (v2-btn--wrap)', async () => {
    openControl({ failed: true });
    const edit = await screen.findByRole('link', { name: 'Edit configuration' });
    expect(edit.classList.contains('v2-btn--wrap')).toBe(true);
    await settled();
  });
});

describe('Install configuration apps', () => {
  it('says the apps were queued when all were', async () => {
    openControl({ syncApps: { queued: 3, failed: 0 } });
    fireEvent.click(await screen.findByRole('button', { name: 'Install configuration apps' }));
    await waitFor(() => expect(toastText()).toContain('3 install commands queued.'));
    expect(toasts()[0].classList.contains('ok')).toBe(true);
    await settled();
  });

  it('says how many apps weren’t queued, as a warning', async () => {
    openControl({ syncApps: { queued: 2, failed: 1 } });
    fireEvent.click(await screen.findByRole('button', { name: 'Install configuration apps' }));
    await waitFor(() => expect(toastText()).toContain('1 app wasn’t queued'));
    expect(toastText()).toContain('2 install commands queued');
    expect(toasts()[0].classList.contains('warn')).toBe(true);
    await settled();
  });
});
