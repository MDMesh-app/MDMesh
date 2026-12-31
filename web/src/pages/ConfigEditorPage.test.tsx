// Configuration editor: the Follow latest app versions (`autoUpdate`) toggle in the Apps section.
// Verifies visibility regardless of kiosk mode, clean dirty detection for false vs absent defaults,
// toggling and saving, new configurations, and read-only built-in templates.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Configuration } from '../api/configurations';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';

function openEditor({
  config = { id: 7, name: 'Warehouse', kioskMode: false, autoUpdate: false, extensions: {} },
  path = `/configurations/${config.id ?? 7}`,
  backgroundImageInfo,
}: {
  config?: Partial<Configuration>;
  path?: string;
  backgroundImageInfo?: Record<string, unknown>;
} = {}) {
  const stored: Configuration = { name: 'Warehouse', extensions: {}, ...config };
  const puts: Record<string, unknown>[] = [];
  const api = stubApi((url, init) => {
    const p = new URL(url, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return { ...stored, ...body };
    }
    if (p === '/private/configurations/search') return [stored];
    if (stored.id != null && p === `/private/configurations/${stored.id}`) return stored;
    if (stored.id != null && p === `/private/configurations/applications/${stored.id}`) return [];
    if (backgroundImageInfo && p === `/private/configurations/backgroundImage/${String(backgroundImageInfo.fileId)}`) {
      return backgroundImageInfo;
    }
    if (p.startsWith('/private/applications/search')) return [];
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return stored.id != null
        ? [{ configurationId: stored.id, total: 2, inSync: 2, outOfSync: 0, unsupported: 0, neverSeen: 0 }]
        : [];
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path, user: ROLES.superAdmin });
  return { puts, api };
}

const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });
const navEntry = (label: string) =>
  within(screen.getByRole('tablist', { name: 'Sections' })).getByRole('tab', { name: new RegExp(`^${label}`) });
async function openTab(label: string) {
  const nav = await screen.findByRole('tablist', { name: 'Sections' });
  fireEvent.click(within(nav).getByRole('tab', { name: new RegExp(`^${label}`) }));
}

describe('Configuration editor: Follow latest app versions (autoUpdate)', () => {
  it('renders enabled in the Apps section even when kiosk mode is off, toggles dirty, and saves autoUpdate: true', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, autoUpdate: false, extensions: {} },
    });

    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const appsCard = within(appsHeading.closest('section')!);
    const toggle = appsCard.getByRole<HTMLButtonElement>('switch', { name: 'Follow latest app versions' });

    expect(toggle.disabled).toBe(false);
    expect(toggle.getAttribute('aria-checked')).toBe('false');
    expect(saveBar()).toBeNull();

    // Quiet `?` Toggletip next to the label reveals the detailed explanation.
    fireEvent.click(appsCard.getByRole('button', { name: 'More about Follow latest app versions' }));
    expect(screen.getByRole('tooltip').textContent).toMatch(
      /Existing pinned versions also move to the latest version when turned on\./,
    );

    // Toggling on marks the form and Apps section dirty.
    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('true');
    expect(saveBar()).not.toBeNull();
    expect(navEntry('Apps').textContent).toContain('1 changed');

    // Saving sends autoUpdate: true in the PUT payload.
    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].autoUpdate).toBe(true);
    await settled();
  });

  it('does not spuriously mark untouched configs dirty when autoUpdate is absent, and returns clean when toggled back off', async () => {
    openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, extensions: {} },
    });

    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const toggle = within(appsHeading.closest('section')!).getByRole<HTMLButtonElement>('switch', {
      name: 'Follow latest app versions',
    });

    expect(toggle.getAttribute('aria-checked')).toBe('false');
    expect(saveBar()).toBeNull();

    fireEvent.click(toggle);
    expect(saveBar()).not.toBeNull();

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('false');
    expect(saveBar()).toBeNull();
  });

  it('shows checked when autoUpdate is true and sends autoUpdate: false when turned off', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, autoUpdate: true, extensions: {} },
    });

    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const toggle = within(appsHeading.closest('section')!).getByRole<HTMLButtonElement>('switch', {
      name: 'Follow latest app versions',
    });

    expect(toggle.getAttribute('aria-checked')).toBe('true');
    expect(saveBar()).toBeNull();

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('false');
    expect(saveBar()).not.toBeNull();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].autoUpdate).toBe(false);
    await settled();
  });

  it('defaults autoUpdate to false on a new configuration and saves autoUpdate: true when enabled', async () => {
    const { puts } = openEditor({ path: '/configurations/new' });

    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Auto Rollout' } });
    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const toggle = within(appsHeading.closest('section')!).getByRole<HTMLButtonElement>('switch', {
      name: 'Follow latest app versions',
    });
    expect(toggle.getAttribute('aria-checked')).toBe('false');

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('true');

    fireEvent.click(within(saveBar()!).getByRole('button', { name: 'Create configuration' }));
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].autoUpdate).toBe(true);
    await settled();
  });

  it('does not trigger KioskConfirmModal when toggling autoUpdate on a kiosk-mode configuration', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: true, password: '482139', autoUpdate: false, extensions: {} },
    });

    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const toggle = within(appsHeading.closest('section')!).getByRole<HTMLButtonElement>('switch', {
      name: 'Follow latest app versions',
    });

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('true');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].autoUpdate).toBe(true);
    expect(screen.queryByRole('dialog')).toBeNull();
    await settled();
  });

  it('keeps the switch read-only on a built-in template', async () => {
    openEditor({
      config: { id: 1, name: 'Managed Launcher', kioskMode: false, autoUpdate: false, extensions: {} },
    });

    await openTab('Apps');
    const appsHeading = await screen.findByRole('heading', { name: 'Apps', level: 2 });
    await settled();
    const toggle = within(appsHeading.closest('section')!).getByRole<HTMLButtonElement>('switch', {
      name: 'Follow latest app versions',
    });
    expect(toggle.disabled).toBe(true);
  });
});

