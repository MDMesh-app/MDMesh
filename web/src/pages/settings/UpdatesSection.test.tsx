// Settings' release notes come from the release feed at runtime, so only https links render as links (as the
// release URL next to them): http, paths in the console and anything else show as their label.
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../../App';
import type { UpdateStatus } from '../../api/updates';
import { ROLES, renderInConsole, settled, stubApi } from '../../test/console';
import { UpdatesSection } from './UpdatesSection';
import { rollbackStatus } from '../../test/rollbackStatus';

const links = (n: string) =>
  `[${n}a](https://x.example/${n}) [${n}b](http://x.example/${n}) [${n}c](/settings) [${n}d](javascript:alert(1))`;

const NOTES = [
  'v0.3.8',
  '',
  `Headline ${links('h')}.`,
  '',
  `More ${links('p')}.`,
  '',
  'Fixes',
  `- Item ${links('i')}.`,
  `  - Nested ${links('n')}.`,
].join('\n');

const STATUS = {
  current: '0.3.7', latest: '0.3.8', updateAvailable: true, verified: true, channel: 'stable', checkedAt: Date.now(),
  error: null, apply: null, auto: false, apk: null,
  release: { notes: NOTES, url: 'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.3.8', publishedAt: null },
} as unknown as UpdateStatus;

