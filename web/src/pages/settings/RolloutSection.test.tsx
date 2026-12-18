// Settings → Agent rollout against a stubbed API: Finish instead of a promote that would reach nobody, and the
// "current on every device" note checked again while no rollout runs.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../App';
import { ROLES, renderInConsole, settled, stubApi } from '../../test/console';
import { SUMMARY_POLL_MS } from './RolloutSection';

const NOW = Date.now();
const counts = (c: Partial<Record<'total' | 'updated' | 'pending' | 'outstanding' | 'ineligible', number>>) => ({
  total: 0, updated: 0, pending: 0, outstanding: 0, ineligible: 0, ...c,
});
const canary = (others: number | undefined) => ({
  id: 7, targetVersion: '0.5.0', packageName: 'com.mdmesh.agent', apkVersionCode: 50, stage: 'canary',
  createdAt: NOW - 60_000, updatedAt: NOW,
  progress: { stage: 'canary', targetVersion: '0.5.0', canary: counts({ total: 2, updated: 1, outstanding: 1 }), fleet: null, others },
});
const STATUS = {
  current: '0.5.0', latest: '0.5.0', updateAvailable: false, verified: true, channel: 'stable', checkedAt: NOW, error: null,
  apply: null, auto: false, release: { notes: null, url: null, publishedAt: null },
  apk: { version: '0.5.0', versionCode: 50, sha256: 'a'.repeat(64), available: true },
};

/** `refusal`: an error key the server answers the active rollout with. */
function open(routes: (path: string, init?: RequestInit) => unknown, status: object = STATUS, refusal?: string, page = '/settings') {
  const fetch = stubApi((path, init) => routes(new URL(path, 'http://console').pathname.replace('/rest/private', ''), init));
  const rest = fetch.getMockImplementation();
  fetch.mockImplementation(async (input, init) => {
    if (String(input).startsWith('/update/status')) return new Response(JSON.stringify(status));
    if (refusal && String(input).includes('/agent/v1/rollout/active')) {
      return new Response(JSON.stringify({ status: 'ERROR', message: refusal, data: null }));
    }
    return rest!(input, init);
  });
  renderInConsole(<AppRoutes />, { path: page, user: ROLES.admin });
  return fetch;
}

const main = () => within(screen.getByRole('main'));

afterEach(() => {
  vi.useRealTimers();
});

describe('Agent rollout', () => {
  it('offers Finish, not Promote, when every device is in the canary', async () => {
    const fetch = open((p) => (p === '/agent/v1/rollout/active' ? canary(0) : null));
    await main().findByText(/Updating the agent to/);
    await settled();
    expect(main().queryByRole('button', { name: 'Promote to everyone else' })).toBeNull();
    expect(main().queryByRole('button', { name: 'Cancel rollout' })).toBeNull();
    expect(main().getByText(/Every device is in the canary\. The rollout closes once/)).toBeTruthy();

    fireEvent.click(main().getByRole('button', { name: 'Finish rollout' }));
    const dialog = within(await screen.findByRole('alertdialog'));
    fireEvent.click(dialog.getByRole('button', { name: 'Finish rollout' }));
    await waitFor(() =>
      expect(fetch.mock.calls.some(([u, i]) => String(u).endsWith('/rollout/7/cancel') && i?.method === 'POST')).toBe(true),
    );
    await settled();
  });

  it.each([3, undefined])('keeps Promote and Cancel when others is %s', async (others) => {
    open((p) => (p === '/agent/v1/rollout/active' ? canary(others) : null));
    await main().findByText(/Updating the agent to/);
    await settled();
    expect(main().getByRole('button', { name: 'Promote to everyone else' })).toBeTruthy();
    expect(main().getByRole('button', { name: 'Cancel rollout' })).toBeTruthy();
  });

  it('brings the start offer back when a device on an older agent enrolls while Settings is open', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let complete = true;
    open((p) =>
      p === '/agent/v1/rollout/summary'
        ? { targetVersion: '0.5.0', progress: counts({ total: 2, updated: complete ? 2 : 1, outstanding: complete ? 0 : 1 }), complete }
        : null,
    );
    await main().findByText(/is current on every device that can update itself/);

    complete = false; // a device enrolled with agent 0.4.0
    await act(async () => {
      await vi.advanceTimersByTimeAsync(SUMMARY_POLL_MS);
    });
    await main().findByText(/is ready to roll out/);
    expect(main().getByRole('button', { name: 'Roll out agent' })).toBeTruthy();
  });
});