describe('Configuration editor: OS updates (policies.systemUpdate)', () => {
  it('configures windowed OS updates with a freeze period, shows nav dirty state, and saves canonical JSON', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, extensions: {} },
    });

    await openTab('Updates');
    const updatesHeading = await screen.findByRole('heading', { name: 'Updates', level: 2 });
    await settled();
    const updatesCard = within(updatesHeading.closest('section')!);

    fireEvent.click(updatesCard.getByRole('radio', { name: 'Windowed' }));
    expect(saveBar()).not.toBeNull();
    expect(navEntry('Updates').textContent).toContain('1 changed');

    fireEvent.change(updatesCard.getByLabelText('Start'), { target: { value: '23:00' } });
    fireEvent.change(updatesCard.getByLabelText('End'), { target: { value: '02:00' } });
    fireEvent.click(updatesCard.getByRole('button', { name: 'Add freeze period' }));

    // Incomplete freeze period blocks saving and flags the Updates nav item.
    expect(navEntry('Updates').textContent).toContain('Check updates');
    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    fireEvent.change(updatesCard.getByLabelText('Freeze period 1 start date (MM-DD)'), { target: { value: '11-20' } });
    fireEvent.change(updatesCard.getByLabelText('Freeze period 1 end date (MM-DD)'), { target: { value: '12-31' } });
    expect(navEntry('Updates').textContent).toContain('1 changed');

    fireEvent.click(saveBtn);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({
      systemUpdate: {
        policy: 'windowed',
        windowStart: 1380,
        windowEnd: 120,
        freezePeriods: [{ start: '11-20', end: '12-31' }],
      },
    });
    await settled();
  });
});

describe('Configuration editor: cellular and connectivity policies', () => {
  it('renders all 8 toggles in Network, shows min-API badges, persists to policies JSON, and clears on Not managed', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Field', kioskMode: false, policies: { tethering: false }, extensions: {} },
    });

    await openTab('Network');
    const networkHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const networkCard = within(networkHeading.closest('section')!);

    // Grouped cleanly under Network with Android version badges for gated toggles.
    expect(networkCard.getByRole('heading', { name: 'Cellular and calling', level: 3 })).toBeTruthy();
    expect(networkCard.getByText('Android 8.0+')).toBeTruthy();
    expect(networkCard.getByText('Android 9+')).toBeTruthy();

    // Existing policy value loads as Block, untouched is clean.
    const tetheringGroup = networkCard.getByRole('radiogroup', { name: 'Tethering and hotspot' });
    expect(within(tetheringGroup).getByRole('radio', { name: 'Block' }).getAttribute('aria-checked')).toBe('true');
    expect(saveBar()).toBeNull();

    // Block Airplane mode and allow Data roaming, while releasing Tethering back to Not managed.
    fireEvent.click(within(networkCard.getByRole('radiogroup', { name: 'Airplane mode' })).getByRole('radio', { name: 'Block' }));
    fireEvent.click(within(networkCard.getByRole('radiogroup', { name: 'Data roaming' })).getByRole('radio', { name: 'Allow' }));
    fireEvent.click(within(tetheringGroup).getByRole('radio', { name: 'Not managed' }));

    expect(saveBar()).not.toBeNull();
    expect(navEntry('Network').textContent).toContain('3 changed');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ airplaneMode: false, dataRoaming: true });
    await settled();
  });
});

