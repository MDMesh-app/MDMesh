// Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
// The configuration for new devices: set on Settings → Enrollment (offering what this browser used to pre-select
// on Enroll), and named by Enroll's first option. Through the real routes, against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { AppRoutes } from '../../App';
import type { AuthUser } from '../../api/auth';
import type { NewDevicesSetting } from '../../api/configurations';
import { renderInConsole, ROLES, settled, stubApi } from '../../test/console';
import { chooseOption, selectValue } from '../../test/select';

const LOAD = { timeout: 10_000 };
const CONFIGS = [
  { id: 7, name: 'Warehouse' },
  { id: 8, name: 'Lobby' },
];
const OLD_PICK = 'mdmesh-default-config';

/** Live codes made with the server default: clearing it without stopping them is refused. */
let liveCodes = 0;
/** A configuration deleted since the list was read: choosing it is refused. */
let gone: number | null = null;
/** While set, a PUT waits for it: a choice still saving. */
let saving: Promise<void> | undefined;

afterEach(() => {
  localStorage.removeItem(OLD_PICK);
  liveCodes = 0;
  gone = null;
  saving = undefined;
});

/** The server's configuration for new devices starts as `setting`; a PUT changes it. `held` holds its reads. */
function open(path: string, setting: Partial<NewDevicesSetting> | null, user: AuthUser = ROLES.admin, held?: Promise<void>) {
  let now = setting && { available: true, configurationId: null, name: null, ...setting };
  const fetch = stubApi((url, init) => {
    const p = new URL(url, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/settings/newDevices' && init?.method === 'PUT') {
      const id = (JSON.parse(String(init.body)) as { configurationId: number | null }).configurationId;
      now = { available: true, configurationId: id, name: CONFIGS.find((c) => c.id === id)?.name ?? null };
      return null;
    }
    if (p === '/settings/newDevices') return now;
    if (p === '/configurations/list' || p === '/configurations/search') return CONFIGS;
    if (p === '/agent/v1/token' && init?.method === 'POST') return { token: 'tok', expiresAt: Date.now() + 3600_000 };
    return null;
  });
  const base = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) => {
    if (String(input).includes('/settings/newDevices')) await held;
    if (init?.method === 'PUT') await saving;
    const put = init?.method === 'PUT' && (JSON.parse(String(init.body)) as { configurationId: number | null; stopCodes?: boolean });
    if (put && put.configurationId != null && put.configurationId === gone) {
      return new Response(JSON.stringify({ status: 'ERROR', message: 'error.configuration.not.found', data: null }));
    }
    if (put && put.configurationId == null && !put.stopCodes && liveCodes > 0) {
      return new Response(JSON.stringify({ status: 'ERROR', message: 'error.enrollment.default.codes', data: liveCodes }));
    }
    return base(input, init);
  });
  renderInConsole(<AppRoutes />, { path, user });
  return fetch;
}

const puts = (fetch: ReturnType<typeof stubApi>) =>
  fetch.mock.calls.filter(([, init]) => init?.method === 'PUT').map(([, init]) => JSON.parse(String(init?.body)));
const select = () => screen.findByRole('combobox', { name: 'Configuration for new devices' }, LOAD);