describe('Settings release notes: links from the feed', () => {
  it('render only https links as links, in the headline, a paragraph, an item and a nested item', async () => {
    stubApi();
    const sup = { status: STATUS, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
    const notes = within((await screen.findByText(/^Headline/)).closest('.v2-relnotes') as HTMLElement);
    for (const at of ['h', 'p', 'i', 'n']) {
      expect(notes.getByRole('link', { name: `${at}a` }).getAttribute('href')).toBe(`https://x.example/${at}`);
      for (const other of ['b', 'c']) {
        expect(notes.queryByRole('link', { name: `${at}${other}` })).toBeNull();
        expect(notes.getByText(`${at}${other}`)).toBeTruthy();
      }
      // A javascript: address is never a link (the parser leaves it as the text it was written as).
      expect(notes.queryByRole('link', { name: new RegExp(`${at}d`) })).toBeNull();
    }
    const box = (await screen.findByText(/^Headline/)).closest('.v2-relnotes') as HTMLElement;
    expect([...box.querySelectorAll('a')].map((a) => a.getAttribute('href'))).toEqual(
      ['h', 'p', 'i', 'n'].map((at) => `https://x.example/${at}`),
    );
  });
});

describe('Settings → Updates: missing security fixes', () => {
  const render = async (over: Partial<UpdateStatus>) => {
    stubApi();
    const status = { ...STATUS, current: '0.3.6', ...over } as UpdateStatus;
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
  };

  it('names the skipped release, links its page, and keeps the update below', async () => {
    await render({ missedSecurity: ['0.3.7'] });
    const notice = await screen.findByRole('region', { name: 'Missing security fixes' });
    expect(notice.textContent).toContain(
      '0.3.7 fixed security issues this server doesn’t have yet. It runs 0.3.6, and updating to 0.3.8 includes those fixes.',
    );
    expect(within(notice).getByRole('link', { name: 'What 0.3.7 fixed ↗' }).getAttribute('href')).toBe(
      'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.3.7',
    );
    expect(notice.classList.contains('v2-notice--warn')).toBe(true);
    // Above the ready release, whose Update button is still there.
    const ready = screen.getByText(/is ready/).closest('.v2-settings-upd') as HTMLElement;
    expect(notice.compareDocumentPosition(ready) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Update server and console' })).toBeTruthy();
  });

  it('names several and links the releases list', async () => {
    await render({ current: '0.3.5', missedSecurity: ['0.3.6', '0.3.7'] });
    const notice = await screen.findByRole('region', { name: 'Missing security fixes' });
    expect(notice.textContent).toContain('0.3.6 and 0.3.7 fixed security issues');
    expect(within(notice).getByRole('link', { name: 'Release notes ↗' }).getAttribute('href')).toBe(
      'https://github.com/MDMesh-app/MDMesh/releases',
    );
  });

  it('is absent when nothing is skipped or the supervisor predates the field', async () => {
    await render({ missedSecurity: [] });
    await screen.findByText(/is ready/);
    expect(screen.queryByRole('region', { name: 'Missing security fixes' })).toBeNull();
  });
});

describe('Settings → Updates: a release this updater cannot install', () => {
  const REASON =
    'the signed release 0.3.8 has no images for this host (linux/arm64), only for linux/amd64, so it cannot be applied';
  const render = async (over: Partial<UpdateStatus>, base: UpdateStatus = STATUS) => {
    stubApi();
    const status = { ...base, ...over } as UpdateStatus;
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
  };

  it('says so once, with the next step; no Update button and no "latest release" line', async () => {
    await render({ updateAvailable: false, blocked: REASON, blockedCode: 'platform' });
    const text = (await screen.findByText(/can’t be installed on this server/)).textContent;
    expect(text).toMatch(/^MDMesh 0\.3\.8 can’t be installed on this server\. Its images don’t include this server’s platform\./);
    expect(text).toMatch(/native install/);
    expect(screen.queryByRole('button', { name: 'Update server and console' })).toBeNull();
    expect(screen.queryByText(/is the latest release/)).toBeNull();
    expect(screen.queryByText(/is ready/)).toBeNull();
  });

  it('is quiet (info) unless it leaves security fixes missing (warn), as in the sidebar and on the Overview', async () => {
    await render({ updateAvailable: false, blocked: REASON, blockedCode: 'platform', missedSecurity: [] });
    const quiet = (await screen.findByText(/can’t be installed on this server/)).closest('.v2-callout') as HTMLElement;
    expect(quiet.classList.contains('v2-callout--info')).toBe(true);
  });

  it('is amber when it leaves security fixes missing', async () => {
    await render({ updateAvailable: false, blocked: REASON, blockedCode: 'owner', missedSecurity: ['0.3.8'], current: '0.3.6' });
    const loud = (await screen.findByText(/can’t be installed on this server/)).closest('.v2-callout') as HTMLElement;
    expect(loud.classList.contains('v2-callout--warn')).toBe(true);
  });

  it('keeps the missing-security notice, saying the release can’t be installed here', async () => {
    await render({ updateAvailable: false, blocked: REASON, blockedCode: 'owner', missedSecurity: ['0.3.8'], current: '0.3.6' });
    const notice = await screen.findByRole('region', { name: 'Missing security fixes' });
    expect(notice.textContent).toContain('0.3.8 fixed security issues this server doesn’t have yet. It runs 0.3.6, and can’t install 0.3.8 itself (below).');
    expect(screen.getByText(/Set GITHUB_REPO or IMAGE_OWNER/)).toBeTruthy();
  });

  it('is absent when the supervisor predates the field (no blocked key at all)', async () => {
    const { blocked: _b, blockedCode: _c, ...older } = { ...STATUS, updateAvailable: false, latest: '0.3.7' } as UpdateStatus;
    expect('blocked' in older).toBe(false);
    await render({}, older as UpdateStatus);
    await screen.findByText(/is the latest release/);
    expect(screen.queryByText(/can’t be installed/)).toBeNull();
  });
});

describe('Settings → Updates: an unverified newer release', () => {
  it('is not also called "the latest release"', async () => {
    stubApi();
    const status = { ...STATUS, updateAvailable: false, verified: false } as UpdateStatus;
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
    await screen.findByText(/its signature couldn’t be verified/);
    expect(screen.queryByText(/is the latest release/)).toBeNull();
  });
});

describe('Settings → Updates: the new release’s agent', () => {
  it('names the new release’s agent, not the one the updater offers now (the running release’s)', async () => {
    stubApi();
    // The updater offers 0.3.7's agent (the server runs 0.3.7); 0.3.8 is ready.
    const status = { ...STATUS, apk: { version: '0.3.7', versionCode: 307, sha256: 'a', available: true, of: 'running' } } as UpdateStatus;
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
    const line = await screen.findByText(/The release carries agent/);
    expect(line.textContent).toBe('The release carries agent 0.3.8. Once the server runs it, roll it out to devices.');
  });
});

describe('Settings → Updates: the new release’s agent when the updater already offers it', () => {
  it('says nothing about waiting for the server (Agent rollout offers it now)', async () => {
    stubApi();
    // The running release is unknown, so the updater offers the latest release's agent (0.3.8) now.
    const status = { ...STATUS, apk: { version: '0.3.8', versionCode: 308, sha256: 'a', available: true, of: 'latest' } } as UpdateStatus;
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
    await screen.findByText(/is ready/);
    expect(screen.queryByText(/The release carries agent/)).toBeNull();
  });
});

const render = async (over: Partial<UpdateStatus>) => {
  stubApi();
  const status = { ...STATUS, ...over } as UpdateStatus;
  const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
  renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
  await settled();
};

describe('Settings → Updates: a failed update', () => {
  const apply = { phase: 'failed', fromVersion: '0.3.7', toVersion: '0.3.8', trigger: 'manual', startedAt: 1, finishedAt: 2, error: 'x' } as const;

  it('points to Roll back in recovery while the updater has a backup for it', async () => {
    await render({ apply, rollback: { to: '0.3.7', from: '0.3.8', takenAt: 1 } });
    // Roll back is all recovery offers (supervisor/recovery.html): no retry.
    expect(await screen.findByText(/Recovery can roll it back to the backup\.( |$)/)).toBeTruthy();
  });

  it('does not once its own rollback used the backup (status.rollback null)', async () => {
    await render({ apply, rollback: null });
    await screen.findByText(/could not roll back on its own/);
    expect(screen.queryByText(/Recovery can roll back/)).toBeNull();
    expect(screen.getByText(/Roll back has no backup left to restore/)).toBeTruthy();
  });

  it('says nothing was changed when it stopped before its backup was armed (Roll back would undo the update before)', async () => {
    await render({ apply, rollback: { to: '0.3.6', from: '0.3.7', takenAt: 1 } });
    expect(await screen.findByText(/It stopped before it changed anything/)).toBeTruthy();
    expect(screen.queryByText(/Recovery can roll back/)).toBeNull();
  });
});

describe('Settings → Updates: a refused update', () => {
  it('gives its reason as a note: no failure, no recovery, and the update is still offered', async () => {
    await render({ refused: { reason: 'Another update is running. Nothing was changed.', trigger: 'manual', at: Date.now() - 60_000 } });
    const note = await screen.findByText(/didn’t start/);
    expect(note.textContent).toMatch(/^An update .+ didn’t start: Another update is running. Nothing was changed.$/);
    expect(screen.queryByRole('link', { name: 'Open recovery' })).toBeNull();
    expect(screen.queryByText(/failed|could not roll back/)).toBeNull();
    expect(screen.getByRole('button', { name: 'Update server and console' })).toBeTruthy();
  });
});

describe('Settings → Updates: a Roll back (from /recovery)', () => {
  // Back on 0.6.0 after a Roll back from 0.6.1, which is on offer again.
  const offer = { latest: '0.6.1', missedSecurity: [] };

  it('that worked says so, with the version it went back to: no failed update and no recovery', async () => {
    await render({ ...offer, ...rollbackStatus('worked') });
    const note = await screen.findByText(/^Rolled back from/);
    expect(note.textContent).toMatch(/^Rolled back from 0\.6\.1 to MDMesh 0\.6\.0 .+\. Reload to use the 0\.6\.0 console\.$/);
    expect(note.closest('.v2-callout')?.classList.contains('v2-callout--ok')).toBe(true);
    expect(screen.queryByText(/The update to|was rolled back|went back to/)).toBeNull();
    expect(screen.queryByRole('link', { name: 'Open recovery' })).toBeNull();
  });

  it('that failed says the Roll back failed, not an update', async () => {
    const st = rollbackStatus('failed');
    await render({ ...offer, ...st });
    const title = await screen.findByText(/^The Roll back from/);
    expect(title.textContent).toBe('The Roll back from MDMesh 0.6.1 failed');
    expect(screen.getByText(/^It didn’t finish: the detail below says where it stopped and what to do\./)).toBeTruthy();
    expect(screen.getByText(st.apply.error as string)).toBeTruthy();
    expect(screen.queryByText(/The update to|could not roll back on its own|stopped before it changed anything/)).toBeNull();
    expect(screen.getByRole('link', { name: 'Open recovery' })).toBeTruthy();
  });

  it('while it runs names the version it rolls back from, not an update to no version, and is no warning', async () => {
    await render({ ...offer, ...rollbackStatus('running') });
    expect((await screen.findByText(/^Roll back from/)).textContent).toBe('Roll back from MDMesh 0.6.1');
    expect(screen.queryByText(/Updating to/)).toBeNull();
    const phase = screen.getByText(/^Rolling back/);
    expect(phase.className).not.toMatch(/is-warn/);
    expect(phase.textContent).toMatch(/^Rolling back\. Started .+\.$/);
  });

  it('an update that failed and rolled back on its own still says so', async () => {
    const apply = { phase: 'rolled_back', fromVersion: '0.3.7', toVersion: '0.3.8', trigger: 'auto', startedAt: 1, finishedAt: 2, error: 'x' } as const;
    await render({ apply });
    expect((await screen.findByText(/^The update to/)).textContent).toBe('The update to 0.3.8 was rolled back');
    expect(screen.getByText(/so the server went back to/).textContent).toMatch(/went back to 0\.3\.7 and its database backup/);
    expect(screen.queryByText(/^Rolled back from/)).toBeNull();
  });
});

// APPLY_SUPPORTED=0 is set by source installs and the native installer, and by hand on a release Docker install, so it
// says how the server is updated, not how it was installed.
describe('Settings: a server without one-click update', () => {
  it('Updates sends to the shell without naming how the server was installed', async () => {
    await render({ applySupported: false });
    await screen.findByText(/doesn’t update itself from the console/);
    expect(screen.queryByText(/installed from source or with the native installer/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Update server and console' })).toBeNull();
  });

  const serverCard = async (applySupported: boolean) => {
    const fetch = stubApi();
    const rest = fetch.getMockImplementation();
    fetch.mockImplementation(async (input, init) =>
      String(input).startsWith('/update/status')
        ? new Response(JSON.stringify({ ...STATUS, applySupported }))
        : rest!(input, init),
    );
    renderInConsole(<AppRoutes />, { path: '/settings', user: ROLES.admin });
    const card = within(await screen.findByRole('region', { name: 'Server' }));
    await card.findByText(applySupported ? 'From the console (Docker)' : 'From the server’s shell, not from the console');
    await settled();
    return card;
  };

  it('the Server card says it is updated from the shell, not what it was installed with', async () => {
    const card = await serverCard(false);
    expect(card.getByText('Updates')).toBeTruthy();
    expect(card.queryByText('Installed with')).toBeNull();
    expect(card.queryByText(/Source or native installer/)).toBeNull();
  });

  it('the Server card says Docker updates from the console when the updater can apply', async () => {
    const card = await serverCard(true);
    expect(card.getByText('Updates')).toBeTruthy();
  });
});

describe('Settings → Updates: the updater updating itself', () => {
  const render = async (over: Partial<UpdateStatus> | null) => {
    stubApi();
    const status = over && ({ ...STATUS, ...over } as UpdateStatus);
    const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
    renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
    await settled();
  };
  const banner = () => screen.queryByText(/runs an updater from before 0\.7\.0/);

  it('an updater before 0.7.0 (no supervisorUpdate key) gets the banner, linked to Updating from 0.6.x', async () => {
    await render({});
    expect(banner()).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Updating from 0.6.x' }).getAttribute('href')).toBe(
      'https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#updating-from-06x',
    );
  });

  it('no banner without a status, on an install that can’t apply, or from a 0.7.0+ updater with nothing to report', async () => {
    for (const over of [null, { applySupported: false }, { supervisorUpdate: null }]) {
      await render(over);
      expect(banner(), JSON.stringify(over)).toBeNull();
      expect(screen.queryByText(/updating itself|couldn’t update itself/)).toBeNull();
      cleanup();
    }
  });

  it('a running record says so; a failed one names both versions, the error and the log', async () => {
    await render({ supervisorUpdate: { state: 'running', from: '0.7.0', to: '0.7.1', at: 1 } });
    expect(screen.getByRole('status').textContent).toBe('The updater is updating itself to 0.7.1.');
    expect(banner()).toBeNull();
    cleanup();
    await render({ supervisorUpdate: { state: 'failed', from: '0.7.1', to: '0.7.3', at: 1, error: 'the supervisor 0.7.3 did not stay up; 0.7.1 was put back' } });
    expect(screen.getByText(/couldn’t update itself/).textContent).toBe(
      'The updater couldn’t update itself from 0.7.1 to 0.7.3: the supervisor 0.7.3 did not stay up; 0.7.1 was put back. ' +
        'Its log is supervisor-update.log in the install directory.',
    );
  });
});

describe('Settings → Updates: the Update dialog', () => {
  /** Settings as a whole, so the dialog gets the page's own rollout (`rollout`: the active one, or null). */
  const openDialog = async (over: Partial<UpdateStatus>, rollout: object | null) => {
    const fetch = stubApi((path) => (path.includes('/agent/v1/rollout/active') ? rollout : null));
    const rest = fetch.getMockImplementation();
    fetch.mockImplementation(async (input, init) =>
      String(input).startsWith('/update/status') ? new Response(JSON.stringify({ ...STATUS, ...over })) : rest!(input, init),
    );
    renderInConsole(<AppRoutes />, { path: '/settings', user: ROLES.superAdmin });
    fireEvent.click(await screen.findByRole('button', { name: 'Update server and console' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Update to MDMesh 0.3.8?' });
    await settled();
    return dialog;
  };
  const rows = (dialog: HTMLElement) =>
    [...dialog.querySelectorAll('.v2-kv__pair')].map((p) => `${p.children[0].textContent}: ${p.children[1].textContent}`);
  const rollout = (stage: string) => ({
    id: 7, targetVersion: '0.3.8', packageName: 'com.mdmesh.agent', apkVersionCode: 38, stage, createdAt: 1, updatedAt: 2,
    progress: { stage, targetVersion: '0.3.8', canary: { total: 2, updated: 1, pending: 0, outstanding: 1, ineligible: 0 }, fleet: null },
  });

  it('lists what happens, the versions, the recovery address and the notes, with focus on Cancel', async () => {
    const dialog = await openDialog({}, null);
    expect(within(dialog).getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'Takes about 2 minutes, offline for part of it',
      'Database backed up first',
      'Rolls back on its own if it fails',
      'Devices keep working and reconnect',
    ]);
    expect(rows(dialog)).toEqual(['Version: 0.3.7 → 0.3.8']);
    // Roll back is all recovery offers (supervisor/recovery.html): no retry.
    expect(
      within(dialog).getByText(
        'If the console doesn’t come back, open recovery to roll back. While the server is down it asks for a token, which you read in the server’s shell.',
      ),
    ).toBeTruthy();
    // The whole address as text, which may wrap after each "/" and "." but is never cut short like a field.
    const address = `${window.location.origin}/recovery`;
    const where = within(dialog).getByRole('group', { name: 'Recovery address' });
    expect(within(dialog).queryByRole('textbox')).toBeNull();
    expect(where.querySelector('.v2-copy__text')!.innerHTML).toBe(address.replace(/([/.])(?!$)/g, '$1<wbr>'));
    expect(within(where).getByRole('button', { name: 'Copy' })).toBeTruthy();
    expect(within(dialog).getByRole('link', { name: 'Full release notes ↗' }).getAttribute('href')).toBe(STATUS.release!.url);
    expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' }));
  });

  it('copies the exact recovery address, or selects it where the clipboard is unavailable', async () => {
    const address = `${window.location.origin}/recovery`;
    const copied: string[] = [];
    let allowed = true;
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: async (t: string) => (allowed ? void copied.push(t) : Promise.reject(new Error('denied'))) },
    });
    try {
      const dialog = await openDialog({}, null);
      const where = within(dialog).getByRole('group', { name: 'Recovery address' });
      fireEvent.click(within(where).getByRole('button', { name: 'Copy' }));
      expect(await within(where).findByRole('button', { name: 'Copied' })).toBeTruthy();
      expect(copied).toEqual([address]);

      cleanup();
      allowed = false;
      const plain = within(await openDialog({}, null)).getByRole('group', { name: 'Recovery address' });
      fireEvent.click(within(plain).getByRole('button', { name: 'Copy' }));
      expect(await within(plain).findByRole('button', { name: 'Press Ctrl+C' })).toBeTruthy();
      expect(window.getSelection()!.toString()).toBe(address);
    } finally {
      Reflect.deleteProperty(navigator, 'clipboard');
    }
  });

  it('names the security releases it brings and the agent rollout that runs', async () => {
    const dialog = await openDialog({ current: '0.3.5', missedSecurity: ['0.3.6', '0.3.7'] }, rollout('canary'));
    expect(rows(dialog)).toEqual([
      'Version: 0.3.5 → 0.3.8',
      'Security: Also brings security releases 0.3.6 and 0.3.7',
      'Agent rollout: 0.3.8, Canary stage',
    ]);
    cleanup();
    const fleet = await openDialog({ current: '0.3.6', missedSecurity: ['0.3.7'] }, rollout('fleet'));
    expect(rows(fleet)).toEqual([
      'Version: 0.3.6 → 0.3.8',
      'Security: Also brings security release 0.3.7',
      'Agent rollout: 0.3.8, Everyone else stage',
    ]);
  });

  it('leaves out a rollout that has finished', async () => {
    const dialog = await openDialog({}, rollout('done'));
    expect(rows(dialog)).toEqual(['Version: 0.3.7 → 0.3.8']);
  });

  it.each<[string, Partial<UpdateStatus>]>([
    ['an update starts', { apply: { phase: 'backup', fromVersion: '0.3.7', toVersion: '0.3.8', trigger: 'auto', startedAt: 1, finishedAt: null, error: null } }],
    ['another admin has updated', { current: '0.3.8', updateAvailable: false }],
    ['the release is gone', { latest: null, updateAvailable: false }],
    ['the release no longer verifies', { verified: false }],
  ])('closes when %s, and stays closed when an update is on offer again', async (_when, over) => {
    stubApi();
    let show = (_: Partial<UpdateStatus>) => {};
    function Live() {
      const [now, set] = useState<Partial<UpdateStatus>>({});
      show = set;
      const sup = { status: { ...STATUS, ...now } as UpdateStatus, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
      return <UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />;
    }
    renderInConsole(<Live />, { path: '/settings', user: ROLES.superAdmin });
    fireEvent.click(await screen.findByRole('button', { name: 'Update server and console' }));
    await screen.findByRole('alertdialog');
    act(() => show(over));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    act(() => show({}));
    await settled();
    expect(screen.getByRole('button', { name: 'Update server and console' })).toBeTruthy();
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('says how long it takes, and the Updates card no longer repeats it', async () => {
    const dialog = await openDialog({}, null);
    expect(within(dialog).getByText(/about 2 minutes/i)).toBeTruthy();
    // The page behind an open dialog is hidden from the accessibility tree.
    const card = screen.getByRole('region', { name: 'Updates', hidden: true });
    expect(card.contains(dialog)).toBe(false);
    expect(within(card).queryByText(/about 2 minutes|backed up first/i)).toBeNull();
  });
});