describe('Configuration editor: USB debugging (policies.usbDebugging)', () => {
  it('shows the adb hazard banner only on Block, saves policies.usbDebugging: false, and clears it on Not managed', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, policies: {}, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);
    const group = securityCard.getByRole('radiogroup', { name: 'USB debugging' });

    // Not managed by default: no hazard banner and no kiosk warning.
    expect(within(group).getByRole('radio', { name: 'Not managed' }).getAttribute('aria-checked')).toBe('true');
    expect(securityCard.queryByText(/ends active USB and wireless ADB sessions/i)).toBeNull();
    expect(securityCard.queryByText(/On with kiosk mode/i)).toBeNull();

    // Selecting Block shows the adb hazard banner and marks Security dirty.
    fireEvent.click(within(group).getByRole('radio', { name: 'Block' }));
    expect(securityCard.getByText(/ends active USB and wireless ADB sessions/i)).toBeTruthy();
    expect(securityCard.queryByText(/On with kiosk mode/i)).toBeNull();
    expect(navEntry('Security').textContent).toContain('1 changed');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ usbDebugging: false });
    await settled();
  });

  it('clears policies.usbDebugging when switching from managed back to Not managed', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, policies: { usbDebugging: false }, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);
    const group = securityCard.getByRole('radiogroup', { name: 'USB debugging' });

    expect(within(group).getByRole('radio', { name: 'Block' }).getAttribute('aria-checked')).toBe('true');
    expect(securityCard.getByText(/ends active USB and wireless ADB sessions/i)).toBeTruthy();

    fireEvent.click(within(group).getByRole('radio', { name: 'Not managed' }));
    expect(securityCard.queryByText(/ends active USB and wireless ADB sessions/i)).toBeNull();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({});
    await settled();
  });

  it('shows the inline kiosk warning only when kioskMode is true and usbDebugging is On, and saves policies.usbDebugging: true', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Kiosk', kioskMode: true, password: '482139', policies: {}, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);
    const group = securityCard.getByRole('radiogroup', { name: 'USB debugging' });

    expect(securityCard.queryByText(/On with kiosk mode/i)).toBeNull();

    fireEvent.click(within(group).getByRole('radio', { name: 'On' }));
    expect(
      securityCard.getByText(
        /On with kiosk mode: a computer this device trusted before kiosk started can leave the kiosk\./,
      ),
    ).toBeTruthy();
    expect(securityCard.queryByText(/ends active USB and wireless ADB sessions/i)).toBeNull();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ usbDebugging: true });
    await settled();
  });

  it('does not show the kiosk warning when usbDebugging is On and kioskMode is off', async () => {
    openEditor({
      config: { id: 7, name: 'Test Bench', kioskMode: false, policies: { usbDebugging: true }, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);
    const group = securityCard.getByRole('radiogroup', { name: 'USB debugging' });

    expect(within(group).getByRole('radio', { name: 'On' }).getAttribute('aria-checked')).toBe('true');
    expect(securityCard.queryByText(/On with kiosk mode/i)).toBeNull();
    expect(securityCard.queryByText(/ends active USB and wireless ADB sessions/i)).toBeNull();
  });
});

describe('Configuration editor: app and hardware lockdown policies', () => {
  it('renders all 4 fields, shows the usb hazard banner only on Block, persists to policies, and clears on Not managed', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Hardened', kioskMode: false, policies: { uninstallApps: false }, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);

    expect(securityCard.getAllByText('Android 12+').length).toBeGreaterThanOrEqual(2);

    const usbDataGroup = securityCard.getByRole('radiogroup', { name: 'USB data signaling' });
    expect(securityCard.queryByText(/cuts off wired file transfer, ADB, and USB peripherals/i)).toBeNull();

    // Selecting Block on USB data signaling reveals the usb hazard banner (charging continues).
    fireEvent.click(within(usbDataGroup).getByRole('radio', { name: 'Block' }));
    expect(securityCard.getByText(/cuts off wired file transfer, ADB, and USB peripherals.*charging continues/i)).toBeTruthy();

    // Switching to Allow hides the usb hazard banner.
    fireEvent.click(within(usbDataGroup).getByRole('radio', { name: 'Allow' }));
    expect(securityCard.queryByText(/cuts off wired file transfer, ADB, and USB peripherals/i)).toBeNull();

    // Block USB data signaling, Install unknown apps, and Device lock screen; release App uninstalls to Not managed.
    fireEvent.click(within(usbDataGroup).getByRole('radio', { name: 'Block' }));
    fireEvent.click(within(securityCard.getByRole('radiogroup', { name: 'Install unknown apps' })).getByRole('radio', { name: 'Block' }));
    fireEvent.click(within(securityCard.getByRole('radiogroup', { name: 'Device lock screen' })).getByRole('radio', { name: 'Block' }));
    fireEvent.click(within(securityCard.getByRole('radiogroup', { name: 'App uninstalls' })).getByRole('radio', { name: 'Not managed' }));

    expect(navEntry('Security').textContent).toContain('4 changed');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({
      usbDataSignaling: false,
      installUnknownSources: false,
      keyguard: false,
    });
    await settled();
  });
});

