// The Library's row actions: a role whose only entry is Remove from library keeps it in the row's "…" (a lone
// destructive action is never a bare button), and removing an app moves focus to the next row, not to the page. An app
// a configuration uses says where in place of Remove. A failed "Used in" is one line with Retry, not a reason per row.
// Rendered through the real routes, against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthUser } from '../api/auth';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };
const SCANNER = { id: 1, name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', latestVersion: 11, type: 'app', url: 'https://cdn.example.com/scanner.apk', hasApkHash: true };
const LEGACY = { id: 2, name: 'Legacy', pkg: 'com.acme.legacy', version: '0.9', latestVersion: 21, type: 'app', url: 'https://cdn.example.com/legacy.apk', hasApkHash: true };

/** May remove library records (edit_applications) but not set checksums or push to devices: Remove is its one entry. */
const REMOVER: AuthUser = {
  id: 40,
  login: 'remover',
  userRole: { id: 40, permissions: ['applications', 'edit_applications'].map((name) => ({ name })) },
};

afterEach(() => vi.restoreAllMocks());

const link = (id: number, configurationName: string) => ({ id, configurationId: id, configurationName, action: 1 });

/** `links(appId)`: the app's configuration links, as the server answers them; a throw fails that call. */
function open(
  links: (appId: number) => unknown = () => [],
  versions: (appId: number) => unknown = () => [],
  appDetail: (appId: number) => unknown = (id) => [SCANNER, LEGACY].find((a) => a.id === id) ?? null,
) {
  let library = [SCANNER, LEGACY];
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/applications/search') return library;
    if (p.startsWith('/applications/configurations/')) return links(Number(p.split('/').pop()));
    const versionsMatch = /^\/applications\/(\d+)\/versions$/.exec(p);
    if (versionsMatch) return versions(Number(versionsMatch[1]));
    const appMatch = /^\/applications\/(\d+)$/.exec(p);
    if (appMatch && (!init?.method || init.method === 'GET')) return appDetail(Number(appMatch[1]));
    if (p === '/applications/1' && init?.method === 'DELETE') library = library.filter((a) => a.id !== 1);
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/apps', user: REMOVER });
  return fetch;
}

const main = () => within(screen.getByRole('main'));

/** The Library has loaded: its rows, every row's Used in, and every call answered. */
async function loaded() {
  await main().findByText('com.acme.scanner', undefined, LOAD);
  await settled();
}

describe('Library row actions', () => {
  it('keeps a lone Remove from library in the row’s “…”, not as a button', async () => {
    open();
    await loaded();
    expect(main().queryByRole('button', { name: /^Remove from library/ })).toBeNull();
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    const menu = within(await screen.findByRole('menu'));
    expect(menu.getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Remove from library']);
  });

  it('after removing an app, focus moves to the next row; a cancel returns it to the “…”', async () => {
    open();
    await loaded();
    const more = main().getByRole('button', { name: 'More for Scanner' });
    const pick = async () => {
      more.focus();
      fireEvent.keyDown(more, { key: 'Enter' });
      fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' }));
      return within(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD));
    };

    fireEvent.click((await pick()).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(more));

    fireEvent.click((await pick()).getByRole('button', { name: 'Remove from library' }));
    await waitFor(() => expect(main().queryByText('com.acme.scanner')).toBeNull(), LOAD);
    const legacyRow = main().getByText('com.acme.legacy').closest('tr')!;
    await waitFor(() => expect(legacyRow.contains(document.activeElement)).toBe(true));
    expect(await screen.findByText('Removed from Library', undefined, LOAD)).toBeTruthy();
    await settled();
  });

  it('says a configuration still uses the app when the server won’t remove it for that reason', async () => {
    const fetch = open();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      init?.method === 'DELETE'
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.application.config.reference.exists', data: null }))
        : base(input, init),
    );
    await loaded();
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' }));
    const dialog = within(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD));
    fireEvent.click(dialog.getByRole('button', { name: 'Remove from library' }));
    expect(await screen.findByText('A configuration still uses this app.', undefined, LOAD)).toBeTruthy();
    await settled();
  });

  it.each([
    [[link(4, 'Field Ops')], 'Used in Field Ops: remove it there first'],
    [[link(4, 'Field Ops'), link(5, 'Front desk')], 'Used in Field Ops and Front desk: remove it there first'],
    [[link(4, 'Field Ops'), link(5, 'Front desk'), link(6, 'Kiosk')], 'Used in 3 configurations: remove it there first'],
  ])('an app a configuration uses says where under Remove, which the keys reach and which does nothing (%#)', async (used, text) => {
    open((id) => (id === 1 ? used : []));
    await loaded();
    const more = main().getByRole('button', { name: 'More for Scanner' });
    more.focus();
    fireEvent.keyDown(more, { key: 'Enter' });
    const item = within(await screen.findByRole('menu')).getByRole('menuitem');
    expect(item.textContent).toBe(`Remove from library${text}`);
    expect(within(item).getByText(text).className).toBe('v2-menu__reason');
    expect(item.getAttribute('aria-disabled')).toBe('true');
    // The keyboard lands on it, so the reason is read out, as it would not be from a disabled item.
    await waitFor(() => expect(document.activeElement).toBe(item));
    fireEvent.keyDown(item, { key: 'Enter' });
    fireEvent.click(item);
    await settled();
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(screen.getByRole('menu')).toBeTruthy();
  });
});

