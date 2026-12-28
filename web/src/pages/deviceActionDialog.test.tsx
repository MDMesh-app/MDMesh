// A remote action's dialog (ActionDialog) and tiles on the real device page: Escape asks before typed input is lost, a
// send that is running keeps the dialog open, and focus stays on what the user pressed while a command runs (busy
// buttons are pending, aria-disabled, not disabled), so it goes back to the tile that opened the dialog.
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi, usable } from '../test/console';
import { ActionDialog, TEMPLATE } from './DeviceDetailControl';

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
  await waitFor(() => expect(usable(opener)).toBe(true), LOAD);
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

  it('stays open when it was opened the moment the page shows', async () => {
    stubApi(api);
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    // Inside waitFor, the click comes right after the commit that adds the button, before React runs its effects.
    await waitFor(() => screen.getByRole('button', { name: 'Send alert' }).click(), LOAD);
    await settled();
    expect(screen.getByRole('dialog', { name: 'Send alert' })).toBeTruthy();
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

  it('stays open on Escape while sending; once sent, focus goes back to the tile, still pending for the nudge', async () => {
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
    const send = within(dialog).getByRole('button', { name: 'Send' });
    send.focus();
    fireEvent.click(send);
    await waitFor(() => expect(opener.getAttribute('aria-disabled')).toBe('true'), LOAD);
    // Pending, not disabled, so neither drops focus to the page body meanwhile.
    expect(opener.hasAttribute('disabled')).toBe(false);
    expect(send.getAttribute('aria-disabled')).toBe('true');
    expect(send.hasAttribute('disabled')).toBe(false);
    expect(document.activeElement).toBe(send);

    fireEvent.keyDown(dialog, { key: 'Escape' });
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.getByRole('dialog', { name: 'Send alert' })).toBeTruthy();
    // A send that can't be stopped offers no Discard.
    expect(screen.queryByRole('alertdialog')).toBeNull();

    // It closes once queued, while the tile is still pending for the nudge that follows: pending keeps it focusable,
    // so focus goes back to it.
    release();
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Send alert' })).toBeNull(), LOAD);
    await waitFor(() => expect(document.activeElement).toBe(opener));
    await settled();
  });

  it('keeps focus on a tile that sends at once (Ring) while it sends', async () => {
    const fetch = stubApi(api);
    const answer = fetch.getMockImplementation()!;
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/commands') && init?.method === 'POST') await held;
      return answer(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const card = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    const ring = card.getByRole('button', { name: 'Ring' });
    await waitFor(() => expect(usable(ring)).toBe(true), LOAD);
    ring.focus();
    fireEvent.click(ring);
    await waitFor(() => expect(ring.getAttribute('aria-disabled')).toBe('true'), LOAD);
    expect(ring.hasAttribute('disabled')).toBe(false);
    expect(document.activeElement).toBe(ring);
    release();
    await waitFor(() => expect(usable(ring)).toBe(true), LOAD);
    expect(document.activeElement).toBe(ring);
    await settled();
  });

  it('asks for confirmation before sending Lock from the device header', async () => {
    const sent: Array<{ type: string }> = [];
    stubApi((path, init) => {
      if (String(path).endsWith('/commands') && init?.method === 'POST') {
        sent.push(JSON.parse(String(init.body)));
        return { id: 42, status: 'pending' };
      }
      return api(path, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const bar = within(await screen.findByRole('toolbar', { name: 'Quick actions' }, LOAD));
    const lock = bar.getByRole('button', { name: 'Lock' });
    await waitFor(() => expect(usable(lock)).toBe(true), LOAD);

    fireEvent.click(lock);
    const dialog = await screen.findByRole('alertdialog', { name: 'Lock device?' }, LOAD);
    expect(sent).toEqual([]);

    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog', { name: 'Lock device?' })).toBeNull());
    expect(sent).toEqual([]);

    fireEvent.click(lock);
    const confirmDialog = await screen.findByRole('alertdialog', { name: 'Lock device?' }, LOAD);
    fireEvent.click(within(confirmDialog).getByRole('button', { name: 'Lock' }));
    await waitFor(() => expect(sent).toHaveLength(1), LOAD);
    expect(sent[0].type).toBe('device.lock');
    await settled();
  });

  it('asks for confirmation before sending Exit kiosk from Remote actions', async () => {
    const sent: Array<{ type: string }> = [];
    stubApi((path, init) => {
      if (String(path).endsWith('/commands') && init?.method === 'POST') {
        sent.push(JSON.parse(String(init.body)));
        return { id: 43, status: 'pending' };
      }
      return api(path, init);
    });
    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const card = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    const exitKiosk = card.getByRole('button', { name: 'Exit kiosk' });
    await waitFor(() => expect(usable(exitKiosk)).toBe(true), LOAD);

    fireEvent.click(exitKiosk);
    const dialog = await screen.findByRole('alertdialog', { name: 'Exit kiosk mode?' }, LOAD);
    expect(sent).toEqual([]);

    fireEvent.click(within(dialog).getByRole('button', { name: 'Exit kiosk' }));
    await waitFor(() => expect(sent).toHaveLength(1), LOAD);
    expect(sent[0].type).toBe('kiosk.exit');
    await settled();
  });

  it('formats titleMessage when the active locale translates the dialog title', () => {
    render(
      <IntlProvider locale="en-XA" defaultLocale="en" messages={{ 'device.action.exitKiosk.title': '[Éxîţ kîöşk möđé?]' }}>
        <ActionDialog
          open
          template={TEMPLATE['kiosk-exit']}
          device={DEVICE}
          busy={false}
          onCancel={() => undefined}
          onSend={() => undefined}
        />
      </IntlProvider>,
    );
    expect(screen.getByRole('alertdialog', { name: '[Éxîţ kîöşk möđé?]' })).toBeTruthy();
    expect(screen.queryByRole('alertdialog', { name: 'Exit kiosk mode?' })).toBeNull();
  });

  it('guards Cancel ring in Remote actions against duplicate cancel requests and marks it pending while in flight', async () => {
    let cancelCalls = 0;
    let releaseCancel!: () => void;
    let ringCancelled = false;
    const fetch = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname;
      if (p.endsWith('/commands') && (!init?.method || init.method === 'GET')) {
        return ringCancelled
          ? [{ id: 77, type: 'device.ring', status: 'cancelled', createdAt: Date.now() - 5_000 }]
          : [{ id: 77, type: 'device.ring', status: 'pending', createdAt: Date.now() - 5_000 }];
      }
      return api(path, init);
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (String(input).includes('/commands/77/cancel') && init?.method === 'POST') {
        cancelCalls += 1;
        return new Promise<Response>((resolve) => {
          releaseCancel = () => {
            ringCancelled = true;
            resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: null }), { status: 200 }));
          };
        });
      }
      return base(input, init);
    });

    renderInConsole(<AppRoutes />, { path: '/devices/WH-1' });
    const card = within(await screen.findByRole('region', { name: 'Remote actions' }, LOAD));
    const cancelBtn = await card.findByRole('button', { name: 'Cancel ring' }, LOAD);
    await waitFor(() => expect(usable(cancelBtn)).toBe(true), LOAD);

    // Double-clicking sends only one cancel request and sets aria-disabled (pending) immediately.
    fireEvent.click(cancelBtn);
    fireEvent.click(cancelBtn);
    expect(cancelCalls).toBe(1);
    expect(cancelBtn.getAttribute('aria-disabled')).toBe('true');

    releaseCancel();
    await waitFor(() => expect(card.queryByRole('button', { name: 'Cancel ring' })).toBeNull(), LOAD);
    await settled();
  });
});