describe('Configuration editor: Organization, lock-screen text, and kiosk title', () => {
  it('edits organization fields, validates oversized input, trims on save, and omits empty organization on clear', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, policies: {}, extensions: {} },
    });

    const identityHeading = await screen.findByRole('heading', { name: 'Identity', level: 2 });
    await settled();
    const identityCard = within(identityHeading.closest('section')!);

    expect(identityCard.getByText('Android 8.0+')).toBeTruthy();

    const orgName = identityCard.getByLabelText('Organization name');
    const lockScreen = identityCard.getByLabelText('Lock-screen text');
    const shortSupport = identityCard.getByLabelText('Short support message');
    const longSupport = identityCard.getByLabelText('Long support message');

    // Invalid oversized name blocks save and flags the Identity nav entry.
    fireEvent.change(orgName, { target: { value: 'A'.repeat(129) } });
    expect(identityCard.getByText('Organization name must be 128 characters or fewer.')).toBeTruthy();
    expect(navEntry('Identity').textContent).toContain('Check organization');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    // Valid trimmed values save under policies.organization.
    fireEvent.change(orgName, { target: { value: '  Acme Fleet  ' } });
    fireEvent.change(lockScreen, { target: { value: '  Property of Acme\nCall 555-0100  ' } });
    fireEvent.change(shortSupport, { target: { value: 'Blocked by IT' } });
    fireEvent.change(longSupport, { target: { value: 'Contact IT support.' } });
    expect(navEntry('Identity').textContent).toContain('1 changed');

    fireEvent.click(saveBtn);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({
      organization: {
        name: 'Acme Fleet',
        lockScreenInfo: 'Property of Acme\nCall 555-0100',
        shortSupportMessage: 'Blocked by IT',
        longSupportMessage: 'Contact IT support.',
      },
    });
    await settled();
  });

  it('omits policies.organization when all organization sub-fields are cleared', async () => {
    const { puts } = openEditor({
      config: {
        id: 7,
        name: 'Warehouse',
        kioskMode: false,
        policies: { organization: { name: 'Acme Fleet' }, tethering: false },
        extensions: {},
      },
    });

    const identityHeading = await screen.findByRole('heading', { name: 'Identity', level: 2 });
    await settled();
    const identityCard = within(identityHeading.closest('section')!);

    fireEvent.change(identityCard.getByLabelText('Organization name'), { target: { value: '   ' } });
    expect(saveBar()).not.toBeNull();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ tethering: false });
    await settled();
  });

  it('supports all 3 kiosk title states (Default, Custom, Hidden), updates LiveKioskPolicyPreview, and persists cleanly', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'POS', kioskMode: true, password: '482139', policies: {}, extensions: {} },
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskCard = within(kioskHeading.closest('section')!);
    const modeGroup = kioskCard.getByRole('radiogroup', { name: 'Kiosk header mode' });

    // Default state renders MDMesh Kiosk and hides the custom text input.
    expect(within(modeGroup).getByRole('radio', { name: 'Default' }).getAttribute('aria-checked')).toBe('true');
    expect(kioskCard.queryByLabelText('Kiosk title')).toBeNull();
    expect(kioskCard.getByText('MDMesh Kiosk')).toBeTruthy();

    // Hidden state hides the launcher header in the live preview and saves policies.kioskTitle = "".
    fireEvent.click(within(modeGroup).getByRole('radio', { name: 'Hidden' }));
    expect(kioskCard.queryByText('MDMesh Kiosk')).toBeNull();
    const titleCell = kioskCard.getByText('Header title').closest<HTMLElement>('.v2-lk__cell')!;
    expect(within(titleCell).getByText('Hidden')).toBeTruthy();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ kioskTitle: '' });
    await settled();
  });

  it('validates Custom kiosk title, focuses the input on Save error, and saves trimmed custom title', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'POS', kioskMode: true, password: '482139', policies: {}, extensions: {} },
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskCard = within(kioskHeading.closest('section')!);
    const modeGroup = kioskCard.getByRole('radiogroup', { name: 'Kiosk header mode' });

    // Switching to Custom reveals the text input and requires non-empty text.
    fireEvent.click(within(modeGroup).getByRole('radio', { name: 'Custom' }));
    const titleInput = kioskCard.getByLabelText('Kiosk title');
    expect(kioskCard.getByText('Enter a custom kiosk title, or choose Default or Hidden.')).toBeTruthy();
    expect(navEntry('Kiosk').textContent).toContain('Check title');

    // Oversized title blocks saving and focuses the <input> (not the label <span>).
    fireEvent.change(titleInput, { target: { value: 'T'.repeat(81) } });
    expect(kioskCard.getByText('Kiosk title must be 80 characters or fewer.')).toBeTruthy();

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);
    expect(document.activeElement).toBe(titleInput);

    // Valid title updates live preview immediately and saves trimmed under policies.kioskTitle.
    fireEvent.change(titleInput, { target: { value: '  Store #42 POS  ' } });
    expect(kioskCard.getAllByText('Store #42 POS').length).toBeGreaterThanOrEqual(2);
    expect(navEntry('Kiosk').textContent).toContain('1 changed');

    fireEvent.click(saveBtn);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({ kioskTitle: 'Store #42 POS' });
    await settled();
  });

  it('keeps an invalid kiosk title outside the inert fold when kioskMode is turned off so saving is never dead-ended', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'POS', kioskMode: true, password: '482139', policies: {}, extensions: {} },
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskSection = kioskHeading.closest('section')!;
    const kioskCard = within(kioskSection);

    // Enter an invalid custom title (> 80 chars).
    fireEvent.click(within(kioskCard.getByRole('radiogroup', { name: 'Kiosk header mode' })).getByRole('radio', { name: 'Custom' }));
    const titleInput = kioskCard.getByLabelText<HTMLInputElement>('Kiosk title');
    fireEvent.change(titleInput, { target: { value: 'T'.repeat(81) } });
    expect(kioskCard.getByText('Kiosk title must be 80 characters or fewer.')).toBeTruthy();

    // Turn kioskMode OFF: the invalid title row stays pulled out of the inert fold, editable, with its error visible.
    fireEvent.click(kioskCard.getByRole('switch', { name: 'Kiosk mode' }));
    const keptInput = kioskCard.getByLabelText<HTMLInputElement>('Kiosk title');
    expect(keptInput.disabled).toBe(false);
    expect(keptInput.closest('[inert]')).toBeNull();
    expect(kioskCard.getByText('Kiosk title must be 80 characters or fewer.')).toBeTruthy();

    // Switching back to Default clears the error and unblocks saving cleanly (turning kioskMode off opens the confirm modal).
    fireEvent.click(within(kioskCard.getByRole('radiogroup', { name: 'Kiosk header mode' })).getByRole('radio', { name: 'Default' }));
    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    const confirmDialog = await screen.findByRole('dialog');
    fireEvent.click(within(confirmDialog).getByRole('button', { name: /save and apply/i }));
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].kioskMode).toBe(false);
    expect(puts[0].policies).toEqual({});
    await settled();
  });
});

