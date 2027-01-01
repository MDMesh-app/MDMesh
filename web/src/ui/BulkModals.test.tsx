// Bulk Return to configured kiosk sends one `kiosk.enter` that the server fills in per device, and only for the
// devices whose configuration has a kiosk: the groups the dialog lists as skipped are not sent.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { ChangeConfigurationModal, RunActionModal } from './BulkModals';
import { ToastProvider } from './toast';
import { UndoProvider } from './UndoBar';

afterEach(() => vi.restoreAllMocks());

const DEVICES = [
  { id: 1, configurationId: 3 },
  { id: 2, configurationId: 3 },
  { id: 3, configurationId: 4 },
  { id: 4 },
];

describe('bulk Return to configured kiosk', () => {
  it('sends one configured kiosk.enter to the devices whose configuration has a kiosk', async () => {
    const sent: unknown[] = [];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/configurations/search') {
        return [
          { id: 3, name: 'Lobby', kioskMode: true },
          { id: 4, name: 'Office', kioskMode: false },
        ];
      }
      if (p === '/private/configurations/applications/3') {
        return [{ id: 1, name: 'Player', pkg: 'com.acme.player', action: 1, selected: true }];
      }
      if (p === '/private/agent/v1/bulk/commands') {
        sent.push(JSON.parse(String(init?.body)));
        return { queued: 1, skipped: [2] }; // the server skips one it can't build a kiosk for
      }
      return null;
    });
    render(
      <ToastProvider>
        <RunActionModal deviceIds={[1, 2, 3, 4]} devices={DEVICES} onClose={() => undefined} onDone={() => undefined} />
      </ToastProvider>,
    );

    fireEvent.click(await screen.findByRole('button', { name: /^Return to configured kiosk/ }));
    const list = await screen.findByRole('list', { name: 'By configuration' });
    expect(within(list).getByText(/kiosk mode is off/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Return 2 devices to configured kiosk' }));

    expect(await screen.findByText('Queued for 1 device (3 skipped).')).toBeTruthy();
    expect((await toast())?.className).toContain('warn');
    await settled();
    expect(sent).toEqual([{ deviceIds: [1, 2], command: { type: 'kiosk.enter', payload: '{"configured":true}' } }]);
  });

  it('says a refusal in words, as one sentence', async () => {
    const fetch = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/configurations/search') return [{ id: 3, name: 'Lobby', kioskMode: true }];
      if (p === '/private/configurations/applications/3') {
        return [{ id: 1, name: 'Player', pkg: 'com.acme.player', action: 1, selected: true }];
      }
      return null;
    });
    const ok = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) =>
      String(input).endsWith('/bulk/commands')
        ? new Response(JSON.stringify({ status: 'ERROR', message: 'error.permission.denied', data: null }))
        : ok(input, init),
    );
    render(
      <ToastProvider>
        <RunActionModal deviceIds={[1]} devices={[{ id: 1, configurationId: 3 }]} onClose={() => undefined} onDone={() => undefined} />
      </ToastProvider>,
    );

    fireEvent.click(await screen.findByRole('button', { name: /^Return to configured kiosk/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Return 1 device to configured kiosk' }));
    const alert = await screen.findByText(/Couldn’t queue the command/);
    await settled();
    expect(alert.textContent).toBe('Couldn’t queue the command: You don’t have permission to do this.');
  });
});

/** The bulk dialog, with `api` answering its calls; the toast it leaves. */
function openBulk(api: (p: string, init?: RequestInit) => unknown) {
  const fetch = stubApi((path, init) => api(new URL(path, 'http://console').pathname.replace('/rest', ''), init));
  render(
    <ToastProvider>
      <RunActionModal deviceIds={[1, 2, 3, 4]} devices={DEVICES} onClose={() => undefined} onDone={() => undefined} />
    </ToastProvider>,
  );
  return fetch;
}

const toast = async () => (await screen.findByRole('region', { name: 'Notifications' })).querySelector('.toast');

