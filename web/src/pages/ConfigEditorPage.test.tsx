// The configuration editor's System updates (Network section): the Headwind-era systemUpdateType (0..3) and its daily
// window (systemUpdateFrom / systemUpdateTo, "HH:MM") as the editor shows, counts, checks and saves them. Rendered
// through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Configuration } from '../api/configurations';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { chooseOption, selectValue } from '../test/select';

const LOAD = { timeout: 10_000 };

/** Configuration 7 ("Warehouse") with `config` on top, no apps, and 2 devices on it. Returns the saves (PUT bodies). */
function open(config: Partial<Configuration> = {}, route?: string) {
  const stored: Configuration = { id: 7, name: 'Warehouse', kioskMode: false, systemUpdateType: 0, extensions: {}, ...config };
  const puts: Record<string, unknown>[] = [];
  stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return { ...stored, ...body };
    }
    // After a save the console goes back to the list.
    if (p === '/private/configurations/search') return [stored];
    if (p === `/private/configurations/${stored.id}`) return stored;
    if (p === `/private/configurations/applications/${stored.id}`) return [];
    if (p.startsWith('/private/applications/search')) return [];
    if (p === '/plugin/main/private/available') return [];
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return [{ configurationId: stored.id, total: 2, inSync: 2, outOfSync: 0, unsupported: 0, neverSeen: 0 }];
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path: route ?? `/configurations/${stored.id}` });
  return puts;
}

const updates = () => screen.findByRole('combobox', { name: 'System updates' }, LOAD);
/** The Select's choices as its open list shows them; picking the current one closes it again. */
function choicesOf(select: HTMLElement) {
  fireEvent.click(select);
  const names = screen.getAllByRole('option').map((o) => o.textContent);
  fireEvent.click(document.querySelector<HTMLElement>('[role="option"][data-state="checked"]')!);
  return names;
}
const from = () => screen.getByLabelText<HTMLInputElement>('Window from');
const to = () => screen.getByLabelText<HTMLInputElement>('Window to');
/** Whether the row's control sits in a disabled fieldset (FieldRow `disabled`). */
const rowOff = (input: HTMLElement) => input.closest('fieldset')?.disabled === true;
const saveBar = () => screen.queryByRole('region', { name: 'Unsaved changes' });
const network = () => within(screen.getByRole('navigation', { name: 'Sections' })).getByRole('link', { name: /^Network/ });
const toastText = () =>
  Array.from(screen.getByRole('region', { name: 'Notifications' }).querySelectorAll('.toast'))
    .map((t) => t.textContent)
    .join(' | ');
const alertIn = (id: string) => within(document.getElementById(id)!).queryByRole('alert')?.textContent;

async function save() {
  const button = () => within(saveBar()!).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
  await waitFor(() => expect(button().disabled).toBe(false));
  fireEvent.click(button());
}