describe('Agent rollout: a refresh the server refuses', () => {
  it.each([
    ['error.permission.denied', 'Managing rollouts needs permission to edit devices and access to every device.'],
    ['error.internal.server', 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.'],
    ['Rollout store unavailable', 'Rollout store unavailable.'],
  ])('says %s in words, the rollout’s own words first', async (key, text) => {
    open(() => null, STATUS, key);
    expect(await main().findByText(`Couldn’t refresh the rollout: ${text}`)).toBeTruthy();
    await settled();
  });
});

describe('Agent rollout: the server first', () => {
  // As the updater reports a 0.5.0 server with 0.5.1 released: it offers 0.5.0's own agent, never 0.5.1's.
  const OLDER = { ...STATUS, latest: '0.5.1', updateAvailable: true,
    apk: { ...STATUS.apk, of: 'running' } };
  const summary = (complete: boolean) => (p: string) =>
    p === '/agent/v1/rollout/summary'
      ? { targetVersion: '0.5.0', progress: counts({ total: 2, updated: complete ? 2 : 1, outstanding: complete ? 0 : 1 }), complete }
      : null;

  it('offers only the running release’s agent, and says to update the server for the newer one', async () => {
    open(summary(false), OLDER);
    const label = await main().findByText(/is ready to roll out/);
    await settled();
    expect(label.textContent).toBe('Agent 0.5.0 is ready to roll out');
    expect(main().getByText(/Agent 0\.5\.1 comes with server 0\.5\.1: update the server first, then roll it out here\./)).toBeTruthy();
  });

  it('with every device on the running release’s agent, says the same', async () => {
    open(summary(true), OLDER);
    const line = await main().findByText(/is current on every device that can update itself/);
    expect(line.textContent).toContain('Agent 0.5.1 comes with server 0.5.1: update the server first');
  });

  it('says nothing about it when the server runs the latest release', async () => {
    open(summary(false));
    await main().findByText(/is ready to roll out/);
    await settled();
    expect(main().queryByText(/update the server first/)).toBeNull();
  });
});

/** The server was rolled back to 0.4.9 under a rollout of agent 0.5.0. */
const ROLLED_BACK = { ...STATUS, current: '0.4.9', apk: { ...STATUS.apk, version: '0.4.9', of: 'running' } };

describe('Agent rollout: a rollout newer than the server', () => {
  it('is marked stalled after the server was rolled back (the updater refuses its agent)', async () => {
    // A rollout of agent 0.5.0 started on a 0.5.0 server, which was then rolled back to 0.4.9.
    open((p) => (p === '/agent/v1/rollout/active' ? canary(3) : null), { ...STATUS, current: '0.4.9', apk: { ...STATUS.apk, version: '0.4.9', of: 'running' } });
    const note = await main().findByText(/This rollout is stalled/);
    await settled();
    expect(note.textContent).toBe(
      'This rollout is stalled: agent 0.5.0 is newer than the server (0.4.9), so the updater won’t give it to devices. Cancel the rollout, or update the server to 0.5.0.',
    );
  });
  it('says Stalled in the section list and on the canary, with Cancel rollout after the reason', async () => {
    open((p) => (p === '/agent/v1/rollout/active' ? canary(3) : null), { ...STATUS, current: '0.4.9', apk: { ...STATUS.apk, version: '0.4.9', of: 'running' } });
    const note = await main().findByText(/This rollout is stalled/);
    await settled();
    const navItem = within(screen.getByRole('navigation', { name: 'Settings sections' })).getByRole('link', { name: /Agent rollout/ });
    expect(navItem.textContent).toBe('Agent rolloutStalled');
    expect(navItem.querySelector('.v2-secnav__meta.is-alert')).toBeTruthy();
    const canaryStep = main().getByText('Canary').closest('li')!;
    expect(canaryStep.querySelector('.v2-rollout__state.is-alert')?.textContent).toBe('Stalled');
    expect(canaryStep.textContent).toMatch(/1 updated · 1 waiting on a newer server/);
    expect(canaryStep.textContent).not.toMatch(/waiting to check in|installing/);
    const cancel = main().getByRole('button', { name: 'Cancel rollout' });
    expect(note.compareDocumentPosition(cancel) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
  it('in the fleet stage, says Stalled on it and names Finish, the button that follows', async () => {
    const fleet = {
      ...canary(3), stage: 'fleet',
      progress: { ...canary(3).progress, stage: 'fleet', canary: counts({ total: 2, updated: 2 }), fleet: counts({ total: 3, updated: 1, pending: 1, outstanding: 1 }) },
    };
    open((p) => (p === '/agent/v1/rollout/active' ? fleet : null), ROLLED_BACK);
    const note = await main().findByText(/This rollout is stalled/);
    await settled();
    expect(note.textContent).toMatch(/Finish the rollout, or update the server to 0\.5\.0\.$/);
    const fleetStep = main().getByText('Everyone else').closest('li')!;
    expect(fleetStep.querySelector('.v2-rollout__state.is-alert')?.textContent).toBe('Stalled');
    expect(fleetStep.textContent).toMatch(/1 updated · 2 waiting on a newer server/);
    expect(fleetStep.textContent).not.toMatch(/installing/);
    // Its bar has no amber "installing" part for the one pending device: done and the track only.
    expect(fleetStep.querySelector('.v2-stack__seg.v2-bar--ok')).toBeTruthy();
    expect(fleetStep.querySelector('.v2-stack__seg.v2-bar--warn')).toBeNull();
    const finish = main().getByRole('button', { name: 'Finish rollout' });
    expect(note.compareDocumentPosition(finish) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(main().queryByRole('button', { name: 'Cancel rollout' })).toBeNull();
  });
  it('says Stalled on the Overview too, instead of the devices installing', async () => {
    const rollout = { ...canary(3), progress: { ...canary(3).progress, canary: counts({ total: 2, updated: 1, pending: 1 }) } };
    open((p) => (p === '/agent/v1/rollout/active' ? rollout : null), ROLLED_BACK, undefined, '/');
    const stat = (await main().findByRole('link', { name: 'Agent 0.5.0 rollout' })).closest('.v2-stat')!;
    await waitFor(() => expect(stat.querySelector('.v2-stat__note.is-alert')?.textContent).toBe('Stalled: newer than the server (0.4.9)'));
    expect(stat.textContent).not.toMatch(/installing|Canary devices first/);
  });
  it('puts Cancel right after Promote, under the stall notice that says why', async () => {
    open((p) => (p === '/agent/v1/rollout/active' ? canary(3) : null), { ...STATUS, current: '0.4.9', apk: { ...STATUS.apk, version: '0.4.9', of: 'running' } });
    const note = await main().findByText(/This rollout is stalled/);
    await settled();
    const promote = main().getByRole('button', { name: 'Promote to everyone else' });
    const cancel = main().getByRole('button', { name: 'Cancel rollout' });
    expect(promote.nextElementSibling).toBe(cancel);
    expect(note.compareDocumentPosition(promote) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
  it('keeps Cancel beside Promote on a narrow phone: the pair never wraps, their labels do', () => {
    // jsdom lays nothing out, so this reads the rule (measured in Chromium at 320, 360 and 390).
    const css = readFileSync(resolve(import.meta.dirname, '../SettingsPage.css'), 'utf8');
    const rule = (sel: string) => css.slice(css.indexOf(`${sel} {`), css.indexOf('}', css.indexOf(`${sel} {`)));
    expect(rule('.v2 .v2-settings-promote__actions')).not.toMatch(/flex-wrap:\s*wrap/);
    const buttons = rule('.v2 .v2-settings-promote__actions > .v2-btn');
    expect(buttons).toMatch(/white-space:\s*normal/);
    expect(buttons).toMatch(/min-width:\s*0/);
    expect(buttons).toMatch(/height:\s*auto/);
    expect(buttons).toMatch(/text-wrap:\s*balance/);
    expect(rule('.v2 .v2-settings-promote__actions > .v2-btn + .v2-btn')).toMatch(/flex-shrink:\s*0/);
  });
  it('is not marked on a server that runs the rollout’s release', async () => {
    const fetch = open((p) => (p === '/agent/v1/rollout/active' ? canary(3) : null));
    await main().findByText(/Updating the agent to/);
    // Only once the updater's status has loaded (the stall needs it) does its absence mean anything.
    await settled();
    expect(fetch.mock.calls.some(([u]) => String(u).startsWith('/update/status'))).toBe(true);
    expect(main().queryByText(/This rollout is stalled/)).toBeNull();
    const navItem = within(screen.getByRole('navigation', { name: 'Settings sections' })).getByRole('link', { name: /Agent rollout/ });
    expect(navItem.textContent).toBe('Agent rolloutRunning');
    expect(main().getByText('Canary').closest('li')!.querySelector('.v2-rollout__state')?.textContent).toBe('In progress');
  });
});
