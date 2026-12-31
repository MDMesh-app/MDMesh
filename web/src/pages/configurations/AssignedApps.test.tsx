// The configuration editor's assigned apps with search, the On devices filter and sort: what they show, and that the
// edits made through them, the changed count, Discard and the save are the same as without them. Rendered through the
// real routes against a stubbed API.
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { chooseOption, selectValue } from '../../test/select';
import { applyCssAt } from '../../test/cssAt';
import { describe, expect, it, vi } from 'vitest';
import type { ConfigApp } from '../../api/configurations';
import { AppRoutes } from '../../App';
import { renderInConsole } from '../../test/console';
import { APP_CONTROLS_THRESHOLD } from './AssignedApps';


/** [id, name, pkg, action] — 6 Install, 2 Do not install, 2 Remove; stored in this (unsorted) order. */
const TEN: Array<[number, string, string, number]> = [
  [1, 'Chrome', 'com.android.chrome', 1],
  [2, 'Zebra DataWedge', 'com.symbol.datawedge', 1],
  [3, 'Field Ops', 'com.acme.fieldops', 1],
  [4, 'Microsoft Teams', 'com.microsoft.teams', 0],
  [5, 'Signage Player', 'com.acme.signage', 1],
  [6, 'Barcode Reader', 'org.scan.barcode', 2],
  [7, 'Maps', 'com.google.android.apps.maps', 1],
  [8, 'Camera', 'com.acme.camera', 0],
  [9, 'Notes', 'com.acme.notes', 1],
  [10, 'Wallet', 'com.acme.wallet', 2],
];

const assigned = (list = TEN): ConfigApp[] =>
  list.map(([id, name, pkg, action]) => ({ id, name, pkg, version: '1.0', action, showIcon: true, usedVersionId: 100 + id, remove: false }));

/** Configuration 7 with `apps` assigned, and one more app in the library (Agenda) to add. */
function open(apps = assigned(), configuration: Record<string, unknown> = {}) {
  const puts: Record<string, unknown>[] = [];
  const answer = (path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return body;
    }
    if (p === '/private/configurations/7') return { id: 7, name: 'Warehouse', kioskMode: false, extensions: {}, ...configuration };
    if (p === '/private/configurations/applications/7') return apps.map((a) => ({ ...a, selected: true }));
    if (p.startsWith('/private/applications/search')) {
      return [{ id: 11, name: 'Agenda', pkg: 'com.acme.agenda', version: '2.0', type: 'app', latestVersion: 111 }];
    }
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return [{ configurationId: 7, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
    }
    return null;
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const out = answer(String(input), init);
      return new Response(JSON.stringify({ status: 'OK', message: null, data: out ?? null }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }),
  );
  renderInConsole(<AppRoutes />, { path: '/configurations/7#apps' });
  return { puts };
}

const table = () => document.querySelector<HTMLTableElement>('.v2-cfged-apps table')!;
/** The app names in the table, in order. */
const names = () => [...table().querySelectorAll('.v2-cfged-app__name')].map((n) => n.firstChild?.textContent);
const search = () => screen.getByRole<HTMLInputElement>('searchbox', { name: 'Search assigned apps' });
const filter = () => screen.getByRole('radiogroup', { name: 'On devices' });
const pick = (name: RegExp) => fireEvent.click(within(filter()).getByRole('radio', { name }));
const sortBy = (label: string) => chooseOption(screen.getByRole('combobox', { name: 'Sort' }), label);
const actionOf = (name: string) => screen.getByRole('combobox', { name: `On devices, ${name}` });
const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });
const live = () => document.querySelector('.v2-cfged-appsbar [aria-live="polite"]')!;
const loaded = () => screen.findByRole('combobox', { name: 'On devices, Chrome' });

async function save() {
  const button = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
  await waitFor(() => expect(button.disabled).toBe(false));
  fireEvent.click(button);
}