describe('configuration editor: System updates', () => {
  it('sits in Network with its four choices and no unset one, the window off until a daily window is chosen', async () => {
    open();
    const select = await updates();
    expect(select.closest('section')?.id).toBe('network');
    expect(choicesOf(select)).toEqual([
      'Device default', 'Install automatically', 'Install in a daily window', 'Postpone (up to 30 days)',
    ]);
    expect(selectValue(select)).toBe('0');
    expect(rowOff(from())).toBe(true);
    expect(rowOff(to())).toBe(true);

    chooseOption(select, { value: 2 });
    expect(rowOff(from())).toBe(false);
    expect(rowOff(to())).toBe(false);
    await settled();
  });

  it('counts the type and the window as changes, Discard puts them back, and saves 0..3 and HH:MM', async () => {
    const puts = open();
    chooseOption(await updates(), { value: 2 });
    fireEvent.change(from(), { target: { value: '22:00' } });
    fireEvent.change(to(), { target: { value: '04:00' } });
    expect(within(saveBar()!).getByText('3 unsaved changes')).toBeTruthy();
    expect(network().textContent).toContain('3 changed');

    fireEvent.click(within(saveBar()!).getByRole('button', { name: 'Discard' }));
    expect(selectValue(await updates())).toBe('0');
    expect(from().value).toBe('');
    expect(saveBar()).toBeNull();

    // A window across midnight is fine.
    chooseOption(await updates(), { value: 2 });
    fireEvent.change(from(), { target: { value: '22:00' } });
    fireEvent.change(to(), { target: { value: '04:00' } });
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: 2, systemUpdateFrom: '22:00', systemUpdateTo: '04:00' });
    await settled();
  });

  it.each([
    ['Device default', 0],
    ['Install automatically', 1],
    ['Postpone (up to 30 days)', 3],
  ])('saves %s as %i, keeping the stored window times as they are', async (_label, type) => {
    const puts = open({ systemUpdateType: 2, systemUpdateFrom: '01:00', systemUpdateTo: '05:00' });
    const select = await updates();
    expect(selectValue(select)).toBe('2');
    expect(from().value).toBe('01:00');
    chooseOption(select, { value: type });
    expect(rowOff(from())).toBe(true);
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: type, systemUpdateFrom: '01:00', systemUpdateTo: '05:00' });
    await settled();
  });

  it('refuses a daily window without both times, or with equal ones, until it is fixed', async () => {
    const puts = open();
    chooseOption(await updates(), { value: 2 });
    // Nothing is flagged before a save.
    expect(alertIn('network')).toBeUndefined();

    await save();
    await waitFor(() => expect(toastText()).toContain('Fix 1 problem before saving'));
    expect(toastText()).toContain('System updates: Set the time the daily window starts.');
    expect(alertIn('network')).toBe('Set the time the daily window starts.');
    expect(from().getAttribute('aria-invalid')).toBe('true');
    expect(network().textContent).toContain('1 problem');
    expect(document.activeElement).toBe(from());
    expect(puts).toHaveLength(0);

    // From then on the problem follows the edits.
    fireEvent.change(from(), { target: { value: '22:00' } });
    expect(alertIn('network')).toBe('Set the time the daily window ends.');
    expect(to().getAttribute('aria-invalid')).toBe('true');
    fireEvent.change(to(), { target: { value: '22:00' } });
    expect(alertIn('network')).toBe('Pick an end time different from the start.');
    await save();
    await waitFor(() => expect(toastText()).toContain('System updates: Pick an end time different from the start.'));
    expect(document.activeElement).toBe(to());
    expect(puts).toHaveLength(0);

    fireEvent.change(to(), { target: { value: '06:00' } });
    expect(alertIn('network')).toBeUndefined();
    expect(network().textContent).toContain('3 changed');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: 2, systemUpdateFrom: '22:00', systemUpdateTo: '06:00' });
    await settled();
  });

  const editDescription = () => {
    const description = screen.getByText('Description').closest('.v2-field')!.querySelector('textarea')!;
    fireEvent.change(description, { target: { value: 'Back room' } });
  };

  it.each([
    ['blank', '', ''],
    ['equal', '22:00', '22:00'],
    ['malformed', '25:00', '04:00'],
  ])('lets an unrelated edit through on a stored daily window with %s times', async (_label, from, to) => {
    const puts = open({ systemUpdateType: 2, systemUpdateFrom: from, systemUpdateTo: to });
    await updates();
    editDescription();
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: 2, systemUpdateFrom: from, systemUpdateTo: to, description: 'Back room' });
    await settled();
  });

  it.each([
    ['a daily window with blank times', { systemUpdateType: 2, systemUpdateFrom: '', systemUpdateTo: '' }, 'Set the time the daily window starts.'],
    ['an unknown type', { systemUpdateType: 5 }, 'Choose how devices install system updates.'],
  ])('checks a new configuration copied from one with %s: nothing is stored to compare with', async (_label, config, message) => {
    const puts = open(config, '/configurations/new?from=7');
    await updates();
    const create = screen.getByRole<HTMLButtonElement>('button', { name: 'Create configuration' });
    await waitFor(() => expect(create.disabled).toBe(false));
    fireEvent.click(create);
    await waitFor(() => expect(toastText()).toContain(`System updates: ${message}`));
    expect(puts).toHaveLength(0);
    await settled();
  });

  it('checks a stored daily window once the save changes it', async () => {
    const puts = open({ systemUpdateType: 2, systemUpdateFrom: '', systemUpdateTo: '' });
    await updates();
    fireEvent.change(from(), { target: { value: '22:00' } });
    await save();
    await waitFor(() => expect(toastText()).toContain('System updates: Set the time the daily window ends.'));
    expect(puts).toHaveLength(0);
    await settled();
  });

  it('shows a stored type it has no choice for as unknown, and keeps it on an unrelated edit', async () => {
    const puts = open({ systemUpdateType: 5 });
    const select = await updates();
    expect(selectValue(select)).toBe('5');
    expect(select.textContent).toContain('Unknown (5)');

    editDescription();
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: 5, description: 'Back room' });
    await settled();
  });

  it('can replace a stored type it has no choice for', async () => {
    const puts = open({ systemUpdateType: 5 });
    const select = await updates();
    chooseOption(select, { value: 0 });
    expect(selectValue(select)).toBe('0');
    expect(choicesOf(select)).not.toContain('Unknown (5)');
    await save();
    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0]).toMatchObject({ systemUpdateType: 0 });
    await settled();
  });
});