describe('Settings: the configuration for new devices', () => {
  it('shows the server’s, and someone with Settings access changes it there', async () => {
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    expect(box.getAttribute('aria-describedby')).toBe('v2-settings-new-devices-help');
    expect(screen.getByText(/Codes made with the server default on Enroll, including ones already shared/)).toBeTruthy();
    chooseOption(box, 'None (codes must name a configuration)');
    await waitFor(() => expect(puts(fetch)).toEqual([{ configurationId: null }]));
    await waitFor(() => expect(selectValue(box)).toBe(''));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await settled();
  });

  it('cleared while live codes use it, it asks first, then clears it and stops them', async () => {
    liveCodes = 2;
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    chooseOption(box, 'None (codes must name a configuration)');
    const ask = await screen.findByRole('alertdialog', { name: 'Clear the configuration for new devices?' });
    expect(within(ask).getByText('2 live codes use the server default and will stop working.')).toBeTruthy();
    expect(selectValue(box)).toBe('7');
    fireEvent.click(within(ask).getByRole('button', { name: 'Clear and stop these codes' }));
    await waitFor(() => expect(selectValue(box)).toBe(''));
    expect(puts(fetch)).toEqual([{ configurationId: null }, { configurationId: null, stopCodes: true }]);
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await settled();
  });

  it('Cancel on that question changes nothing', async () => {
    liveCodes = 1;
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    chooseOption(box, 'None (codes must name a configuration)');
    const ask = await screen.findByRole('alertdialog');
    expect(within(ask).getByText('1 live code uses the server default and will stop working.')).toBeTruthy();
    fireEvent.click(within(ask).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(selectValue(box)).toBe('7');
    expect(puts(fetch)).toEqual([{ configurationId: null }]);
    await settled();
  });

  it('says in words when the configuration chosen was deleted meanwhile', async () => {
    gone = 8;
    open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    chooseOption(box, 'Lobby');
    expect(
      await screen.findByText(
        'The server has no such configuration, or your account can’t use it. It may have been deleted. Reload the page.',
        undefined,
        LOAD,
      ),
    ).toBeTruthy();
    expect(screen.queryByText('error.configuration.not.found')).toBeNull();
    expect(selectValue(box)).toBe('7');
    await settled();
  });

  it('gives focus back to the choice when that question closes, cleared or not', async () => {
    liveCodes = 1;
    open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    for (const answer of ['Cancel', 'Clear and stop these codes']) {
      box.focus();
      chooseOption(box, 'None (codes must name a configuration)');
      const ask = await screen.findByRole('alertdialog');
      fireEvent.click(within(ask).getByRole('button', { name: answer }));
      await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
      await waitFor(() => expect(document.activeElement).toBe(box));
    }
    await waitFor(() => expect(selectValue(box)).toBe(''));
    await settled();
  });

  it('keeps focus on the choice while it saves, and ignores another one then', async () => {
    let release!: () => void;
    saving = new Promise<void>((r) => (release = r));
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    box.focus();
    chooseOption(box, 'None (codes must name a configuration)');
    await waitFor(() => expect(box.getAttribute('aria-busy')).toBe('true'));
    expect(document.activeElement).toBe(box);
    chooseOption(box, 'Lobby');
    release();
    await waitFor(() => expect(selectValue(box)).toBe(''));
    expect(box.getAttribute('aria-busy')).toBeNull();
    expect(puts(fetch)).toEqual([{ configurationId: null }]);
    await settled();
  });

  it('is read-only for someone who enrolls devices without Settings access', async () => {
    open('/settings', { configurationId: 7, name: 'Warehouse' }, ROLES.user);
    const box = await select();
    await waitFor(() => expect(selectValue(box)).toBe('7'));
    expect(box).toHaveProperty('disabled', true);
    await settled();
  });

  it('shows no choice while it loads', async () => {
    let release!: () => void;
    open('/settings', { configurationId: 7, name: 'Warehouse' }, ROLES.admin, new Promise<void>((r) => (release = r)));
    expect(await screen.findByText(/Codes made with the server default/, undefined, LOAD)).toBeTruthy();
    expect(screen.queryByRole('combobox', { name: 'Configuration for new devices' })).toBeNull();
    release();
    await waitFor(() => expect(selectValue(screen.getByRole('combobox', { name: 'Configuration for new devices' }))).toBe('7'));
    await settled();
  });

  it('shows no choice when it couldn’t load it', async () => {
    open('/settings', null);
    expect(await screen.findByText('Couldn’t load it.', { exact: false }, LOAD)).toBeTruthy();
    expect(screen.queryByRole('combobox', { name: 'Configuration for new devices' })).toBeNull();
    await settled();
  });

  it('says an install with several customers has none', async () => {
    open('/settings', { available: false });
    expect(await screen.findByText(/An install with several customers has none/, undefined, LOAD)).toBeTruthy();
    expect(screen.queryByRole('combobox', { name: 'Configuration for new devices' })).toBeNull();
    await settled();
  });

  it('offers what this browser used to pre-select on Enroll, and forgets it once used', async () => {
    localStorage.setItem(OLD_PICK, '8');
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const nudge = await screen.findByText(/This browser used to pre-select Lobby on Enroll/, undefined, LOAD);
    fireEvent.click(within(nudge.parentElement!).getByRole('button', { name: 'Use Lobby for new devices' }));
    await waitFor(() => expect(puts(fetch)).toEqual([{ configurationId: 8 }]));
    await waitFor(() => expect(screen.queryByText(/This browser used to pre-select/)).toBeNull());
    expect(localStorage.getItem(OLD_PICK)).toBeNull();
    await settled();
  });

  it('ignores the browser’s old pick while another choice saves', async () => {
    localStorage.setItem(OLD_PICK, '8');
    let release!: () => void;
    saving = new Promise<void>((r) => (release = r));
    const fetch = open('/settings', { configurationId: 7, name: 'Warehouse' });
    const nudge = await screen.findByText(/This browser used to pre-select Lobby on Enroll/, undefined, LOAD);
    const box = await select();
    chooseOption(box, 'None (codes must name a configuration)');
    await waitFor(() => expect(box.getAttribute('aria-busy')).toBe('true'));
    fireEvent.click(within(nudge.parentElement!).getByRole('button', { name: 'Use Lobby for new devices' }));
    release();
    await waitFor(() => expect(selectValue(box)).toBe(''));
    await settled();
    expect(puts(fetch)).toEqual([{ configurationId: null }]);
  });

  it('forgets the browser’s old pick without a word when the server has the same one', async () => {
    localStorage.setItem(OLD_PICK, '7');
    open('/settings', { configurationId: 7, name: 'Warehouse' });
    await select();
    await settled();
    expect(localStorage.getItem(OLD_PICK)).toBeNull();
    expect(screen.queryByText(/This browser used to pre-select/)).toBeNull();
  });
});

describe('Enroll: the first configuration option', () => {
  const box = () => within(screen.getByRole('main')).findByRole('combobox', { name: 'Configuration' }, LOAD);

  it('names the server default', async () => {
    open('/enroll', { configurationId: 7, name: 'Warehouse' });
    const configuration = await box();
    await waitFor(() => expect(configuration.textContent).toMatch(/Server default: Warehouse/), LOAD);
    expect(selectValue(configuration)).toBe('');
    await settled();
  });

  it('says there is none, and starts on a configuration instead', async () => {
    const fetch = open('/enroll', { configurationId: null });
    const configuration = await box();
    await waitFor(() => expect(selectValue(configuration)).toBe('8'), LOAD);
    fireEvent.click(configuration);
    expect(screen.getByRole('option', { name: 'No server default' }).getAttribute('aria-disabled')).toBe('true');
    const mint = fetch.mock.calls.find(([url, init]) => String(url).endsWith('/agent/v1/token') && init?.method === 'POST');
    expect(JSON.parse(String(mint?.[1]?.body))).toMatchObject({ configurationId: 8 });
    fireEvent.keyDown(document.activeElement!, { key: 'Escape' });
    await settled();
  });
});
