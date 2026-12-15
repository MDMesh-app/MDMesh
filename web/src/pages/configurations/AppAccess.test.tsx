// The configuration editor's app access list: adding any app by package name (also one that isn't in the Library),
// its three states, the Play Store warnings, and that the edits are saved as the server expects and counted as one
// change. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../../App';
import { chooseOption, selectValue } from '../../test/select';
import { renderInConsole, settled, stubApi } from '../../test/console';

const CHROME = { id: 1, name: 'Chrome', pkg: 'com.android.chrome', version: '1.0', action: 1, showIcon: true, usedVersionId: 101, remove: false };

/** Configuration 7 (or the locked seed 1) with Chrome assigned, and `configuration` on top; its saves are `puts`. */
function open(configuration: Record<string, unknown> = {}, id = 7) {
  const puts: Array<Record<string, unknown>> = [];
  stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return body;
    }
    if (p === `/private/configurations/${id}`) {
      return { id, name: id === 7 ? 'Warehouse' : 'Managed Launcher', kioskMode: false, extensions: {}, ...configuration };
    }
    if (p === `/private/configurations/applications/${id}`) return [{ ...CHROME, selected: true }];
    if (p === '/private/configurations/search') return [];
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return [{ configurationId: id, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/configurations/${id}` });
  return { puts };
}

const rule = (packageName: string, state: string) => ({ packageName, state });
const input = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Package name' });
const addButton = () => screen.getByRole('button', { name: 'Add' });
const stateOf = (app: string) => screen.getByRole('combobox', { name: `Access for ${app}` });
const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });
/** The editor with its assigned apps loaded (their names label the list's rows). */
const loaded = () => screen.findByRole('combobox', { name: 'What happens to Chrome' });
/** The listed apps' rows (the empty list is one row of text). */
const rows = () => [...document.querySelectorAll('.v2-cfged-access tbody tr')].filter((r) => r.querySelector('.v2-cfged-app__pkg'));

const type = (value: string) => fireEvent.change(input(), { target: { value } });
const add = (value: string) => {
  type(value);
  fireEvent.click(addButton());
};

async function save() {
  const button = within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
  await waitFor(() => expect(button.disabled).toBe(false));
  fireEvent.click(button);
}

describe('app access', () => {
  it('adds an app that is not in the Library as Hidden, and saves it', async () => {
    const { puts } = open();
    await loaded();
    expect(screen.getByText('No apps are listed.')).toBeTruthy();
    add('com.google.android.youtube');
    expect(selectValue(stateOf('com.google.android.youtube'))).toBe('hidden');
    expect(input().value).toBe('');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess).toEqual([rule('com.google.android.youtube', 'hidden')]);
    await settled();
  });

  it('shows the name of an assigned app, and only the package of any other', async () => {
    open({ managedAppAccess: [rule('com.android.chrome', 'hidden'), rule('com.google.android.youtube', 'hidden')] });
    await loaded();
    const [chrome, youtube] = rows();
    expect(chrome.textContent).toContain('Chrome');
    expect(chrome.textContent).toContain('com.android.chrome');
    expect(youtube.querySelector('.v2-cfged-app__name')).toBeNull();
    expect(youtube.textContent).toContain('com.google.android.youtube');
    await settled();
  });

  it('changes a state with the select, and saves it', async () => {
    const { puts } = open({ managedAppAccess: [rule('com.android.chrome', 'hidden')] });
    await loaded();
    chooseOption(stateOf('Chrome'), 'Suspended');
    expect(selectValue(stateOf('Chrome'))).toBe('suspended');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess).toEqual([rule('com.android.chrome', 'suspended')]);
    await settled();
  });

  it('offers Allowed, and keeps the app on the list', async () => {
    const { puts } = open({ managedAppAccess: [rule('com.android.chrome', 'hidden')] });
    await loaded();
    chooseOption(stateOf('Chrome'), 'Allowed');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess).toEqual([rule('com.android.chrome', 'allowed')]);
    await settled();
  });

  it('trims the name, and Enter adds it like the button', async () => {
    open();
    await loaded();
    type('  com.example.kiosk  ');
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(rows().map((r) => r.querySelector('.v2-cfged-app__pkg')?.textContent)).toEqual(['com.example.kiosk']);
    await settled();
  });

  it('refuses a name that is not a package name, with the reason, and adds nothing', async () => {
    open();
    await loaded();
    for (const bad of ['', '   ', 'chrome', 'com..chrome', 'com.1chrome', '1com.chrome', 'com.chrome app', 'com.chrome.', `a.${'b'.repeat(254)}`]) {
      add(bad);
      expect(screen.getByText('Enter a package name, such as com.android.chrome.'), bad).toBeTruthy();
      expect(rows()).toHaveLength(0);
    }
    expect(saveBar()).toBeNull();
    // A name as long as the server takes is fine.
    add(`a.${'b'.repeat(253)}`);
    expect(rows()).toHaveLength(1);
    await settled();
  });

  it('refuses an app already on the list, whatever its state, and clears the message when typing goes on', async () => {
    open({ managedAppAccess: [rule('com.android.chrome', 'allowed')] });
    await loaded();
    add('com.android.chrome');
    expect(screen.getByText('This app is already on the list.')).toBeTruthy();
    expect(rows()).toHaveLength(1);
    type('com.android.chrom');
    expect(screen.queryByText('This app is already on the list.')).toBeNull();
    await settled();
  });

  it('removes an app, and saves the empty list', async () => {
    const { puts } = open({ managedAppAccess: [rule('com.android.chrome', 'hidden')] });
    await loaded();
    fireEvent.click(screen.getByRole('button', { name: 'Remove Chrome from the list' }));
    expect(rows()).toHaveLength(0);
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess).toEqual([]);
    await settled();
  });

  it('counts the list as one change on the Apps card, however many apps change', async () => {
    open({ managedAppAccess: [rule('com.android.chrome', 'hidden')] });
    await loaded();
    expect(saveBar()).toBeNull();
    add('com.example.one');
    add('com.example.two');
    chooseOption(stateOf('Chrome'), 'Suspended');
    expect(saveBar()?.textContent).toContain('1 unsaved change');
    expect(screen.getByText('1 changed')).toBeTruthy();
    await settled();
  });

  it('leaves nothing to save once a rule is set back to what it was, in any order', async () => {
    open({ managedAppAccess: [rule('com.android.chrome', 'hidden'), rule('com.example.b', 'suspended')] });
    await loaded();
    chooseOption(stateOf('Chrome'), 'Suspended');
    expect(saveBar()).not.toBeNull();
    chooseOption(stateOf('Chrome'), 'Hidden');
    await waitFor(() => expect(saveBar()).toBeNull());

    fireEvent.click(screen.getByRole('button', { name: 'Remove com.example.b from the list' }));
    expect(saveBar()).not.toBeNull();
    add('com.example.b');
    chooseOption(stateOf('com.example.b'), 'Suspended');
    await waitFor(() => expect(saveBar()).toBeNull());
    await settled();
  });

  it('saves without the list changing nothing when it was not touched', async () => {
    const { puts } = open();
    await loaded();
    fireEvent.change(screen.getByRole('textbox', { name: 'Name' }), { target: { value: 'Warehouse 2' } });
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess ?? []).toEqual([]);
    await settled();
  });

  it('shows no controls on a locked configuration', async () => {
    open({ managedAppAccess: [rule('com.android.chrome', 'hidden')] }, 1);
    await loaded();
    expect(screen.queryByRole('textbox', { name: 'Package name' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Add' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Remove Chrome from the list' })).toBeNull();
    expect(stateOf('Chrome').hasAttribute('disabled') || stateOf('Chrome').getAttribute('aria-disabled') === 'true').toBe(true);
    await settled();
  });
});

describe('app access: the Play Store', () => {
  const HIDDEN = /With the Play Store hidden, apps from it stop updating/;
  const SUSPENDED = /Most devices with Google Play refuse to suspend the Play Store/;

  it('warns for Hidden, then for Suspended, and not for Allowed, and still saves', async () => {
    const { puts } = open();
    await loaded();
    add('com.android.vending');
    expect(screen.getByText(HIDDEN)).toBeTruthy();
    expect(screen.queryByText(SUSPENDED)).toBeNull();

    chooseOption(stateOf('com.android.vending'), 'Suspended');
    expect(screen.getByText(SUSPENDED)).toBeTruthy();
    expect(screen.queryByText(HIDDEN)).toBeNull();

    chooseOption(stateOf('com.android.vending'), 'Allowed');
    expect(screen.queryByText(HIDDEN)).toBeNull();
    expect(screen.queryByText(SUSPENDED)).toBeNull();

    chooseOption(stateOf('com.android.vending'), 'Suspended');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].managedAppAccess).toEqual([rule('com.android.vending', 'suspended')]);
    await settled();
  });

  it('does not warn for another app, hidden or suspended, and the warning goes with the app', async () => {
    open({ managedAppAccess: [rule('com.android.vending', 'hidden')] });
    await loaded();
    expect(screen.getByText(HIDDEN)).toBeTruthy();
    add('com.example.other');
    chooseOption(stateOf('com.example.other'), 'Suspended');
    expect(screen.getAllByText(HIDDEN)).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: 'Remove com.android.vending from the list' }));
    expect(screen.queryByText(HIDDEN)).toBeNull();
    expect(screen.queryByText(SUSPENDED)).toBeNull();
    await settled();
  });

  it('warns on a locked configuration too, where nothing can be changed', async () => {
    open({ managedAppAccess: [rule('com.android.vending', 'suspended')] }, 1);
    await loaded();
    expect(screen.getByText(SUSPENDED)).toBeTruthy();
    await settled();
  });
});