describe('Library “Used in” after a change in another browser tab', () => {
  it('asks again on coming back, so an app no configuration uses any more can be removed', async () => {
    let answer: () => unknown = () => [link(4, 'Field Ops')];
    open((id) => (id === 1 ? answer() : []));
    await loaded();
    expect(main().getByText('Field Ops')).toBeTruthy();

    // A failed second look keeps the last good answer, with no error line.
    answer = () => {
      throw new Error('down');
    };
    fireEvent(document, new Event('visibilitychange'));
    await settled();
    expect(main().getByText('Field Ops')).toBeTruthy();
    expect(main().queryByRole('alert')).toBeNull();

    answer = () => [];
    fireEvent(document, new Event('visibilitychange'));
    await waitFor(() => expect(main().queryByText('Field Ops')).toBeNull(), LOAD);
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    fireEvent.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' }));
    expect(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD)).toBeTruthy();
    await settled();
  });
});

describe('Library “Used in” failing to load', () => {
  it('says so once above the table, and Retry loads it', async () => {
    let fail = true;
    open((id) => {
      if (fail) throw new Error('down');
      return id === 1 ? [link(4, 'Field Ops')] : [];
    });
    const alert = await main().findByRole('alert', undefined, LOAD);
    expect(alert.textContent).toContain('Couldn’t load which configurations use these apps.');
    expect(main().getAllByRole('alert')).toHaveLength(1);
    // Until it loads, Remove stays on offer: the server's own check still refuses an app in use.
    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    expect(within(await screen.findByRole('menu')).getByRole('menuitem').getAttribute('aria-disabled')).toBeNull();
    fireEvent.keyDown(screen.getByRole('menu'), { key: 'Escape' });
    fail = false;
    const retry = within(alert).getByRole('button', { name: 'Retry' });
    retry.focus();
    fireEvent.click(retry);
    // The line stays while it asks again, so focus isn't dropped to the page.
    expect(within(alert).getByRole('button', { name: 'Retrying' })).toBe(retry);
    expect(document.activeElement).toBe(retry);
    expect(await main().findByText('Field Ops', undefined, LOAD)).toBeTruthy();
    await settled();
    expect(main().queryByRole('alert')).toBeNull();
  });
});