describe('assigned apps: search, filter and sort', () => {
  it('keeps an app permission disclosure inside that app’s table row', async () => {
    const chrome = assigned(TEN.slice(0, 1));
    chrome[0].requestedPermissions = 'android.permission.CAMERA';
    open(chrome);
    await loaded();

    const row = screen.getByText('Chrome', { selector: '.v2-cfged-app__name' }).closest('tr')!;
    expect(table().tBodies[0].rows).toHaveLength(1);
    expect(row.querySelector('.v2-cfged-app__text .v2-cfged-permission-app')).toBeTruthy();
    expect(within(row).getByText('Permissions · 1 available')).toBeTruthy();

    fireEvent.click(within(row).getByText('Permissions · 1 available'));
    expect(within(row).getByText('Camera')).toBeTruthy();
    expect(table().tBodies[0].rows).toHaveLength(1);
  });

  it('setting a permission back to what it was leaves no unsaved change', async () => {
    const chrome = assigned(TEN.slice(0, 1));
    chrome[0].requestedPermissions = 'android.permission.CAMERA,android.permission.RECORD_AUDIO';
    open(chrome, {
      managedAppPermissions: [
        { applicationId: 1, permission: 'android.permission.CAMERA', state: 'deny' },
        { applicationId: 1, permission: 'android.permission.RECORD_AUDIO', state: 'grant' },
      ],
    });
    await loaded();
    const row = screen.getByText('Chrome', { selector: '.v2-cfged-app__name' }).closest('tr')!;
    const camera = within(row).getByRole('combobox', { name: /Camera/ });
    chooseOption(camera, { value: 'default' });
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    // Deny again: the rule is back, now after RECORD_AUDIO in the list.
    chooseOption(camera, { value: 'deny' });
    await waitFor(() => expect(saveBar()).toBeNull());
  });

  it('drops permission rules when an app is removed or no longer installed', async () => {
    const chrome = assigned(TEN.slice(0, 1));
    const rule = { applicationId: 1, permission: 'android.permission.CAMERA', state: 'deny' };
    const first = open(chrome, { managedAppPermissions: [rule] });
    await loaded();
    chooseOption(actionOf('Chrome'), { value: '0' });
    await save();
    await waitFor(() => expect(first.puts).toHaveLength(1));
    expect(first.puts[0].managedAppPermissions).toEqual([]);
    cleanup();

    const second = open(chrome, { managedAppPermissions: [rule] });
    await loaded();
    fireEvent.click(screen.getByRole('button', { name: 'Remove Chrome' }));
    await save();
    await waitFor(() => expect(second.puts).toHaveLength(1));
    expect(second.puts[0].managedAppPermissions).toEqual([]);
  });

  it('lets a package name break only after its dots', async () => {
    open();
    const pkg = (await loaded()).closest('tr')!.querySelector('.v2-cfged-app__pkg')!;
    expect(pkg.innerHTML).toBe('com.<wbr>android.<wbr>chrome');
  });

  it('shows no controls for a list of the threshold or fewer, in stored order', async () => {
    open(assigned(TEN.slice(0, APP_CONTROLS_THRESHOLD)));
    await loaded();
    expect(screen.queryByRole('searchbox', { name: 'Search assigned apps' })).toBeNull();
    expect(screen.queryByRole('radiogroup', { name: 'On devices' })).toBeNull();
    expect(screen.queryByRole('combobox', { name: 'Sort' })).toBeNull();
    expect(names()).toEqual(TEN.slice(0, APP_CONTROLS_THRESHOLD).map((a) => a[1]));
  });

  it('shows them one app past it; the list sorts by name', async () => {
    open(assigned(TEN.slice(0, APP_CONTROLS_THRESHOLD + 1)));
    await loaded();
    expect(search()).toBeTruthy();
    expect(names()).toEqual(['Barcode Reader', 'Camera', 'Chrome', 'Field Ops', 'Maps', 'Microsoft Teams', 'Notes', 'Signage Player', 'Zebra DataWedge']);
  });

  it('searches name and package, trimmed and in any case, and says how many show', async () => {
    open();
    await loaded();
    expect(live().textContent).toBe('');
    fireEvent.change(search(), { target: { value: '  CHROME ' } });
    expect(names()).toEqual(['Chrome']);
    expect(live().textContent).toBe('Showing 1 of 10 apps');
    // Name or package, not text that runs across both.
    fireEvent.change(search(), { target: { value: 'chrome com' } });
    expect(names()).toEqual([]);
    fireEvent.change(search(), { target: { value: 'com.acme.' } });
    expect(names()).toEqual(['Camera', 'Field Ops', 'Notes', 'Signage Player', 'Wallet']);
    fireEvent.change(search(), { target: { value: '' } });
    expect(names()).toHaveLength(10);
    expect(live().textContent).toBe('');
  });

  it('filters by what happens on devices, each segment with its count', async () => {
    open();
    await loaded();
    const radios = within(filter()).getAllByRole('radio').map((r) => r.textContent);
    expect(radios).toEqual(['All 10', 'Install 6', 'Do not install 2', 'Remove 2']);
    pick(/^Remove/);
    expect(names()).toEqual(['Barcode Reader', 'Wallet']);
    expect(live().textContent).toBe('Showing 2 of 10 apps');
    pick(/^Do not install/);
    expect(names()).toEqual(['Camera', 'Microsoft Teams']);
    // Search and filter together.
    fireEvent.change(search(), { target: { value: 'teams' } });
    expect(names()).toEqual(['Microsoft Teams']);
  });

  it('sorts by name, package and what happens on devices', async () => {
    open();
    await loaded();
    sortBy('Package');
    expect(names()).toEqual([
      'Camera', 'Field Ops', 'Notes', 'Signage Player', 'Wallet', 'Chrome', 'Maps', 'Microsoft Teams', 'Zebra DataWedge', 'Barcode Reader',
    ]);
    sortBy('On devices');
    expect(names()).toEqual([
      'Chrome', 'Field Ops', 'Maps', 'Notes', 'Signage Player', 'Zebra DataWedge', 'Camera', 'Microsoft Teams', 'Barcode Reader', 'Wallet',
    ]);
    sortBy('Name');
    expect(names()[0]).toBe('Barcode Reader');
  });

  it('keeps a row edited to a state the filter hides until the filter changes, and keeps the edit', async () => {
    open();
    await loaded();
    pick(/^Install/);
    expect(names()).toHaveLength(6);
    chooseOption(actionOf('Chrome'), { value: '2' });
    // Still there, with its new state; the counts follow the edit.
    expect(names()).toContain('Chrome');
    expect(selectValue(actionOf('Chrome'))).toBe('2');
    expect(within(filter()).getAllByRole('radio').map((r) => r.textContent)).toEqual(['All 10', 'Install 5', 'Do not install 2', 'Remove 3']);
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    // A new view files it by its new state.
    pick(/^Remove/);
    expect(names()).toEqual(['Barcode Reader', 'Chrome', 'Wallet']);
    pick(/^Install/);
    expect(names()).not.toContain('Chrome');
    // The edit is still there under All.
    pick(/^All/);
    expect(selectValue(actionOf('Chrome'))).toBe('2');
    expect(saveBar()?.textContent).toContain('1 unsaved change');
  });

  it('keeps a row in place when sorted by state and edited', async () => {
    open();
    await loaded();
    sortBy('On devices');
    chooseOption(actionOf('Chrome'), { value: '2' });
    expect(names()[0]).toBe('Chrome');
    sortBy('Name');
    sortBy('On devices');
    expect(names().slice(-3)).toEqual(['Barcode Reader', 'Chrome', 'Wallet']);
  });

  it('shows an app added under a filter that hides it, and files it by its state once the view changes', async () => {
    open();
    await loaded();
    pick(/^Remove/);
    fireEvent.click(screen.getByRole('button', { name: 'Add apps' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add apps' });
    fireEvent.click(await within(dialog).findByRole('checkbox', { name: /Agenda/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add 1' }));
    await waitFor(() => expect(names()).toEqual(['Agenda', 'Barcode Reader', 'Wallet']));
    pick(/^Install/);
    expect(names()).toContain('Agenda');
  });

  it('says when nothing matches, and Clear shows every app again', async () => {
    open();
    await loaded();
    pick(/^Remove/);
    fireEvent.change(search(), { target: { value: 'chrome' } });
    expect(screen.getByText('No apps match')).toBeTruthy();
    expect(live().textContent).toBe('Showing 0 of 10 apps');
    fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
    expect(names()).toHaveLength(10);
    expect(search().value).toBe('');
    expect(within(filter()).getByRole('radio', { name: /^All/ }).getAttribute('aria-checked')).toBe('true');
    expect(document.activeElement).toBe(search());
  });

  it('Discard under a filter restores every app, files them by their restored state and leaves no change', async () => {
    open();
    await loaded();
    pick(/^Install/);
    chooseOption(actionOf('Chrome'), { value: '0' });
    fireEvent.click(screen.getByRole('button', { name: 'Remove Maps' }));
    // A new view files Chrome under Do not install: Install no longer shows it.
    pick(/^Remove/);
    pick(/^Install/);
    expect(names()).not.toContain('Chrome');
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    fireEvent.click(within(saveBar()!).getByRole('button', { name: 'Discard' }));
    await waitFor(() => expect(saveBar()).toBeNull());
    expect(names()).toEqual(['Chrome', 'Field Ops', 'Maps', 'Notes', 'Signage Player', 'Zebra DataWedge']);
    expect(selectValue(actionOf('Chrome'))).toBe('1');
  });

  it('starts the view again when the list drops to the threshold and grows past it', async () => {
    open(assigned(TEN.slice(0, APP_CONTROLS_THRESHOLD + 1)));
    await loaded();
    pick(/^Remove/);
    fireEvent.change(search(), { target: { value: 'barcode' } });
    expect(names()).toEqual(['Barcode Reader']);
    // Down to the threshold: no controls, every app in stored order.
    fireEvent.click(screen.getByRole('button', { name: 'Remove Barcode Reader' }));
    expect(screen.queryByRole('radiogroup', { name: 'On devices' })).toBeNull();
    expect(names()).toHaveLength(APP_CONTROLS_THRESHOLD);
    chooseOption(actionOf('Microsoft Teams'), { value: '2' });
    // Past it again: no search or filter left from before, and the filter sees the state changed meanwhile.
    fireEvent.click(screen.getByRole('button', { name: 'Add apps' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add apps' });
    fireEvent.click(await within(dialog).findByRole('checkbox', { name: /Agenda/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add 1' }));
    await waitFor(() => expect(screen.queryByRole('radiogroup', { name: 'On devices' })).toBeTruthy());
    expect(search().value).toBe('');
    expect(within(filter()).getByRole('radio', { name: /^All/ }).getAttribute('aria-checked')).toBe('true');
    expect(names()).toHaveLength(APP_CONTROLS_THRESHOLD + 1);
    pick(/^Remove/);
    expect(names()).toEqual(['Microsoft Teams']);
  });

  it('a repeated value is no change of view: an edited row stays', async () => {
    open();
    await loaded();
    pick(/^Install/);
    chooseOption(actionOf('Chrome'), { value: '2' });
    // Sort is already Name; Segmented reports its focused option again on Home/End (here: Install).
    sortBy('Name');
    expect(names()).toContain('Chrome');
    pick(/^Do not install/);
    pick(/^Install/);
    expect(names()).not.toContain('Chrome');
  });

  it('saves every assigned app, with the edits, whatever the search and filter show', async () => {
    const plain = open();
    await loaded();
    chooseOption(actionOf('Wallet'), { value: '1' });
    await save();
    await waitFor(() => expect(plain.puts).toHaveLength(1));
    expect((plain.puts[0].applications as ConfigApp[]).length).toBe(10);
    cleanup();

    const filtered = open();
    await loaded();
    pick(/^Remove/);
    fireEvent.change(search(), { target: { value: 'wallet' } });
    chooseOption(actionOf('Wallet'), { value: '1' });
    expect(names()).toEqual(['Wallet']);
    await save();
    await waitFor(() => expect(filtered.puts).toHaveLength(1));
    expect(filtered.puts[0]).toEqual(plain.puts[0]);
  });

  it('shows clarifying help text when an app action is set to Remove', async () => {
    const chrome = assigned(TEN.slice(0, 1));
    open(chrome);
    await loaded();
    expect(screen.queryByText('Takes the app out of this configuration. Only the legacy launcher uninstalls it.')).toBeNull();
    chooseOption(actionOf('Chrome'), { value: '2' });
    const help = screen.getByText('Takes the app out of this configuration. Only the legacy launcher uninstalls it.');
    expect(help).toBeTruthy();
    expect(actionOf('Chrome').getAttribute('aria-describedby')).toBe(help.id);
  });
});

describe('assigned apps table width', () => {
  const CSS = readFileSync(resolve(import.meta.dirname, '../ConfigEditorPage.css'), 'utf8');

  // The column the table gets depends on the window and on the section rail beside it, so a narrow column comes at a
  // wide window too (518px at 1000). Each app must stack there, not scroll sideways out of view.
  it('stacks each app in a column narrower than the table, whatever the window, and never asks for more than the column', async () => {
    open();
    await loaded();
    document.body.classList.add('v2'); // as index.html sets it
    const row = table().querySelector('tbody tr')!;
    const sheet = applyCssAt(CSS, 1440);
    // The column the query reads: the table's own scroll box.
    expect(getComputedStyle(table().parentElement!).getPropertyValue('container')).toBe('v2-cfged-apps / inline-size');
    sheet.remove();
    for (const [win, column] of [[390, 324], [641, 575], [900, 578], [901, 419], [1000, 518], [1080, 598], [1100, 618], [1440, 958]]) {
      const sheet = applyCssAt(CSS, win, { 'v2-cfged-apps': column });
      const stacked = getComputedStyle(row).display === 'grid';
      expect(stacked, `${column}px column at ${win}px`).toBe(column < 600);
      if (!stacked) expect(parseFloat(getComputedStyle(table()).minWidth) || 0, `${column}px column`).toBeLessThanOrEqual(column);
      sheet.remove();
    }
    document.body.classList.remove('v2');
  });

  // The header row is hidden while the rows stack, so each control shows its column's header over it instead. Either
  // way, the column text the user sees starts the control's name, so they can say it to voice control (WCAG 2.5.3).
  it('names each control by the column text the user sees, shown over it while the row stacks and read once', async () => {
    open(assigned(), { kioskMode: true });
    await loaded();
    document.body.classList.add('v2');
    const row = table().querySelector('tbody tr')!;
    const app = row.querySelector('.v2-cfged-app__name')!.firstChild!.textContent!;
    const cells = [row.querySelector<HTMLElement>('.v2-cfged-apps__action')!, row.querySelector<HTMLElement>('.v2-cfged-apps__kiosk')!];
    const headers = [...table().querySelectorAll('thead th')];
    const header = (cell: HTMLElement) => headers[[...row.children].indexOf(cell)];
    const label = (cell: HTMLElement) => cell.querySelector('.v2-cfged-apps__label')!;
    for (const [win, column] of [[390, 324], [1000, 518], [1100, 618], [1440, 958]]) {
      const sheet = applyCssAt(CSS, win, { 'v2-cfged-apps': column });
      const stacked = column < 600;
      for (const [cell, role] of [[cells[0], 'combobox'], [cells[1], 'checkbox']] as const) {
        // What the user sees as the control's column: its label while stacked, else the header row.
        expect(getComputedStyle(label(cell)).display !== 'none', `${column}px column`).toBe(stacked);
        expect(label(cell).textContent).toBe(header(cell).textContent);
        const seen = (stacked ? label(cell) : header(cell)).textContent;
        expect(within(cell).getByRole(role, { name: `${seen}, ${app}` })).toBeTruthy();
      }
      sheet.remove();
    }
    document.body.classList.remove('v2');
    // The stacked label is hidden from screen readers: the name starts with it already.
    expect(cells.map((c) => label(c).getAttribute('aria-hidden'))).toEqual(['true', 'true']);
    // The word beside the box says its state, or why it can't change, as its description.
    const box = within(cells[1]).getByRole('checkbox');
    expect(document.getElementById(box.getAttribute('aria-describedby')!)!.textContent).toBe(box.matches(':disabled') ? 'Removed' : 'Shown');
  });
});
