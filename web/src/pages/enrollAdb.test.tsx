// Enroll: the ADB tab reuses the minted token without extra mints, shows the three ADB Device-Owner commands
// with full component class names, S6 expected output hints, and D1 policies.usbDebugging post-enrollment outcomes.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { chooseOption } from '../test/select';

vi.mock('../ui/QrCode', () => ({
  QrCode: ({ text }: { text: string }) => <pre data-testid="qr">{text}</pre>,
}));

const LOAD = { timeout: 10_000 };

interface ServedConfig {
  id: number;
  name: string;
  policies?: Record<string, unknown> | null;
}

function serve(
  configs: ServedConfig[] | null,
  options: {
    newDevices?: { available: boolean; configurationId: number | null; name: string | null } | null;
    expiresAt?: () => number;
  } = {},
) {
  let mintCount = 0;
  stubApi((path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/configurations/search') {
      if (!configs) throw new Error('down');
      return configs;
    }
    if (p === '/settings/newDevices') {
      return options.newDevices ?? { available: true, configurationId: 4, name: 'Default' };
    }
    if (p === '/agent/v1/token' && init?.method === 'POST') {
      mintCount += 1;
      const asked = JSON.parse(String(init.body ?? '{}')) as { configurationId?: number };
      return {
        token: `tok-${asked.configurationId ?? 'default'}-${mintCount}`,
        expiresAt: options.expiresAt ? options.expiresAt() : Date.now() + 3600_000,
      };
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/enroll' });
  return { getMintCount: () => mintCount };
}

const page = async () => within(await screen.findByRole('main', undefined, LOAD));

async function chooseConfig(name: string) {
  const main = await page();
  const select = await main.findByRole('combobox', { name: 'Configuration' }, LOAD);
  await waitFor(() => chooseOption(select, name), LOAD);
}

describe('Enroll: ADB tab', () => {
  it('reuses the existing token on tab switch and renders full-class commands + S6 hint', async () => {
    const { getMintCount } = serve([
      { id: 4, name: 'Default', policies: {} },
      { id: 5, name: 'Kiosk Fleet', policies: { usbDebugging: false } },
    ]);

    const main = await page();
    // Wait for initial token mint on the default QR tab.
    await waitFor(() => expect(getMintCount()).toBe(1), LOAD);

    // Switch QR -> Token -> ADB: never mints duplicate tokens.
    fireEvent.click(main.getByRole('tab', { name: 'Token' }));
    await main.findByLabelText('Enrollment token', undefined, LOAD);
    fireEvent.click(main.getByRole('tab', { name: 'ADB' }));

    const adbTab = main.getByRole('tab', { name: 'ADB' });
    expect(adbTab.getAttribute('aria-selected')).toBe('true');
    expect(getMintCount()).toBe(1);

    const panel = main.getByRole('tabpanel');
    const codeBlocks = Array.from(panel.querySelectorAll('pre code')).map((el) => el.textContent ?? '');
    expect(codeBlocks).toHaveLength(3);
    expect(codeBlocks[0]).toBe('adb install -r mdmesh-agent.apk');
    expect(codeBlocks[1]).toMatch(
      /^adb shell dpm set-device-owner [a-z0-9._]+\/com\.mdmesh\.agent\.admin\.AdminReceiver$/,
    );
    expect(codeBlocks[2]).toContain('adb shell am broadcast --include-stopped-packages');
    expect(codeBlocks[2]).toContain('-a com.mdmesh.agent.action.ADB_ENROLL');
    expect(codeBlocks[2]).toMatch(
      /-n [a-z0-9._]+\/com\.mdmesh\.agent\.provisioning\.AdbEnrollReceiver /,
    );
    expect(codeBlocks[2]).toContain(`--es com.mdmesh.SERVER_URL '${window.location.origin}'`);
    expect(codeBlocks[2]).toContain(`--es com.mdmesh.ENROLL_TOKEN 'tok-default-1'`);
    // MF2 invariant: never shorthand /.Class.
    for (const cmd of codeBlocks) {
      expect(cmd).not.toContain('/.');
    }

    // S6 expected output and troubleshooting hint.
    expect(panel.textContent).toContain('result=-1, data="enrolling"');
    expect(panel.textContent).toContain('result=0');
    expect(panel.textContent).toContain('data=');
    expect(panel.textContent).toContain('--include-stopped-packages');

    await settled();
  });

  it('renders accurate post-enrollment usbDebugging outcomes for block, on, unmanaged, and unknown configs', async () => {
    serve([
      { id: 4, name: 'Default', policies: {} },
      { id: 5, name: 'Locked Kiosk', policies: { usbDebugging: false } },
      { id: 6, name: 'Lab Device', policies: { usbDebugging: true } },
      { id: 7, name: 'Open Fleet' },
    ]);

    const main = await page();
    fireEvent.click(main.getByRole('tab', { name: 'ADB' }));

    // Server default (#4 Default) has policies: {} -> unmanaged.
    await waitFor(() => {
      expect(main.getByText(/USB debugging is not managed by Default/)).toBeTruthy();
      expect(main.getByText(/set USB debugging to Block in this configuration for production fleets/)).toBeTruthy();
    }, LOAD);

    // Block -> warning callout explaining ADB disconnects and cannot reconnect.
    await chooseConfig('Locked Kiosk');
    await waitFor(() => {
      const text = main.getByText(/Locked Kiosk blocks USB debugging once applied/);
      expect(text.textContent).toMatch(/disconnect immediately and cannot reconnect over USB/);
      expect(text.closest('.v2-callout--warn')).not.toBeNull();
    }, LOAD);

    // On -> info callout explaining ADB stays enabled (test devices).
    await chooseConfig('Lab Device');
    await waitFor(() => {
      const text = main.getByText(/Lab Device keeps USB debugging on after enrollment/);
      expect(text.textContent).toMatch(/test devices/);
      expect(text.closest('.v2-callout--info')).not.toBeNull();
    }, LOAD);

    // Unmanaged (no policies object at all).
    await chooseConfig('Open Fleet');
    await waitFor(() => {
      expect(main.getByText(/USB debugging is not managed by Open Fleet/)).toBeTruthy();
    }, LOAD);

    await settled();
  });

  it('shows an honest fallback notice when configurations fail to load', async () => {
    serve(null, { newDevices: { available: true, configurationId: 4, name: 'Default' } });
    const main = await page();
    fireEvent.click(main.getByRole('tab', { name: 'ADB' }));
    await waitFor(() => {
      expect(main.getByText(/Choose a configuration above to see its USB debugging policy/)).toBeTruthy();
    }, LOAD);
    await settled();
  });

  it('copies individual commands and all commands to the clipboard, and mints a fresh token on New token', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    });

    const { getMintCount } = serve([{ id: 4, name: 'Default', policies: { usbDebugging: false } }]);
    const main = await page();
    fireEvent.click(main.getByRole('tab', { name: 'ADB' }));

    const copyStep2 = await main.findByRole('button', { name: /Copy: Grant Device Owner/ }, LOAD);
    fireEvent.click(copyStep2);
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1), LOAD);
    expect(writeText.mock.calls[0][0]).toMatch(
      /^adb shell dpm set-device-owner [a-z0-9._]+\/com\.mdmesh\.agent\.admin\.AdminReceiver$/,
    );

    const copyAll = main.getByRole('button', { name: 'Copy all commands' });
    fireEvent.click(copyAll);
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(2), LOAD);
    const allCopied = String(writeText.mock.calls[1][0]);
    expect(allCopied.split('\n')).toHaveLength(3);
    expect(allCopied).toContain('adb install -r mdmesh-agent.apk');
    expect(allCopied).toContain('--es com.mdmesh.ENROLL_TOKEN \'tok-default-1\'');

    // Minting a new token refreshes Step 3 in place.
    fireEvent.click(main.getByRole('button', { name: 'New token' }));
    await waitFor(() => {
      expect(getMintCount()).toBe(2);
      expect(main.getByRole('tabpanel').textContent).toContain("'tok-default-2'");
    }, LOAD);

    await settled();
  });

  it('hides commands when the token is expired', async () => {
    serve([{ id: 4, name: 'Default', policies: {} }], { expiresAt: () => Date.now() - 1000 });
    const main = await page();
    fireEvent.click(main.getByRole('tab', { name: 'ADB' }));
    await waitFor(() => {
      expect(main.getByText('This token has expired.')).toBeTruthy();
    }, LOAD);
    expect(main.getByRole('tabpanel').querySelectorAll('pre code')).toHaveLength(0);
    await settled();
  });
});