describe('Library cells', () => {
  it('lists every configuration an app is used in, with none behind a “+2”', async () => {
    const used = ['Front desk', 'Lobby', 'Warehouse', 'Café'].map((name, i) => link(i + 1, name));
    open((id) => (id === 1 ? used : []));
    await loaded();
    const row = main().getByText('com.acme.scanner').closest('tr')!;
    expect(within(row).getByText('Front desk, Lobby, Warehouse, Café')).toBeTruthy();
    expect(row.textContent).not.toContain('+2');
  });

  it('explains Verified on a tap, not only on hover', async () => {
    open();
    await loaded();
    const row = within(main().getByText('com.acme.scanner').closest('tr')!);
    const verified = row.getByRole('button', { name: 'Verified' });
    fireEvent.click(verified);
    expect((await screen.findByRole('tooltip')).textContent).toBe('Devices check the download against the stored SHA-256.');
    fireEvent.keyDown(verified, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });

  it('opens stored versions on demand when the version is clicked, showing Latest first and Retry on error', async () => {
    let fail = true;
    open(
      () => [],
      (id) => {
        if (fail) throw new Error('down');
        return id === 1
          ? [
              { id: 10, applicationId: 1, version: '0.9', versionCode: 9, url: 'https://cdn.example.com/scanner-0.9.apk', apkHash: 'a'.repeat(64) },
              { id: 11, applicationId: 1, version: '1.0', versionCode: 10, url: 'https://cdn.example.com/scanner-1.0.apk', apkHash: 'b'.repeat(64) },
            ]
          : [];
      },
    );
    await loaded();
    const row = within(main().getByText('com.acme.scanner').closest('tr')!);
    fireEvent.click(row.getByRole('button', { name: '1.0, view versions for Scanner' }));

    const dialog = within(await screen.findByRole('dialog', { name: 'Versions of Scanner' }, LOAD));
    expect(await dialog.findByRole('alert', undefined, LOAD)).toBeTruthy();

    fail = false;
    fireEvent.click(dialog.getByRole('button', { name: 'Retry' }));
    const items = await dialog.findAllByRole('listitem', undefined, LOAD);
    expect(items.map((li) => li.textContent)).toEqual(['1.0Latestcode 10', '0.9code 9']);

    fireEvent.click(dialog.getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await settled();
  });

  it('starts fresh and keeps focus inside the dialog when reopened for another app after an error', async () => {
    let releaseLegacy: (() => void) | null = null;
    const fetch = open(
      () => [],
      (id) => {
        if (id === 1) throw new Error('down');
        return [
          { id: 21, applicationId: 2, version: '0.9', versionCode: 9, url: 'https://cdn.example.com/legacy-0.9.apk', apkHash: 'c'.repeat(64) },
        ];
      },
    );
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (String(input).includes('/applications/2/versions')) {
        return new Promise<Response>((resolve) => {
          releaseLegacy = () => void base(input, init).then(resolve);
        });
      }
      return base(input, init);
    });
    await loaded();

    // Opening 1: Scanner fails into an error state with a Retry button.
    const scannerRow = within(main().getByText('com.acme.scanner').closest('tr')!);
    fireEvent.click(scannerRow.getByRole('button', { name: '1.0, view versions for Scanner' }));
    const firstDialog = await screen.findByRole('dialog', { name: 'Versions of Scanner' }, LOAD);
    expect(await within(firstDialog).findByRole('alert', undefined, LOAD)).toBeTruthy();
    expect(within(firstDialog).getByRole('button', { name: 'Retry' })).toBeTruthy();

    fireEvent.click(within(firstDialog).getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    // Opening 2: Legacy opens while its request is still in flight; prior error must not appear and focus must stay inside.
    const legacyRow = within(main().getByText('com.acme.legacy').closest('tr')!);
    fireEvent.click(legacyRow.getByRole('button', { name: '0.9, view versions for Legacy' }));
    const secondDialog = await screen.findByRole('dialog', { name: 'Versions of Legacy' }, LOAD);
    expect(within(secondDialog).queryByRole('alert')).toBeNull();
    expect(within(secondDialog).queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(within(secondDialog).queryByRole('listitem')).toBeNull();
    await waitFor(() => expect(secondDialog.contains(document.activeElement)).toBe(true));
    expect(document.activeElement).not.toBe(document.body);

    releaseLegacy!();
    const items = await within(secondDialog).findAllByRole('listitem', undefined, LOAD);
    expect(items.map((li) => li.textContent)).toEqual(['0.9Latestcode 9']);
    expect(secondDialog.contains(document.activeElement)).toBe(true);

    fireEvent.click(within(secondDialog).getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await settled();
  });

  it('refreshes latestVersion when opening versions so a newly uploaded version sorts first and carries the Latest badge', async () => {
    open(
      () => [],
      (id) =>
        id === 1
          ? [
              { id: 11, applicationId: 1, version: '1.0', versionCode: 10, url: 'https://cdn.example.com/scanner-1.0.apk', apkHash: 'a'.repeat(64) },
              { id: 12, applicationId: 1, version: '1.1', versionCode: 11, url: 'https://cdn.example.com/scanner-1.1.apk', apkHash: 'b'.repeat(64) },
            ]
          : [],
      (id) => (id === 1 ? { ...SCANNER, version: '1.1', latestVersion: 12 } : LEGACY),
    );
    await loaded();

    const row = within(main().getByText('com.acme.scanner').closest('tr')!);
    fireEvent.click(row.getByRole('button', { name: '1.0, view versions for Scanner' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'Versions of Scanner' }, LOAD));
    const items = await dialog.findAllByRole('listitem', undefined, LOAD);
    expect(items.map((li) => li.textContent)).toEqual(['1.1Latestcode 11', '1.0code 10']);

    fireEvent.click(dialog.getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await settled();
  });

  it('falls back to the cached latestVersion when refreshing application metadata fails', async () => {
    open(
      () => [],
      (id) =>
        id === 1
          ? [
              { id: 10, applicationId: 1, version: '0.9', versionCode: 9, url: 'https://cdn.example.com/scanner-0.9.apk', apkHash: 'a'.repeat(64) },
              { id: 11, applicationId: 1, version: '1.0', versionCode: 10, url: 'https://cdn.example.com/scanner-1.0.apk', apkHash: 'b'.repeat(64) },
            ]
          : [],
      () => {
        throw new Error('down');
      },
    );
    await loaded();

    const row = within(main().getByText('com.acme.scanner').closest('tr')!);
    fireEvent.click(row.getByRole('button', { name: '1.0, view versions for Scanner' }));
    const dialog = within(await screen.findByRole('dialog', { name: 'Versions of Scanner' }, LOAD));
    const items = await dialog.findAllByRole('listitem', undefined, LOAD);
    expect(dialog.queryByRole('alert')).toBeNull();
    expect(items.map((li) => li.textContent)).toEqual(['1.0Latestcode 10', '0.9code 9']);

    fireEvent.click(dialog.getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await settled();
  });

  it('guards Remove from library against double-clicks with pending feedback and renders menu icons', async () => {
    let deleteCount = 0;
    let releaseDelete!: () => void;
    const fetch = open();
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (init?.method === 'DELETE' && String(input).includes('/applications/1')) {
        deleteCount += 1;
        return new Promise<Response>((resolve) => {
          releaseDelete = () => void base(input, init).then(resolve);
        });
      }
      return base(input, init);
    });
    await loaded();

    fireEvent.click(main().getByRole('button', { name: 'More for Scanner' }));
    const item = within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Remove from library' });
    expect(item.querySelector('svg')).toBeTruthy();
    fireEvent.click(item);

    const dialog = within(await screen.findByRole('alertdialog', { name: 'Remove Scanner from the library?' }, LOAD));
    const confirmBtn = dialog.getByRole('button', { name: 'Remove from library' });
    fireEvent.click(confirmBtn);
    fireEvent.click(confirmBtn);
    expect(deleteCount).toBe(1);
    expect(confirmBtn.getAttribute('aria-disabled')).toBe('true');
    expect(confirmBtn.querySelector('.v2-btn__swap > span:not(.is-off)')?.textContent).toBe('Removing');

    releaseDelete();
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull(), LOAD);
    await settled();
  });
});