describe('bulk results say what happened', () => {
  it('is red, not green, when the server skipped every device', async () => {
    openBulk((p) => (p === '/private/agent/v1/bulk/commands' ? { queued: 0, skipped: [1, 2, 3, 4] } : null));
    fireEvent.click(await screen.findByRole('button', { name: /^Lock\b/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Lock 4 devices' }));
    expect(await screen.findByText('Queued for 0 devices (4 skipped).')).toBeTruthy();
    const t = await toast();
    expect(t?.className).toContain('err');
    expect(t?.textContent).toContain('Lock: nothing queued');
    await settled();
  });

  it('is amber when the server skipped some devices', async () => {
    openBulk((p) => (p === '/private/agent/v1/bulk/commands' ? { queued: 3, skipped: [4] } : null));
    fireEvent.click(await screen.findByRole('button', { name: /^Lock\b/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Lock 4 devices' }));
    expect(await screen.findByText('Queued for 3 devices (1 skipped).')).toBeTruthy();
    expect((await toast())?.className).toContain('warn');
    await settled();
  });

  it('is amber, and says why, when some devices don’t report they can run it yet', async () => {
    openBulk((p) => (p === '/private/agent/v1/bulk/commands' ? { queued: 4, skipped: [], withoutCapability: [3, 4] } : null));
    fireEvent.click(await screen.findByRole('button', { name: /^Lock\b/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Lock 4 devices' }));
    const t = (await screen.findByText(/^Queued for 4 devices\./)).closest('.toast');
    expect(t?.className).toContain('warn');
    expect(t?.textContent).toContain('2 devices’ agents don’t report that they can do this yet.');
    await settled();
  });

  it('is red when Install reaches no device', async () => {
    openBulk((p) => {
      if (p === '/private/applications/search') return [{ id: 1, name: 'Player', pkg: 'com.acme.player', url: 'https://cdn.example.com/p.apk' }];
      if (p === '/private/agent/v1/bulk/commands') return { queued: 0, skipped: [1, 2, 3, 4] };
      return null;
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Install app/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Player' }));
    expect(await screen.findByText('Player → 0 devices (4 skipped).')).toBeTruthy();
    const t = await toast();
    expect(t?.className).toContain('err');
    expect(t?.textContent).toContain('Install: nothing queued');
    await settled();
  });

  it('a Custom kiosk that stops part-way counts every device once: queued, skipped and not sent', async () => {
    let calls = 0;
    const fetch = openBulk((p) => {
      if (p === '/private/applications/search') return [{ id: 1, name: 'Player', pkg: 'com.acme.player' }];
      if (p === '/private/configurations/search') return [{ id: 3, name: 'Lobby' }, { id: 4, name: 'Office' }];
      if (p === '/private/agent/v1/bulk/commands') return { queued: 1, skipped: [2] }; // the first configuration's
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      // The first configuration's devices get it; the second request is refused.
      if (String(input).endsWith('/bulk/commands') && ++calls === 2) {
        return new Response(JSON.stringify({ status: 'ERROR', message: 'Session expired', data: null }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        });
      }
      return base(input, init);
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Custom kiosk/ }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Player/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Enter kiosk on 4 devices' }));

    const t = await waitFor(async () => {
      const el = await toast();
      expect(el).toBeTruthy();
      return el!;
    });
    expect(t.className).toContain('warn');
    expect(t.textContent).toContain('Custom kiosk queued');
    expect(t.textContent).toContain('Queued for 1 device (1 skipped); not sent to 2 devices: Session expired.');
    await settled();
  });

  it.each([
    ['no answer came', () => Promise.reject(new TypeError('Failed to fetch')), 'The server can’t be reached.'],
    ['a proxy answered 502', () => Promise.resolve(new Response('Bad Gateway', { status: 502 })), 'The server can’t be reached.'],
  ])('a Custom kiosk whose answer is lost (%s) counts that request’s devices as unconfirmed, not as not sent', async (_, lost, reason) => {
    let calls = 0;
    const fetch = openBulk((p) => {
      if (p === '/private/applications/search') return [{ id: 1, name: 'Player', pkg: 'com.acme.player' }];
      if (p === '/private/configurations/search') return [{ id: 3, name: 'Lobby' }, { id: 4, name: 'Office' }];
      if (p === '/private/agent/v1/bulk/commands') return { queued: 1, skipped: [2] }; // the first configuration's
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      // The second request may have reached the server, but no answer came back.
      if (String(input).endsWith('/bulk/commands') && ++calls === 2) return lost();
      return base(input, init);
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Custom kiosk/ }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Player/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Enter kiosk on 4 devices' }));

    const t = await waitFor(async () => {
      const el = await toast();
      expect(el).toBeTruthy();
      return el!;
    });
    expect(t.className).toContain('warn');
    // Device 3's request may have queued; device 4's (the third request) was never made.
    expect(t.textContent).toContain(
      `Queued for 1 device (1 skipped); unconfirmed for 1 device, which may have it already; not sent to 1 device: ${reason}`,
    );
    await settled();
  });

  it('a Custom kiosk sent to every configuration is amber when the server skipped a device', async () => {
    openBulk((p, init) => {
      if (p === '/private/applications/search') return [{ id: 1, name: 'Player', pkg: 'com.acme.player' }];
      if (p === '/private/configurations/search') return [{ id: 3, name: 'Lobby' }, { id: 4, name: 'Office' }];
      if (p === '/private/agent/v1/bulk/commands') {
        const ids: number[] = JSON.parse(String(init?.body)).deviceIds;
        return { queued: ids.filter((id) => id !== 2).length, skipped: ids.filter((id) => id === 2) };
      }
      return null;
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Custom kiosk/ }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Player/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Enter kiosk on 4 devices' }));

    expect(await screen.findByText('Queued for 3 devices (1 skipped).')).toBeTruthy();
    expect((await toast())?.className).toContain('warn');
    await settled();
  });
});

describe('bulk Run action with unsaved input', () => {
  it('still asks on Escape after Back from a Custom kiosk with apps picked (the picks are kept)', async () => {
    openBulk((p) => (p === '/private/applications/search' ? [{ id: 1, name: 'Player', pkg: 'com.acme.player' }] : null));
    fireEvent.click(await screen.findByRole('button', { name: /^Custom kiosk/ }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Player/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    await screen.findByRole('button', { name: /^Custom kiosk/ });

    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    expect(await screen.findByRole('alertdialog', { name: 'Discard changes?' })).toBeTruthy();
    await settled();
  });
});

describe('a disabled send button says why', () => {
  const reason = (button: HTMLElement) => document.getElementById(button.getAttribute('aria-describedby') ?? '')?.textContent;

  it('a Custom kiosk asks for an app first, then sends', async () => {
    openBulk((p) => {
      if (p === '/private/applications/search') return [{ id: 1, name: 'Player', pkg: 'com.acme.player' }];
      if (p === '/private/configurations/search') return [{ id: 3, name: 'Lobby' }];
      return null;
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Custom kiosk/ }));
    const send = await screen.findByRole('button', { name: 'Enter kiosk on 4 devices' });
    expect(send).toHaveProperty('disabled', true);
    expect(reason(send)).toBe('Pick at least one app.');
    fireEvent.click(await screen.findByRole('checkbox', { name: /Player/ }));
    expect(send).toHaveProperty('disabled', false);
    expect(send.hasAttribute('aria-describedby')).toBe(false);
    await settled();
  });

  it('Return to configured kiosk says none of the devices has one', async () => {
    openBulk((p) => (p === '/private/configurations/search' ? [{ id: 3, name: 'Lobby', kioskMode: false }] : null));
    fireEvent.click(await screen.findByRole('button', { name: /^Return to configured kiosk/ }));
    await screen.findByRole('list', { name: 'By configuration' });
    const send = screen.getByRole('button', { name: 'Return 0 devices to configured kiosk' });
    expect(send).toHaveProperty('disabled', true);
    expect(reason(send)).toBe('None of these devices has a kiosk in its configuration.');
    await settled();
  });

  it('Return to configured kiosk claims no count while the configurations load or fail', async () => {
    const fetch = openBulk(() => null);
    // The configurations answer only when the test says so, and then with an error
    const original = fetch.getMockImplementation()!;
    let answer = () => undefined as void;
    fetch.mockImplementation((input, init) =>
      String(input).includes('/configurations/search')
        ? new Promise<Response>((resolve) => {
            answer = () =>
              resolve(new Response(JSON.stringify({ status: 'ERROR', message: 'Database unavailable', data: null })));
          })
        : original(input, init),
    );
    fireEvent.click(await screen.findByRole('button', { name: /^Return to configured kiosk/ }));
    await screen.findByRole('heading', { name: 'Return to configured kiosk?' });
    const send = screen.getByRole('button', { name: 'Return to configured kiosk' });
    expect(send).toHaveProperty('disabled', true);
    expect(reason(send)).toBe('Loading the configurations’ kiosks.');
    answer();
    await screen.findByRole('button', { name: /Retry/ });
    expect(reason(screen.getByRole('button', { name: 'Return to configured kiosk' }))).toBe(
      'The configurations’ kiosks couldn’t be loaded.',
    );
    await settled();
  });
});

describe('bulk Install app', () => {
  it('sends the latest version’s version code, not its row id', async () => {
    const sent: { command: { type: string; payload: string } }[] = [];
    openBulk((p, init) => {
      if (p === '/private/applications/search') {
        // latestVersion is the applicationVersions row; versionCode is that version's own number.
        return [{ id: 1, name: 'Player', pkg: 'com.acme.player', url: 'https://cdn.example.com/p.apk', latestVersion: 9, versionCode: 1200 }];
      }
      if (p === '/private/agent/v1/bulk/commands') {
        sent.push(JSON.parse(String(init?.body)));
        return { queued: 4, skipped: [] };
      }
      return null;
    });
    fireEvent.click(await screen.findByRole('button', { name: /^Install app/ }));
    const player = await screen.findByRole('button', { name: 'Player' });
    // An app's name is typed by someone: its button wraps rather than widening the dialog.
    expect(player.classList.contains('v2-btn--wrap')).toBe(true);
    fireEvent.click(player);
    expect(await screen.findByText('Player → 4 devices.')).toBeTruthy();
    await settled();
    expect(sent.map((b) => [b.command.type, JSON.parse(b.command.payload).versionCode])).toEqual([['app.install', 1200]]);
  });
});

describe('disruptive bulk actions ask before queueing', () => {
  it.each([
    ['Lock', 'Lock device?', 'Lock 4 devices', 'device.lock'],
    ['Exit kiosk', 'Exit kiosk mode?', 'Exit kiosk 4 devices', 'kiosk.exit'],
  ])('%s shows the target count and waits for confirmation before queueing', async (label, title, confirmLabel, commandType) => {
    const sent: Array<{ deviceIds: number[]; command: { type: string } }> = [];
    openBulk((p, init) => {
      if (p === '/private/agent/v1/bulk/commands') {
        sent.push(JSON.parse(String(init?.body)));
        return { queued: 4, skipped: [] };
      }
      return null;
    });

    const tilePattern = new RegExp(`^${label}\\b`);
    fireEvent.click(await screen.findByRole('button', { name: tilePattern }));
    const dialog = await screen.findByRole('dialog', { name: title });
    expect(dialog.textContent).toContain('This will run on 4 devices.');
    expect(sent).toEqual([]);

    // Backing out queues nothing.
    fireEvent.click(within(dialog).getByRole('button', { name: 'Back' }));
    expect(await screen.findByRole('button', { name: tilePattern })).toBeTruthy();
    expect(sent).toEqual([]);

    // Confirming queues the bulk command.
    fireEvent.click(screen.getByRole('button', { name: tilePattern }));
    fireEvent.click(await screen.findByRole('button', { name: confirmLabel }));
    expect(await screen.findByText('Queued for 4 devices.')).toBeTruthy();
    await settled();
    expect(sent).toHaveLength(1);
    expect(sent[0].deviceIds).toEqual([1, 2, 3, 4]);
    expect(sent[0].command.type).toBe(commandType);
  });

  it('queues a parameterless safe action (Ring) immediately with no confirmation step', async () => {
    const sent: Array<{ command: { type: string } }> = [];
    openBulk((p, init) => {
      if (p === '/private/agent/v1/bulk/commands') {
        sent.push(JSON.parse(String(init?.body)));
        return { queued: 4, skipped: [] };
      }
      return null;
    });

    fireEvent.click(await screen.findByRole('button', { name: /^Ring\b/ }));
    expect(await screen.findByText('Queued for 4 devices.')).toBeTruthy();
    await settled();
    expect(sent.map((s) => s.command.type)).toEqual(['device.ring']);
  });

  it('groups RunActionModal into semantic icon-led sections including Stop ringing', async () => {
    openBulk(() => null);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Notify & Locate')).toBeTruthy();
    expect(within(dialog).getByText('Kiosk')).toBeTruthy();
    expect(within(dialog).getByText('Apps & Connectivity')).toBeTruthy();
    expect(within(dialog).getByText('Power & Security')).toBeTruthy();
    const stopBtn = within(dialog).getByRole('button', { name: /^Stop ringing/ });
    expect(stopBtn.querySelector('svg')).toBeTruthy();
    // WCAG 2.5.3: ActionPickerTile must not set aria-label overriding its visible description text.
    expect(stopBtn.hasAttribute('aria-label')).toBe(false);
    const lockBtn = within(dialog).getByRole('button', { name: /^Lock\b/ });
    expect(lockBtn.className).toContain('is-danger');
    expect(lockBtn.querySelector('svg')).toBeTruthy();
  });
});

describe('ChangeConfigurationModal blast-radius confirmation and UndoBar revert', () => {
  it('requires blast-radius review for multiple devices and reverts prior configurations on Undo (handling null safely)', async () => {
    const bulkCalls: Array<{ ids: number[]; configurationId: number }> = [];
    stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/devices' && init?.method === 'PUT') {
        bulkCalls.push(JSON.parse(String(init.body)));
        return null;
      }
      return null;
    });

    const onDone = vi.fn();
    render(
      <ToastProvider>
        <UndoProvider>
          <ChangeConfigurationModal
            open
            ids={[1, 2, 3]}
            devices={[
              { id: 1, configurationId: 10 },
              { id: 2, configurationId: 11 },
              { id: 3, configurationId: null },
            ]}
            configurations={[
              { id: 10, name: 'Lobby' },
              { id: 11, name: 'Warehouse' },
              { id: 12, name: 'Kiosk Ops' },
            ]}
            onClose={() => undefined}
            onDone={onDone}
          />
        </UndoProvider>
      </ToastProvider>,
    );

    const dialog = await screen.findByRole('dialog', { name: 'Change configuration' });
    fireEvent.click(within(dialog).getByRole('combobox', { name: 'Configuration' }));
    fireEvent.click(await screen.findByRole('option', { name: 'Kiosk Ops' }));

    // Step 1 shows Review move (not immediate commit).
    fireEvent.click(within(dialog).getByRole('button', { name: 'Review move' }));
    expect(bulkCalls).toEqual([]);
    expect(dialog.textContent).toContain('Move 3 devices to Kiosk Ops');
    expect(dialog.textContent).toContain('Unassigned · 1 device → Kiosk Ops');

    // Step 2 commits the move and opens UndoBar.
    fireEvent.click(within(dialog).getByRole('button', { name: 'Move 3 devices' }));
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    expect(bulkCalls).toEqual([{ ids: [1, 2, 3], configurationId: 12 }]);

    // Clicking Undo restores the 2 previously-assigned devices to their original configurations (and skips null safely).
    const undoBtn = await screen.findByRole('button', { name: 'Undo' });
    fireEvent.click(undoBtn);
    await waitFor(() => expect(bulkCalls).toHaveLength(3));
    expect(bulkCalls.slice(1)).toEqual([
      { ids: [1], configurationId: 10 },
      { ids: [2], configurationId: 11 },
    ]);
    await settled();
  });

  it('refreshes onDone and reports partial restore when mixed-config Undo fails mid-way, and guards same-tick double-submit', async () => {
    let putCount = 0;
    let releaseFirstMove!: () => void;
    const fetch = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/devices' && init?.method === 'PUT') {
        putCount += 1;
        return null;
      }
      return null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      const p = new URL(String(input), 'http://console').pathname.replace('/rest', '');
      if (p === '/private/devices' && init?.method === 'PUT') {
        putCount += 1;
        if (putCount === 1) {
          return new Promise<Response>((resolve) => {
            releaseFirstMove = () =>
              resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: null }), { status: 200 }));
          });
        }
        if (putCount === 3) {
          return Promise.resolve(
            new Response(JSON.stringify({ status: 'ERROR', message: 'error.permission.denied', data: null }), { status: 200 }),
          );
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'OK', message: null, data: null }), { status: 200 }));
      }
      return base(input, init);
    });

    const onDone = vi.fn();
    render(
      <ToastProvider>
        <UndoProvider>
          <ChangeConfigurationModal
            open
            ids={[1, 2]}
            devices={[
              { id: 1, configurationId: 10 },
              { id: 2, configurationId: 11 },
            ]}
            configurations={[
              { id: 10, name: 'Lobby' },
              { id: 11, name: 'Warehouse' },
              { id: 12, name: 'Kiosk Ops' },
            ]}
            onClose={() => undefined}
            onDone={onDone}
          />
        </UndoProvider>
      </ToastProvider>,
    );

    const dialog = await screen.findByRole('dialog', { name: 'Change configuration' });
    fireEvent.click(within(dialog).getByRole('combobox', { name: 'Configuration' }));
    fireEvent.click(await screen.findByRole('option', { name: 'Kiosk Ops' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Review move' }));

    // Same-tick double-submit sends only one PUT.
    const moveBtn = within(dialog).getByRole('button', { name: 'Move 2 devices' });
    fireEvent.click(moveBtn);
    fireEvent.click(moveBtn);
    expect(putCount).toBe(1);

    releaseFirstMove();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));

    // Undo restores group 1 (putCount=2) then fails on group 2 (putCount=3) with error.permission.denied:
    // must still call onDone, report partial restore, and never claim "nothing was changed".
    const undoBtn = await screen.findByRole('button', { name: 'Undo' });
    fireEvent.click(undoBtn);
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(2));
    const partialMsg = await screen.findByText(/Restored 1 of 2 devices before an error occurred\./);
    expect(partialMsg).toBeTruthy();
    expect(partialMsg.textContent?.toLowerCase()).not.toContain('nothing was changed');
    await settled();
  });
});

describe('bulk Run action catalog chrome', () => {
  it('omits the redundant bottom Close footer on the catalog while keeping header close and sub-step footers', async () => {
    const onClose = vi.fn();
    render(
      <ToastProvider>
        <RunActionModal deviceIds={[1, 2]} devices={DEVICES.slice(0, 2)} onClose={onClose} onDone={() => undefined} />
      </ToastProvider>,
    );

    const dialog = await screen.findByRole('dialog', { name: 'Run action on 2 devices' });
    expect(within(dialog).getAllByRole('button', { name: 'Close' })).toHaveLength(1);
    expect(dialog.querySelector('.v2-modal__foot')).toBeNull();

    // Entering a sub-step still renders Back and the action button in the footer.
    fireEvent.click(within(dialog).getByRole('button', { name: /^Lock\b/ }));
    expect(dialog.querySelector('.v2-modal__foot')).not.toBeNull();
    expect(within(dialog).getByRole('button', { name: 'Back' })).toBeTruthy();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Back' }));
    expect(dialog.querySelector('.v2-modal__foot')).toBeNull();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});
