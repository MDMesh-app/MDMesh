// The device page's Control tab: Clear PIN lockout (queued as kiosk.clearPinLockout, gated on the agent's version and
// capability), Retry apply, which asks the server to send the configuration now instead of after the hour it
// waits after a failure, and Install configuration apps. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';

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
    await waitFor(() => expect(button.disabled).toBe(false));
    fireEvent.click(button);
    await waitFor(() => expect(posts(fetch, `/devices/${DEVICE.number}/commands`)).toHaveLength(1));
    expect(JSON.parse(String(posts(fetch, `/devices/${DEVICE.number}/commands`)[0][1]?.body))).toEqual({
      type: 'kiosk.clearPinLockout',
      requiresCapability: 'device.kioskClearPinLockout',
    });
    await settled();
  });

  it('is unavailable on an agent before 0.5.0, and says why', async () => {
    openControl({ agentVersion: '0.4.2' });
    await screen.findByText(/Clear PIN lockout needs agent 0\.5\.0 or later/);
    await settled();
    expect((screen.getByRole('button', { name: 'Clear PIN lockout' }) as HTMLButtonElement).disabled).toBe(true);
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

  it('on a device that applied all but the app access list, says why instead of offering it', async () => {
    const fetch = openControl();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (!String(input).endsWith(`/devices/${DEVICE.number}/configStatus`)) return base(input, init);
      const status = {
        configurationId: 3, currentRevision: 'b'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: false, supported: true,
        appAccessUnsupported: true, lastCommand: { id: 5, status: 'done', completedAt: Date.now() },
      };
      return new Response(JSON.stringify({ status: 'OK', message: null, data: status }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
    expect(await screen.findByText('App access not applied', undefined, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText(/except its app access list, which its agent can’t apply: it needs agent 0\.7\.0 or later/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Settings → Updates' })).toBeTruthy();
    expect(screen.queryByText('Configuration out of sync')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Retry apply' })).toBeNull();
    await settled();
  });

  it('names the app access list before the permission rules when the agent can apply neither', async () => {
    const fetch = openControl();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (!String(input).endsWith(`/devices/${DEVICE.number}/configStatus`)) return base(input, init);
      const status = {
        configurationId: 3, currentRevision: 'b'.repeat(64), appliedRevision: 'a'.repeat(64), inSync: false, supported: true,
        appPermissionsUnsupported: true, appAccessUnsupported: true,
        lastCommand: { id: 5, status: 'done', completedAt: Date.now() },
      };
      return new Response(JSON.stringify({ status: 'OK', message: null, data: status }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
    expect(await screen.findByText('App access not applied', undefined, { timeout: 10_000 })).toBeTruthy();
    expect(screen.queryByText('App permission rules not applied')).toBeNull();
    await settled();
  });

  it('says when sending it again would change nothing for the app access list', async () => {
    openControl({ failed: true, retry: { result: 'appAccessUnsupported', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('all but the app access list, which its agent can’t apply. Sending it again changes nothing.'));
    expect(toastText()).not.toContain('Already applied');
    expect(toasts()[0].classList.contains('warn')).toBe(true);
    await settled();
  });

  it('says when there was nothing to send', async () => {
    openControl({ failed: true, retry: { result: 'inSync', connected: true } });
    fireEvent.click(await screen.findByRole('button', { name: 'Retry apply' }));
    await waitFor(() => expect(toastText()).toContain('Already applied'));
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

describe('App access outcomes', () => {
  /** The panel for a device in sync whose last apply left these outcomes. */
  function openWithOutcomes(outcomes: Record<string, string>) {
    const fetch = openControl();
    const base = fetch.getMockImplementation()!;
    const revision = 'a'.repeat(64);
    fetch.mockImplementation(async (input, init) => {
      if (!String(input).endsWith(`/devices/${DEVICE.number}/configStatus`)) return base(input, init);
      const status = {
        configurationId: 3, currentRevision: revision, appliedRevision: revision, inSync: true, supported: true,
        lastCommand: { id: 5, status: 'done', detail: JSON.stringify({ revision, outcomes }), completedAt: Date.now() },
      };
      return new Response(JSON.stringify({ status: 'OK', message: null, data: status }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
  }

  it('shows a rule Android refused as Refused by Android, with the reason, and the device still in sync', async () => {
    openWithOutcomes({
      'appAccess.com.android.vending': 'refused: Android doesn’t allow suspending this app',
      'appAccess.com.android.chrome': 'applied',
    });
    expect(await screen.findByText('Some settings aren’t supported', undefined, { timeout: 10_000 })).toBeTruthy();
    const row = screen.getByText('App access: com.android.vending').closest('li')!;
    expect(row.textContent).toContain('Android doesn’t allow suspending this app');
    expect(row.textContent).toContain('Refused by Android');
    expect(row.textContent).not.toContain('Failed');
    expect(screen.queryByRole('button', { name: 'Retry apply' })).toBeNull();
    await settled();
  });

  it('shows an app that is not installed as Not installed, not as a failure', async () => {
    openWithOutcomes({ 'appAccess.com.example.missing': 'not-installed' });
    const row = (await screen.findByText('App access: com.example.missing', undefined, { timeout: 10_000 })).closest('li')!;
    expect(row.textContent).toContain('Not installed');
    expect(screen.queryByText('Configuration didn’t apply')).toBeNull();
    await settled();
  });
});
