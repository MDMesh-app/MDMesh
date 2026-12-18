// A remote action's dialog (ActionDialog) on the real device page: Escape asks before typed input is lost, a send that
// is running keeps the dialog open, and focus never falls to the page body when it closes.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

const LOAD = { timeout: 10_000 };
const DEVICE = { id: 1, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

function api(path: string, init?: RequestInit): unknown {
  const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
  if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: { 3: { id: 3, name: 'Warehouse' } } };
  if (p === '/devices/number/WH-1') return DEVICE;
  if (p === '/configurations/3') return { id: 3, name: 'Warehouse', kioskMode: false };
  if (p.endsWith('/state')) return { screenOn: true, locked: false, kioskActive: false };
  if (p.endsWith('/commands') && init?.method === 'POST') return { id: 42, status: 'pending' };
  if (p.endsWith('/events') || p.endsWith('/locations') || p.endsWith('/commands')) return [];
  return null;
}

afterEach(() => vi.restoreAllMocks());

/** Opens Send alert from Remote actions; returns its opener and dialog. */
async function openAlert() {
  const card = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
  const opener = card.getByRole('button', { name: 'Send alert' });
  await waitFor(() => expect(opener.hasAttribute('disabled')).toBe(false), LOAD);
  opener.focus();
  fireEvent.click(opener);
  const dialog = await screen.findByRole('dialog', { name: 'Send alert' }, LOAD);
  return { opener, dialog };
}

describe('a remote action’s dialog', () => {
  it('asks before Escape drops what was typed, and keeps it on Keep editing', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const { dialog } = await openAlert();
    const message = within(dialog).getByLabelText('Message');
    fireEvent.change(message, { target: { value: 'Please return to the desk' } });
    fireEvent.keyDown(message, { key: 'Escape' });

    const ask = await screen.findByRole('alertdialog', { name: 'Discard changes?' });
    fireEvent.click(within(ask).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByRole('dialog', { name: 'Send alert' })).toBeTruthy();
    expect((within(dialog).getByLabelText('Message') as HTMLInputElement).value).toBe('Please return to the desk');
    await settled();
  });

  it('closes on Escape at once when nothing was typed', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const { opener, dialog } = await openAlert();
    fireEvent.keyDown(dialog, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Send alert' })).toBeNull());
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await waitFor(() => expect(document.activeElement).toBe(opener));
    await settled();
  });

  it('stays open on Escape while sending; once sent, focus goes to the main region, not the page body', async () => {
    const fetch = stubApi(api);
    const answer = fetch.getMockImplementation()!;
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/commands') && init?.method === 'POST') await held;
      return answer(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const { opener, dialog } = await openAlert();
    fireEvent.change(within(dialog).getByLabelText('Message'), { target: { value: 'Back in five' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Send' }));
    await waitFor(() => expect(opener.hasAttribute('disabled')).toBe(true), LOAD);

    fireEvent.keyDown(dialog, { key: 'Escape' });
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.getByRole('dialog', { name: 'Send alert' })).toBeTruthy();
    // A send that can't be stopped offers no Discard.
    expect(screen.queryByRole('alertdialog')).toBeNull();

    // It closes once queued, while its button is still greyed out for the nudge that follows: focus can't go back to
    // it (ui/focusPlace).
    release();
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Send alert' })).toBeNull(), LOAD);
    expect(document.activeElement).toBe(document.getElementById('v2-main'));
    await settled();
  });
});