describe('Configuration editor: password policy and Private DNS', () => {
  it('blocks saving when passcode complexity conflicts with Device lock screen blocked, then saves once resolved', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'Locked', kioskMode: false, policies: { keyguard: false }, extensions: {} },
    });

    await openTab('Security');
    const securityHeading = await screen.findByRole('heading', { name: 'Security and restrictions', level: 2 });
    await settled();
    const securityCard = within(securityHeading.closest('section')!);
    const complexityGroup = securityCard.getByRole('radiogroup', { name: 'Passcode complexity' });
    const timeoutInput = securityCard.getByRole<HTMLInputElement>('textbox', { name: 'Auto-lock timeout (seconds)' });

    // Choosing High while keyguard is false surfaces the conflict callout and blocks save.
    fireEvent.click(within(complexityGroup).getByRole('radio', { name: 'High' }));
    expect(securityCard.getByText(/cannot be required while Device lock screen is blocked/i)).toBeTruthy();
    expect(navEntry('Security').textContent).toContain('Check security');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    // Invalid timeout (< 15s) also blocks save after resolving the keyguard conflict.
    fireEvent.click(within(securityCard.getByRole('radiogroup', { name: 'Device lock screen' })).getByRole('radio', { name: 'Not managed' }));
    fireEvent.change(timeoutInput, { target: { value: '10' } });
    expect(securityCard.getByRole('alert').textContent).toMatch(/between 15 and 86,400/i);
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    // Valid timeout resolves error and saves canonical policies.passwordPolicy.
    fireEvent.change(timeoutInput, { target: { value: '300' } });
    expect(navEntry('Security').textContent).toContain('2 changed');
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({
      passwordPolicy: { complexity: 'high', maxTimeToLockSec: 300 },
    });
    await settled();
  });

  it('validates Private DNS hostname, canonicalizes to lowercase, and persists lock', async () => {
    const { puts } = openEditor({
      config: { id: 7, name: 'DNS Fleet', kioskMode: false, extensions: {} },
    });

    await openTab('Network');
    const networkHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const networkCard = within(networkHeading.closest('section')!);
    expect(networkCard.getByText('Android 10+')).toBeTruthy();

    const modeGroup = networkCard.getByRole('radiogroup', { name: 'Private DNS' });
    fireEvent.click(within(modeGroup).getByRole('radio', { name: 'Custom hostname' }));

    // Empty hostname blocks save and flags Network nav.
    expect(navEntry('Network').textContent).toContain('Check network');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    // IP literal is rejected.
    const hostInput = networkCard.getByRole<HTMLInputElement>('textbox', { name: 'DNS-over-TLS hostname' });
    fireEvent.change(hostInput, { target: { value: '1.1.1.1' } });
    expect(networkCard.getByRole('alert').textContent).toMatch(/valid DNS hostname/i);
    fireEvent.click(saveBtn);
    expect(puts).toHaveLength(0);

    // Uppercase valid FQDN + lock toggle saves canonical lowercase JSON.
    fireEvent.change(hostInput, { target: { value: 'DNS.Quad9.NET' } });
    fireEvent.click(networkCard.getByRole('switch', { name: 'Lock Private DNS settings' }));
    expect(navEntry('Network').textContent).toContain('1 changed');

    fireEvent.click(saveBtn);
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].policies).toEqual({
      privateDns: { mode: 'hostname', host: 'dns.quad9.net', lock: true },
    });
    await settled();
  });
});

