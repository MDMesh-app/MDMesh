// Optimistic-concurrency conflict handling in ConfigEditorPage: sends baseline.version, surfaces HTTP 409 conflict
// banner with Reload latest and Dismiss, and reloads the latest server state + apps cleanly.
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Configuration } from '../api/configurations';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole } from '../test/console';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function setupServer(initial: Configuration) {
  let current: Configuration = { ...initial };
  let currentApps: Array<Record<string, unknown>> = [];
  const puts: Record<string, unknown>[] = [];
  const reads: string[] = [];
  const uploads: string[] = [];
  let configGets = 0;
  let appGets = 0;
  let held: Promise<void> | null = null;
  let heldApps: Promise<void> | null = null;
  let heldUpload: Promise<void> | null = null;

  const fetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const p = new URL(String(input), 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      if (body.version != null && body.version !== current.version) {
        return new Response(
          JSON.stringify({ status: 'ERROR', message: 'error.configuration.conflict', data: null }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        );
      }
      current = { ...current, ...body, version: (current.version ?? 1) + 1 } as Configuration;
      return new Response(JSON.stringify({ status: 'OK', message: null, data: current }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p === '/private/configurations/search') {
      return new Response(JSON.stringify({ status: 'OK', message: null, data: [current] }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p === `/private/configurations/${current.id}`) {
      configGets++;
      reads.push('configuration');
      await new Promise((r) => setTimeout(r));
      await held;
      reads.push('configuration answered');
      return new Response(JSON.stringify({ status: 'OK', message: null, data: current }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p === `/private/configurations/applications/${current.id}`) {
      appGets++;
      reads.push('apps');
      await heldApps;
      return new Response(JSON.stringify({ status: 'OK', message: null, data: currentApps }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p === '/private/web-ui-files/raw' || p === '/private/web-ui-files/update') {
      uploads.push(p);
      if (p.endsWith('/update')) await heldUpload;
      const data = p.endsWith('/raw') ? { serverPath: '/tmp/shelf.png' } : { id: 55 };
      return new Response(JSON.stringify({ status: 'OK', message: null, data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p.startsWith('/private/applications/search')) {
      return new Response(JSON.stringify({ status: 'OK', message: null, data: [] }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return new Response(
        JSON.stringify({
          status: 'OK',
          message: null,
          data: [{ configurationId: current.id, total: 0, inSync: 0, outOfSync: 0, unsupported: 0, neverSeen: 0 }],
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      );
    }
    return new Response(JSON.stringify({ status: 'OK', message: null, data: null }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
  });

  vi.stubGlobal('fetch', fetch);

  return {
    puts,
    reads,
    uploads,
    get configGets() {
      return configGets;
    },
    get appGets() {
      return appGets;
    },
    /** Configuration reads wait from here on, until the returned function is called. */
    holdReads() {
      let release = () => {};
      held = new Promise((r) => (release = r));
      return release;
    },
    /** The apps read waits from here on, until the returned function is called. */
    holdApps() {
      let release = () => {};
      heldApps = new Promise((r) => (release = r));
      return release;
    },
    /** The same for the last step of an upload. */
    holdUpload() {
      let release = () => {};
      heldUpload = new Promise((r) => (release = r));
      return release;
    },
    advanceRemote(patch: Partial<Configuration>, apps: Array<Record<string, unknown>> = []) {
      current = { ...current, ...patch };
      currentApps = apps;
    },
  };
}

describe('ConfigEditorPage optimistic-lock conflicts', () => {
  it('sends baseline.version, shows the conflict banner on 409, supports Dismiss, and reloads the latest version', async () => {
    const server = setupServer({
      id: 7,
      name: 'Warehouse',
      description: 'Initial note',
      kioskMode: false,
      version: 3,
      extensions: {},
    });

    renderInConsole(<AppRoutes />, { path: '/configurations/7', user: ROLES.superAdmin });

    const nameInput = (await screen.findByLabelText(/^Name/)) as HTMLInputElement;
    expect(nameInput.value).toBe('Warehouse');

    // Another operator saves the configuration first, bumping its version to 4.
    server.advanceRemote(
      { name: 'Warehouse North', description: 'Updated elsewhere', version: 4 },
      [{ id: 11, name: 'Scanner', pkg: 'com.example.scanner', selected: true, action: 1, showIcon: true }],
    );

    // Edit in this stale tab and try to save.
    fireEvent.change(nameInput, { target: { value: 'Warehouse Stale' } });
    const saveBar = await screen.findByRole('region', { name: 'Unsaved changes' });
    const saveBtn = within(saveBar).getByRole('button', { name: 'Save and apply' }) as HTMLButtonElement;
    await waitFor(() => expect(saveBtn.disabled).toBe(false));
    fireEvent.click(saveBtn);

    // Sent version 3 and got 409 -> conflict banner appears.
    await waitFor(() => expect(server.puts).toHaveLength(1));
    expect(server.puts[0].version).toBe(3);

    const banner = await screen.findByRole('alert');
    expect(banner.textContent).toContain('This configuration was changed elsewhere since you opened it.');

    // Dismiss hides the banner while preserving the user's draft text so they can copy it.
    fireEvent.click(within(banner).getByRole('button', { name: 'Dismiss' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
    expect(nameInput.value).toBe('Warehouse Stale');

    // Trying to save again triggers the conflict banner again.
    fireEvent.click(within(screen.getByRole('region', { name: 'Unsaved changes' })).getByRole('button', { name: 'Save and apply' }));
    const bannerAgain = await screen.findByRole('alert');

    // Reload latest re-fetches configuration + assigned apps, resets draft/baseline, and clears the banner.
    fireEvent.click(within(bannerAgain).getByRole('button', { name: 'Reload latest' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
    await waitFor(() => expect(nameInput.value).toBe('Warehouse North'));
    expect(server.configGets).toBe(2);
    expect(server.appGets).toBe(2);
    expect(await screen.findByText('Scanner')).toBeTruthy();

    // Subsequent edit saves with the refreshed version (4) and succeeds.
    fireEvent.change(nameInput, { target: { value: 'Warehouse North v2' } });
    const saveBarAfter = await screen.findByRole('region', { name: 'Unsaved changes' });
    fireEvent.click(within(saveBarAfter).getByRole('button', { name: 'Save and apply' }));
    await waitFor(() => expect(server.puts).toHaveLength(3));
    expect(server.puts[2].version).toBe(4);
  });

  it('reloads the kiosk title mode with the rest of the configuration', async () => {
    const server = setupServer({
      id: 7,
      name: 'Warehouse',
      kioskMode: true,
      version: 3,
      extensions: {},
      policies: { kioskTitle: 'Old title' },
    });
    renderInConsole(<AppRoutes />, { path: '/configurations/7#kiosk', user: ROLES.superAdmin });
    const title = (await screen.findByDisplayValue('Old title')) as HTMLInputElement;
    server.advanceRemote({ version: 4, policies: { kioskTitle: 'New title' } });

    fireEvent.change(title, { target: { value: 'Stale title' } });
    const saveBar = await screen.findByRole('region', { name: 'Unsaved changes' });
    const save = within(saveBar).getByRole('button', { name: 'Save and apply' }) as HTMLButtonElement;
    await waitFor(() => expect(save.disabled).toBe(false));
    fireEvent.click(save);
    // A kiosk change is confirmed first when the device count isn't known to be 0.
    const confirm = screen.queryByRole('dialog');
    if (confirm) fireEvent.click(within(confirm).getAllByRole('button', { name: /save/i })[0]);

    fireEvent.click(await screen.findByRole('button', { name: 'Reload latest' }));
    expect(await screen.findByDisplayValue('New title')).toBeTruthy();
    expect(screen.queryByDisplayValue('Stale title')).toBeNull();
    await waitFor(() => expect(screen.queryByRole('region', { name: 'Unsaved changes' })).toBeNull());
  });

  it('reads the configuration before its apps on reload, so a change between the two conflicts on the next save', async () => {
    const server = setupServer({ id: 7, name: 'Warehouse', kioskMode: false, version: 3, extensions: {} });
    renderInConsole(<AppRoutes />, { path: '/configurations/7', user: ROLES.superAdmin });
    const nameInput = (await screen.findByLabelText(/^Name/)) as HTMLInputElement;
    await waitFor(() => expect(server.appGets).toBe(1));
    server.advanceRemote({ version: 4 });
    fireEvent.change(nameInput, { target: { value: 'Stale' } });
    const saveBar = await screen.findByRole('region', { name: 'Unsaved changes' });
    const save = within(saveBar).getByRole('button', { name: 'Save and apply' }) as HTMLButtonElement;
    await waitFor(() => expect(save.disabled).toBe(false));
    fireEvent.click(save);
    const reload = await screen.findByRole('button', { name: 'Reload latest' });
    server.reads.length = 0;
    fireEvent.click(reload);
    await waitFor(() => expect(server.reads).toEqual(['configuration', 'configuration answered', 'apps']));
  });

  /** A stale edit refused with a conflict. */
  async function conflicted(kioskMode = false) {
    const server = setupServer({ id: 7, name: 'Warehouse', kioskMode, version: 3, extensions: {} });
    renderInConsole(<AppRoutes />, { path: '/configurations/7', user: ROLES.superAdmin });
    const nameInput = (await screen.findByLabelText(/^Name/)) as HTMLInputElement;
    await waitFor(() => expect(server.appGets).toBe(1));
    server.advanceRemote({ name: 'Warehouse North', version: 4 });
    fireEvent.change(nameInput, { target: { value: 'Stale' } });
    const saveBar = await screen.findByRole('region', { name: 'Unsaved changes' });
    const save = within(saveBar).getByRole('button', { name: 'Save and apply' }) as HTMLButtonElement;
    await waitFor(() => expect(save.disabled).toBe(false));
    fireEvent.click(save);
    const reload = (await screen.findByRole('button', { name: 'Reload latest' })) as HTMLButtonElement;
    return { server, nameInput, saveBar, save, reload };
  }

  /** The same, and a Reload latest whose answer waits for `release`. */
  async function reloadInFlight() {
    const page = await conflicted();
    const release = page.server.holdReads();
    fireEvent.click(page.reload);
    await waitFor(() => expect(page.server.configGets).toBe(2));
    return { ...page, release };
  }

  function pickBackgroundImage() {
    const input = document.querySelector<HTMLInputElement>('#kiosk input[type="file"]')!;
    fireEvent.change(input, { target: { files: [new File(['image'], 'shelf.png', { type: 'image/png' })] } });
  }

  it('turns editing, Save and Discard off while a reload is in flight, and back on after it', async () => {
    const { server, nameInput, saveBar, save, release } = await reloadInFlight();

    // jsdom doesn't enforce inert, browsers do: no click, typing or focus reaches the sections.
    expect(nameInput.closest('[inert]')).not.toBeNull();
    const discard = within(saveBar).getByRole('button', { name: 'Discard' }) as HTMLButtonElement;
    expect(discard.disabled).toBe(true);
    expect(save.getAttribute('aria-disabled')).toBe('true');
    expect(save.textContent).toContain('Reloading');
    fireEvent.click(save);
    fireEvent.click(discard);
    expect(server.puts).toHaveLength(1);
    expect(nameInput.value).toBe('Stale');

    release();
    await waitFor(() => expect(nameInput.value).toBe('Warehouse North'));
    expect(nameInput.closest('[inert]')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reload latest' })).toBeNull();
  });

  it('keeps a change that still lands while a reload is in flight, and the conflict with it', async () => {
    const { server, nameInput, release } = await reloadInFlight();

    // jsdom lets it through; in a browser only what inert doesn't cover gets here (next test).
    fireEvent.change(nameInput, { target: { value: 'Typed during the reload' } });
    release();

    expect(await screen.findByText(/so nothing was replaced/)).toBeTruthy();
    expect(nameInput.value).toBe('Typed during the reload');
    expect(nameInput.closest('[inert]')).toBeNull();

    // Still on the version it was opened with, so a save can't overwrite the other change either.
    const saveBar = screen.getByRole('region', { name: 'Unsaved changes' });
    fireEvent.click(within(saveBar).getByRole('button', { name: 'Save and apply' }));
    await waitFor(() => expect(server.puts).toHaveLength(2));
    expect(server.puts[1].version).toBe(3);

    // A second reload, with nothing changed meanwhile, goes through.
    const again = (await screen.findByRole('button', { name: 'Reload latest' })) as HTMLButtonElement;
    await waitFor(() => expect(again.disabled).toBe(false));
    fireEvent.click(again);
    await waitFor(() => expect(nameInput.value).toBe('Warehouse North'));
  });

  it('keeps an image whose upload finishes right before the reload is answered, with no render in between', async () => {
    const { server, nameInput, reload } = await conflicted(true);
    const answerApps = server.holdApps();
    const finishUpload = server.holdUpload();
    fireEvent.click(reload);
    await waitFor(() => expect(server.appGets).toBe(2));
    // Picked in a file dialog that was open before the reload.
    pickBackgroundImage();
    await waitFor(() => expect(server.uploads).toHaveLength(2));

    // Only microtasks between the two answers: the upload's change is made, and React, which draws in a later task,
    // hasn't drawn it when the reload's answer comes.
    finishUpload();
    for (let i = 0; i < 100; i++) await Promise.resolve();
    expect(screen.queryByText('Background image uploaded')).toBeNull();
    answerApps();

    expect(await screen.findByText(/so nothing was replaced/)).toBeTruthy();
    expect(nameInput.value).toBe('Stale');
    const saveBar = screen.getByRole('region', { name: 'Unsaved changes' });
    const save = within(saveBar).getByRole('button', { name: 'Save and apply' }) as HTMLButtonElement;
    await waitFor(() => expect(save.disabled).toBe(false));
    fireEvent.click(save);
    // A kiosk change is confirmed first.
    const confirm = await screen.findByRole('dialog');
    fireEvent.click(within(confirm).getAllByRole('button', { name: /save/i })[0]);
    await waitFor(() => expect(server.puts).toHaveLength(2));
    expect(server.puts[1]).toMatchObject({ version: 3, name: 'Stale', backgroundImageFileId: 55 });
  });

  it('turns Reload latest off while a background image uploads', async () => {
    const { server, nameInput, reload } = await conflicted(true);
    const finishUpload = server.holdUpload();
    pickBackgroundImage();
    await waitFor(() => expect(server.uploads).toHaveLength(2));
    expect(reload.disabled).toBe(true);
    fireEvent.click(reload);
    expect(server.configGets).toBe(1);

    finishUpload();
    await waitFor(() => expect(reload.disabled).toBe(false));
    fireEvent.click(reload);
    await waitFor(() => expect(nameInput.value).toBe('Warehouse North'));
  });
});
