// Enroll: the JSON (adb) tab gives the code as enroll.json, with the page's Wi-Fi, to download or copy (the page doesn't
// show its contents), and the adb commands that push it (agent FileProvisioning, issue #196).
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { buildEnrollJson } from '../enroll/provisioning';
import { renderInConsole, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };

function stubToken() {
  stubApi((path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/configurations/search') return [];
    if (p === '/agent/v1/token' && init?.method === 'POST') return { token: 'tok-1', expiresAt: Date.now() + 3600_000 };
    return null;
  });
}

afterEach(() => vi.restoreAllMocks());

/** Clicks Download and returns the file the browser would save, by name and parsed contents. */
async function download(main: ReturnType<typeof within>): Promise<{ name: string; json: Record<string, string> }> {
  const created: Blob[] = [];
  URL.createObjectURL = vi.fn((b: Blob) => {
    created.push(b);
    return 'blob:enroll';
  }) as typeof URL.createObjectURL;
  URL.revokeObjectURL = vi.fn();
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
  fireEvent.click(main.getByRole('button', { name: 'Download enroll.json' }));
  expect(click).toHaveBeenCalledTimes(1);
  const anchor = click.mock.contexts[0] as HTMLAnchorElement;
  return { name: anchor.download, json: JSON.parse(await created[0].text()) as Record<string, string> };
}

describe('Enroll: JSON (adb) tab', () => {
  it('downloads enroll.json with the token and this server in one click, without showing it', async () => {
    stubToken();
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));
    fireEvent.click(await main.findByRole('tab', { name: 'JSON (adb)' }, LOAD));
    const button = await main.findByRole('button', { name: 'Download enroll.json' }, LOAD);
    await waitFor(() => expect((button as HTMLButtonElement).disabled).toBe(false), LOAD);

    // The token is not on the page (it is in the file, and on the Token tab).
    expect(main.queryByText(/tok-1/)).toBeNull();
    const { name, json } = await download(main);
    expect(name).toBe('enroll.json');
    expect(json['com.mdmesh.ENROLL_TOKEN']).toBe('tok-1');
    expect(json['com.mdmesh.SERVER_URL']).toBe(window.location.origin);
    expect(json['android.app.extra.PROVISIONING_WIFI_SSID']).toBeUndefined();

    expect(main.getByLabelText('adb commands').textContent).toMatch(/adb push enroll\.json \/sdcard\/Android\/data\//);
    await settled();
  });

  it('carries the Wi-Fi from step 1, and says the password is in the file', async () => {
    stubToken();
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));
    fireEvent.click(await main.findByRole('switch', { name: 'Join Wi-Fi during setup' }, LOAD));
    fireEvent.change(main.getByLabelText('Network name'), { target: { value: 'Office' } });
    fireEvent.change(main.getByLabelText('Wi-Fi password'), { target: { value: 'long-enough-1' } });
    fireEvent.click(main.getByRole('tab', { name: 'JSON (adb)' }));

    await main.findByText(/The Wi-Fi password is written into the file/, undefined, LOAD);
    const { json } = await download(main);
    expect(json['android.app.extra.PROVISIONING_WIFI_SSID']).toBe('Office');
    expect(json['android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE']).toBe('WPA');
    expect(json['android.app.extra.PROVISIONING_WIFI_PASSWORD']).toBe('long-enough-1');
    await settled();
  });
});

describe('Enroll: JSON (adb) commands', () => {
  it('copies the commands with a final newline, so a paste runs the last one too', async () => {
    stubToken();
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    renderInConsole(<AppRoutes />, { path: '/enroll' });
    const main = within(await screen.findByRole('main', undefined, LOAD));
    fireEvent.click(await main.findByRole('tab', { name: 'JSON (adb)' }, LOAD));
    fireEvent.click(await main.findByRole('button', { name: 'Copy commands' }, LOAD));
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1), LOAD);
    const text = (writeText.mock.calls[0] as unknown[])[0] as string;
    expect(text.endsWith('MainActivity\n')).toBe(true);
    expect(text.split('\n')).toHaveLength(5);
    await settled();
  });
});

describe('buildEnrollJson', () => {
  it('leaves out a Wi-Fi the device could not join, as the QR does', () => {
    const json = JSON.parse(buildEnrollJson('t', { ssid: 'Office', security: 'WPA' })) as Record<string, string>;
    expect(json['android.app.extra.PROVISIONING_WIFI_SSID']).toBeUndefined();
    expect(json['com.mdmesh.ENROLL_TOKEN']).toBe('t');
  });

  it('gives an open network no password', () => {
    const json = JSON.parse(buildEnrollJson('t', { ssid: 'Guest', security: 'NONE', password: 'x' })) as Record<
      string,
      string
    >;
    expect(json['android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE']).toBe('NONE');
    expect(json['android.app.extra.PROVISIONING_WIFI_PASSWORD']).toBeUndefined();
  });
});