describe('Configuration editor: T8 legacy field hygiene', () => {
  it('hides unread disableLocation and lockSafeSettings rows while preserving stored false values on PUT', async () => {
    const { puts } = openEditor({
      config: {
        id: 7,
        name: 'Warehouse',
        kioskMode: false,
        disableLocation: false,
        lockSafeSettings: false,
        extensions: {},
      },
    });

    await openTab('Legacy');
    const hwHeading = await screen.findByRole('heading', { name: /Legacy launcher settings/, level: 2 });
    await settled();
    const hwCard = within(hwHeading.closest('section')!);
    expect(
      hwCard.getByText(
        'Only the legacy launcher reads these, and only with LEGACY_DEVICE_API=1, on a configuration no MDMesh agent uses or enrolls into.',
      ),
    ).toBeTruthy();

    // Expand legacy launcher settings and verify neither unread column appears.
    fireEvent.click(hwCard.getByRole('button', { name: 'Show settings' }));
    expect(hwCard.queryByText('Block location permission')).toBeNull();
    expect(hwCard.queryByText('Lock safe settings')).toBeNull();

    // Relabeled legacy rows and shipped replacement links render inside the legacy card.
    expect(hwCard.getByText('Legacy permission mode')).toBeTruthy();
    expect(hwCard.getByText('Legacy system update mode')).toBeTruthy();
    expect(hwCard.getByRole('link', { name: 'Main app' }).getAttribute('href')).toBe('#apps');
    expect(hwCard.getAllByRole('link', { name: 'OS system updates' }).every((el) => el.getAttribute('href') === '#updates')).toBe(true);
    expect(hwCard.getByRole('link', { name: 'Passcode policy' }).getAttribute('href')).toBe('#security');
    expect(hwCard.getAllByRole('link', { name: 'Kiosk title' }).every((el) => el.getAttribute('href') === '#kiosk')).toBe(true);
    expect(hwCard.getByRole('link', { name: 'Mobile network settings' }).getAttribute('href')).toBe('#network');

    // Make an unrelated edit and save: stored false values on unread fields must round-trip unchanged.
    await openTab('Identity');
    fireEvent.change(screen.getByLabelText('Description'), { target: { value: 'Updated note' } });
    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].disableLocation).toBe(false);
    expect(puts[0].lockSafeSettings).toBe(false);
    await settled();
  });

  it('shows Image address (backgroundImageUrl) in Kiosk appearance next to Background image, not in Legacy', async () => {
    const { puts } = openEditor({
      config: {
        id: 7,
        name: 'Retail Kiosk',
        kioskMode: true,
        password: '482139',
        backgroundImageUrl: 'https://mdm.example/files/lobby.png',
        extensions: {},
      },
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskCard = within(kioskHeading.closest('section')!);
    const imageAddr = kioskCard.getByRole<HTMLInputElement>('textbox', { name: 'Image address' });
    expect(imageAddr.value).toBe('https://mdm.example/files/lobby.png');
    expect(
      kioskCard.getByText(
        'Legacy launcher wallpaper address. Changing it removes the kiosk background image; upload or choose an image above to replace it.',
      ),
    ).toBeTruthy();

    // Ensure backgroundImageUrl is no longer under Legacy launcher settings.
    await openTab('Legacy');
    const hwCard = within(screen.getByRole('heading', { name: /Legacy launcher settings/, level: 2 }).closest('section')!);
    fireEvent.click(hwCard.getByRole('button', { name: 'Show settings' }));
    expect(hwCard.queryByRole('textbox', { name: /Background image URL|Image address/ })).toBeNull();

    // Editing Image address on a kiosk config with devices marks Kiosk dirty and triggers KioskConfirmModal.
    await openTab('Kiosk');
    fireEvent.change(imageAddr, { target: { value: 'https://mdm.example/files/new-bg.png' } });
    expect(navEntry('Kiosk').textContent).toContain('1 changed');

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    const confirmDialog = await screen.findByRole('dialog');
    fireEvent.click(within(confirmDialog).getByRole('button', { name: /Save and apply/ }));

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].backgroundImageUrl).toBe('https://mdm.example/files/new-bg.png');
    await settled();
  });

  it('clicks replacedBy links to focus the target control and expands folded Kiosk settings when needed', async () => {
    openEditor({
      config: {
        id: 7,
        name: 'Warehouse',
        kioskMode: false,
        extensions: {},
      },
    });

    await openTab('Legacy');
    const hwHeading = await screen.findByRole('heading', { name: /Legacy launcher settings/, level: 2 });
    await settled();
    const hwCard = within(hwHeading.closest('section')!);
    fireEvent.click(hwCard.getByRole('button', { name: 'Show settings' }));

    // Clicking a non-kiosk field link switches to the Network tab and focuses the active control in that field row.
    fireEvent.click(hwCard.getByRole('link', { name: 'Mobile network settings' }));
    expect(navEntry('Network').getAttribute('aria-selected')).toBe('true');
    const mobileGroup = screen.getByRole('radiogroup', { name: 'Mobile network settings' });
    expect(mobileGroup.contains(document.activeElement)).toBe(true);

    // Kiosk is folded when kioskMode is off; clicking a Kiosk replacedBy link switches to Kiosk, expands it, and moves focus there.
    await openTab('Legacy');
    fireEvent.click(hwCard.getAllByRole('link', { name: 'Kiosk title' })[0]);

    await waitFor(() => {
      expect(navEntry('Kiosk').getAttribute('aria-selected')).toBe('true');
      expect(screen.getByRole('button', { name: 'Hide them' }).getAttribute('aria-expanded')).toBe('true');
      const kioskCard = screen.getByRole('heading', { name: 'Kiosk', level: 2 }).closest('section')!;
      const kioskTitleRow = within(kioskCard).getByText('Kiosk title').closest('.v2-fieldrow');
      expect(kioskTitleRow).toBeTruthy();
      expect(document.activeElement).toBe(kioskTitleRow);
    });
    await settled();
  });

  it('handles Image address edits and Remove on a config with a managed kiosk image without double-counting', async () => {
    const managed = {
      id: 7,
      name: 'Retail Kiosk',
      kioskMode: true,
      password: '482139',
      backgroundImageFileId: 42,
      backgroundImageSha256: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
      backgroundImageUrl: 'https://mdm.example/files/managed-42.png',
      extensions: {},
    };
    const bgInfo = {
      fileId: 42,
      url: 'https://mdm.example/files/managed-42.png',
      sha256: managed.backgroundImageSha256,
      sizeBytes: 12345,
      width: 1920,
      height: 1080,
      contentType: 'image/png',
      uploadedAt: 1700000000000,
    };
    const { puts } = openEditor({
      config: managed,
      backgroundImageInfo: bgInfo,
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskCard = within(kioskHeading.closest('section')!);
    const imageAddr = kioskCard.getByRole<HTMLInputElement>('textbox', { name: 'Image address' });

    // Removing the managed image via Background image counts as 1 change (not 2) and lists only Background image.
    fireEvent.click(kioskCard.getByRole('button', { name: 'Remove' }));
    expect(navEntry('Kiosk').textContent).toContain('1 changed');
    let saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    let confirmDialog = await screen.findByRole('dialog');
    expect(confirmDialog.textContent).toContain('Background image');
    expect(confirmDialog.textContent).not.toContain('Image address');
    fireEvent.click(within(confirmDialog).getByRole('button', { name: 'Keep editing' }));
    fireEvent.click(within(saveBar()!).getByRole('button', { name: 'Discard' }));

    // Editing Image address clears stale managed image metadata and counts as 1 change (not 2).
    fireEvent.change(imageAddr, { target: { value: 'https://legacy.example/wall.png' } });
    expect(navEntry('Kiosk').textContent).toContain('1 changed');
    expect(kioskCard.getByText(/Legacy wallpaper URL/)).toBeTruthy();

    // Typing a new legacy URL and saving sends null fileId/sha256 and no remove action, listing only Image address.
    saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    fireEvent.click(saveBtn);
    confirmDialog = await screen.findByRole('dialog');
    expect(confirmDialog.textContent).toContain('Image address');
    expect(confirmDialog.textContent).not.toContain('Background image');
    fireEvent.click(within(confirmDialog).getByRole('button', { name: /Save and apply/ }));

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].backgroundImageUrl).toBe('https://legacy.example/wall.png');
    expect(puts[0].backgroundImageFileId).toBeNull();
    expect(puts[0].backgroundImageSha256).toBeNull();
    expect(puts[0].backgroundImageAction).toBeUndefined();
    await settled();
  });

  it('clears Image address on a managed image config by sending backgroundImageAction=remove', async () => {
    const managed = {
      id: 7,
      name: 'Retail Kiosk',
      kioskMode: true,
      password: '482139',
      backgroundImageFileId: 42,
      backgroundImageSha256: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
      backgroundImageUrl: 'https://mdm.example/files/managed-42.png',
      extensions: {},
    };
    const { puts } = openEditor({
      config: managed,
      backgroundImageInfo: {
        fileId: 42,
        url: 'https://mdm.example/files/managed-42.png',
        sha256: managed.backgroundImageSha256,
        sizeBytes: 12345,
        width: 1920,
        height: 1080,
        contentType: 'image/png',
        uploadedAt: 1700000000000,
      },
    });

    await openTab('Kiosk');
    const kioskHeading = await screen.findByRole('heading', { name: 'Kiosk', level: 2 });
    await settled();
    const kioskCard = within(kioskHeading.closest('section')!);
    fireEvent.change(kioskCard.getByRole('textbox', { name: 'Image address' }), { target: { value: '' } });

    const saveBtn = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);
    const confirmDialog = await screen.findByRole('dialog');
    fireEvent.click(within(confirmDialog).getByRole('button', { name: /Save and apply/ }));

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].backgroundImageAction).toBe('remove');
    expect(puts[0].backgroundImageFileId).toBeNull();
    expect(puts[0].backgroundImageSha256).toBeNull();
    await settled();
  });
});

describe('Configuration editor: horizontal section tabs and policy filters', () => {
  it('opens directly to a #hash section, links tab to tabpanel, supports arrow keys, and resets when hash clears', async () => {
    const prevHref = window.location.href;
    window.history.replaceState(null, '', '/configurations/7#network');
    try {
      openEditor({
        config: { id: 7, name: 'Warehouse', kioskMode: false, wifi: false, extensions: {} },
        path: '/configurations/7#network',
      });

      const networkHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
      await settled();
      const networkTab = navEntry('Network');
      const networkPanel = networkHeading.closest('[role="tabpanel"]');
      expect(networkTab.getAttribute('aria-selected')).toBe('true');
      expect(networkPanel).not.toBeNull();
      expect(networkTab.getAttribute('aria-controls')).toBe(networkPanel?.id);
      expect(networkPanel?.getAttribute('aria-labelledby')).toBe(networkTab.id);
      expect(networkPanel?.hasAttribute('hidden')).toBe(false);
      expect(document.getElementById('identity')?.closest('.v2-cfged-panel')?.hasAttribute('hidden')).toBe(true);
      expect(document.getElementById('security')?.closest('.v2-cfged-panel')?.hasAttribute('hidden')).toBe(true);

      // Arrow keys switch tabs and move roving focus.
      networkTab.focus();
      fireEvent.keyDown(networkTab, { key: 'ArrowRight' });
      expect(navEntry('Security').getAttribute('aria-selected')).toBe('true');
      expect(document.activeElement).toBe(navEntry('Security'));
      fireEvent.keyDown(navEntry('Security'), { key: 'Home' });
      expect(navEntry('Identity').getAttribute('aria-selected')).toBe('true');
      expect(document.activeElement).toBe(navEntry('Identity'));
      fireEvent.keyDown(navEntry('Identity'), { key: 'End' });
      expect(navEntry('Legacy').getAttribute('aria-selected')).toBe('true');
      expect(document.activeElement).toBe(navEntry('Legacy'));

      // Clearing the URL fragment via hashchange returns to Identity.
      window.history.replaceState(null, '', '/configurations/7');
      fireEvent(window, new HashChangeEvent('hashchange'));
      await waitFor(() => expect(navEntry('Identity').getAttribute('aria-selected')).toBe('true'));
      expect(document.getElementById('identity')?.closest('.v2-cfged-panel')?.hasAttribute('hidden')).toBe(false);
    } finally {
      window.history.replaceState(null, '', prevHref);
    }
  });

  it('filters Network and Security down to configured policies and offers Show all when empty', async () => {
    openEditor({
      config: { id: 7, name: 'Warehouse', kioskMode: false, wifi: false, camera: false, extensions: {} },
      path: '/configurations/7#network',
    });

    const networkHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const networkCard = within(networkHeading.closest('section')!);
    const filter = networkCard.getByRole('radiogroup', { name: 'Filter network policies' });

    // Only Wi-Fi is configured on Network; switching to Configured hides unmanaged rows like Bluetooth.
    expect(networkCard.getByRole('radiogroup', { name: 'Bluetooth' })).toBeTruthy();
    fireEvent.click(within(filter).getByRole('radio', { name: /Configured/ }));
    expect(networkCard.getByRole('radiogroup', { name: 'Wi-Fi settings' })).toBeTruthy();
    expect(networkCard.queryByRole('radiogroup', { name: 'Bluetooth' })).toBeNull();

    // Switching to Security shows grouped sections and filters down to Camera.
    await openTab('Security');
    const securityCard = within(screen.getByRole('heading', { name: 'Security and restrictions', level: 2 }).closest('section')!);
    expect(securityCard.getByRole('heading', { name: 'Hardware and USB', level: 3 })).toBeTruthy();
    expect(securityCard.getByRole('heading', { name: 'App installs and accounts', level: 3 })).toBeTruthy();
    expect(securityCard.getByRole('heading', { name: 'Device locks', level: 3 })).toBeTruthy();

    const secFilter = securityCard.getByRole('radiogroup', { name: 'Filter security policies' });
    fireEvent.click(within(secFilter).getByRole('radio', { name: /Configured/ }));
    expect(securityCard.getByRole('radiogroup', { name: 'Camera' })).toBeTruthy();
    expect(securityCard.queryByRole('radiogroup', { name: 'Accounts' })).toBeNull();
  });

  it('shows a clean empty filter state with Show all when no policies are configured', async () => {
    openEditor({
      config: { id: 7, name: 'Clean', kioskMode: false, extensions: {} },
      path: '/configurations/7#network',
    });

    const networkHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const networkCard = within(networkHeading.closest('section')!);
    const filter = networkCard.getByRole('radiogroup', { name: 'Filter network policies' });
    fireEvent.click(within(filter).getByRole('radio', { name: /Configured/ }));
    expect(networkCard.getByText(/No network policies are set yet/)).toBeTruthy();
    fireEvent.click(networkCard.getByRole('button', { name: 'Show all' }));
    expect(networkCard.getByRole('radiogroup', { name: 'Wi-Fi settings' })).toBeTruthy();
  });
});
