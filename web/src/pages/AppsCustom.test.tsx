// Custom APK: what a dropped file is told. A wrong file type is said once, inline; a file whose details were read but
// which the server couldn't host is a warning, not a success. An upload shows how far it got and can be cancelled. A
// click on Add or Deploy with something missing says so under the field and moves focus there, with no toast.
// Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { AuthUser } from '../api/auth';
import type { stubApi as StubApi } from '../test/console';
import { AppRoutes } from '../App';
import { AppsCustom } from './AppsCustom';
import { ROLES, renderInConsole, role, settled, stubApi } from '../test/console';

function open(commit: () => unknown, user: AuthUser = ROLES.superAdmin): ReturnType<typeof StubApi> {
  const api = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/web-ui-files' && init?.method === 'POST') {
      return { serverPath: 'tmp/scanner.apk', fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', versionCode: 1 } };
    }
    if (p === '/web-ui-files/update') return commit();
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user });
  return api;
}

const posted = (api: ReturnType<typeof StubApi>, path: string) =>
  api.mock.calls.filter(([url, init]) => String(url).endsWith(path) && init?.method !== undefined && init.method !== 'GET');

const main = () => within(screen.getByRole('main'));
const toasts = () => Array.from(screen.getByRole('region', { name: 'Notifications' }).querySelectorAll('.toast'));

async function drop(name: string) {
  await main().findByRole('heading', { name: 'Add your own app' });
  await settled();
  const input = document.querySelector<HTMLInputElement>('input[type="file"]');
  if (!input) throw new Error('no file input');
  fireEvent.change(input, { target: { files: [new File(['PK'], name)] } });
}

describe('Custom APK upload', () => {
  it('says a wrong file type once, inline, with no toast', async () => {
    open(() => null);
    await drop('notes.txt');
    await main().findByText('Not an Android app. Choose an .apk or a split bundle.');
    await settled();
    expect(toasts()).toHaveLength(0);
  });

  it.each([
    ['the server answered with no URL', () => ({})],
    [
      'the request failed',
      () => {
        throw new Error('offline');
      },
    ],
  ])('warns, not succeeds, when the details were read but the file couldn’t be hosted: %s', async (_, commit) => {
    open(commit);
    await drop('scanner.apk');
    const title = await screen.findByText('Details extracted', undefined, { timeout: 10_000 });
    await settled();
    expect(title.closest('.toast')?.classList.contains('warn')).toBe(true);
  });

  it('shows how much of the file is sent, and Cancel stops it without a word', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner.apk' }));
    const answer = api.getMockImplementation()!;
    // The upload's answer never comes: it stays at what the browser reported sent.
    api.mockImplementation((input, init) =>
      String(input).endsWith('/web-ui-files') ? new Promise<Response>(() => {}) : answer(input, init),
    );
    await drop('scanner.apk');
    // Shown with its percentage; announced without it, so a screen reader doesn't read out every step.
    const percent = await main().findByText('50%');
    expect(percent.parentElement?.textContent).toBe('Uploading scanner.apk50%');
    expect(main().getAllByText('Uploading scanner.apk').some((e) => e.getAttribute('aria-live') === 'polite')).toBe(true);
    fireEvent.click(main().getByRole('button', { name: 'Cancel' }));
    expect(await main().findByRole('button', { name: 'Choose a file' })).toBeTruthy();
    expect(main().queryByText('50%')).toBeNull();
    await settled();
    expect(toasts()).toHaveLength(0);
    expect(posted(api, '/web-ui-files/update')).toHaveLength(0);
  });

  it('a second file chosen while one uploads keeps its own progress and Cancel', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner.apk' }));
    const answer = api.getMockImplementation()!;
    api.mockImplementation((input, init) =>
      String(input).endsWith('/web-ui-files') ? new Promise<Response>(() => {}) : answer(input, init),
    );
    await drop('scanner.apk');
    await main().findByText('50%');
    // The page blocks this while busy; the input itself still takes a file, so the code must cope.
    const input = document.querySelector<HTMLInputElement>('input[type="file"]')!;
    fireEvent.change(input, { target: { files: [new File(['PK'], 'reader.apk')] } });
    await new Promise((done) => setTimeout(done, 0));
    expect(main().getByText('50%').parentElement?.textContent).toBe('Uploading reader.apk50%');
    fireEvent.click(main().getByRole('button', { name: 'Cancel' }));
    expect(await main().findByRole('button', { name: 'Choose a file' })).toBeTruthy();
    await settled();
  });

  it.each([
    ['while the file is sent', '/web-ui-files'],
    ['while the file is hosted', '/web-ui-files/update'],
  ])('leaving the page %s hosts nothing more and adds nothing to the library', async (_, held) => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner.apk' }));
    const answer = api.getMockImplementation()!;
    let release = () => {};
    api.mockImplementation((input, init) =>
      String(input).endsWith(held)
        ? new Promise<Response>((done) => (release = () => done(answer(input, init))))
        : answer(input, init),
    );
    await drop('scanner.apk');
    await waitFor(() => expect(api.mock.calls.some(([url]) => String(url).endsWith(held))).toBe(true));
    fireEvent.click(screen.getByRole('link', { name: 'Devices' }));
    await screen.findByRole('heading', { name: 'Devices', level: 1 });
    release();
    await settled();
    expect(posted(api, '/web-ui-files/update')).toHaveLength(held === '/web-ui-files' ? 0 : 1);
    expect(posted(api, '/applications/android')).toHaveLength(0);
    expect(toasts()).toHaveLength(0);
  });

  it('leaving the page while it looks the app up in the library, after the save failed, says nothing', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner.apk' }));
    const answer = api.getMockImplementation()!;
    let release = () => {};
    api.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/applications/android')) return Promise.reject(new TypeError('offline'));
      if (url.endsWith('/applications/search/com.acme.scanner')) {
        // It finds the app already in the library, which would toast "Already in your Library".
        const found = { status: 'OK', message: null, data: [{ id: 9, pkg: 'com.acme.scanner', name: 'Scanner' }] };
        return new Promise<Response>((done) => (release = () => done(new Response(JSON.stringify(found)))));
      }
      return answer(input, init);
    });
    await drop('scanner.apk');
    await waitFor(() =>
      expect(api.mock.calls.some(([url]) => String(url).endsWith('/applications/search/com.acme.scanner'))).toBe(true),
    );
    fireEvent.click(screen.getByRole('link', { name: 'Devices' }));
    await screen.findByRole('heading', { name: 'Devices', level: 1 });
    release();
    await settled();
    expect(toasts()).toHaveLength(0);
  });

  it('a missing file is said under the drop zone, with focus on Choose a file', async () => {
    open(() => null);
    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    fireEvent.click(main().getByRole('button', { name: 'Add to library' }));
    const choose = main().getByRole('button', { name: 'Choose a file' });
    expect(document.activeElement).toBe(choose);
    expect(choose.getAttribute('aria-describedby')).toContain(main().getByText('Choose an APK or a split bundle first.').id);
    expect(toasts()).toHaveLength(0);
  });

  it('a file it couldn’t read moves focus to Choose another file, which points at the reason', async () => {
    open(() => null);
    await drop('notes.txt');
    const reason = await main().findByText('Not an Android app. Choose an .apk or a split bundle.');
    fireEvent.click(main().getByRole('button', { name: 'Add to library' }));
    const again = main().getByRole('button', { name: 'Choose another file' });
    expect(document.activeElement).toBe(again);
    expect(again.getAttribute('aria-describedby')).toBe(reason.id);
    await settled();
    expect(toasts()).toHaveLength(0);
  });

  it('a link with fields missing says each under its field, focuses the first and sends nothing', async () => {
    const api = open(() => null);
    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    fireEvent.click(main().getByRole('radio', { name: 'Use a link' }));
    fireEvent.click(main().getByRole('button', { name: 'Add and deploy' }));
    const link = main().getByRole('textbox', { name: 'Link to the APK' });
    expect(document.activeElement).toBe(link);
    expect(link.getAttribute('aria-describedby')).toContain(main().getByText('Enter the link to the APK.').id);
    expect(main().getByText('Enter the package name.')).toBeTruthy();

    fireEvent.change(link, { target: { value: 'https://downloads.example/scanner.apk' } });
    fireEvent.change(main().getByRole('textbox', { name: 'Package name' }), { target: { value: 'com.acme.scanner' } });
    expect(main().queryByText('Enter the link to the APK.')).toBeNull();
    fireEvent.click(main().getByRole('button', { name: 'Add to library' }));
    expect(document.activeElement).toBe(main().getByRole('textbox', { name: 'SHA-256 checksum' }));
    expect(main().getByText('Enter the checksum, or upload the file instead.')).toBeTruthy();
    await settled();
    expect(toasts()).toHaveLength(0);
    expect(posted(api, '/applications/android')).toHaveLength(0);
  });
});

describe('an upload that is tried again', () => {
  it('takes the last try’s failure away, so it never sits above the success', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner.apk' }));
    const answer = api.getMockImplementation()!;
    let refuse = true;
    api.mockImplementation((input, init) => {
      if (refuse && String(input).endsWith('/web-ui-files')) return Promise.resolve(new Response('', { status: 500 }));
      if (String(input).endsWith('/applications/android')) return Promise.resolve(Response.json({ status: 'OK', data: { id: 7 } }));
      return answer(input, init);
    });
    const titles = () => toasts().map((t) => t.querySelector('.t-title')?.textContent);
    await drop('scanner.apk');
    await waitFor(() => expect(titles()).toEqual(['Upload failed']));
    refuse = false;
    await drop('scanner.apk');
    await waitFor(() => expect(titles()).toEqual(['APK ready']), { timeout: 10_000 });
    await settled();
  });
});

describe('version uploads for existing and new Library apps', () => {
  const EXISTING_TENANT_APP = {
    id: 42,
    name: 'Scanner',
    pkg: 'com.acme.scanner',
    version: '1.0',
    versionCode: 1,
    commonApplication: false,
    system: false,
    type: 'app',
  };

  function jsonBody(call: [RequestInfo | URL, RequestInit?]) {
    return JSON.parse(String(call[1]?.body));
  }

  it('adds a new version via PUT /private/applications/versions when a tenant app with the same pkg exists', async () => {
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files' && init?.method === 'POST') {
        return {
          serverPath: 'tmp/scanner-2.0.apk',
          fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '2.0', versionCode: 2 },
        };
      }
      if (p === '/web-ui-files/update') return { url: 'https://mdm.example/files/scanner-2.0.apk' };
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [{ id: 100, applicationId: 42, version: '1.0', versionCode: 1 }];
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 101, applicationId: 42, version: '2.0', versionCode: 2 };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await drop('scanner-2.0.apk');
    const title = await screen.findByText('New version added', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('ok')).toBe(true);
    expect(title.closest('.toast')?.textContent).toContain('Added v2.0 to Scanner. Configurations following latest versions will update.');
    expect(posted(api, '/applications/android')).toHaveLength(0);
    const versionCalls = posted(api, '/applications/versions');
    expect(versionCalls).toHaveLength(1);
    expect(jsonBody(versionCalls[0])).toEqual({
      applicationId: 42,
      version: '2.0',
      versionCode: 2,
      url: 'https://mdm.example/files/scanner-2.0.apk',
      parts: null,
    });
    expect(main().getByRole('button', { name: 'In library' })).toBeTruthy();
  });

  it('shows Version updated when uploading an existing version string', async () => {
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files' && init?.method === 'POST') {
        return {
          serverPath: 'tmp/scanner-1.0.apk',
          fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', versionCode: 1 },
        };
      }
      if (p === '/web-ui-files/update') return { url: 'https://mdm.example/files/scanner-1.0.apk' };
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [{ id: 100, applicationId: 42, version: '1.0', versionCode: 1 }];
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 100, applicationId: 42, version: '1.0', versionCode: 1 };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await drop('scanner-1.0.apk');
    const title = await screen.findByText('Version updated', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('ok')).toBe(true);
    expect(title.closest('.toast')?.textContent).toContain('Updated v1.0 of Scanner.');
    expect(posted(api, '/applications/android')).toHaveLength(0);
    expect(posted(api, '/applications/versions')).toHaveLength(1);
  });

  it('shows neutral Version saved toast when prior versions lookup fails', async () => {
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files' && init?.method === 'POST') {
        return {
          serverPath: 'tmp/scanner-2.0.apk',
          fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '2.0', versionCode: 2 },
        };
      }
      if (p === '/web-ui-files/update') return { url: 'https://mdm.example/files/scanner-2.0.apk' };
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') {
        throw new Error('versions unavailable');
      }
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 101, applicationId: 42, version: '2.0', versionCode: 2 };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    expect(
      (await main().findByText(/Registering a new version of an existing app automatically updates configurations set to follow latest versions\./)),
    ).toBeTruthy();

    await drop('scanner-2.0.apk');
    const title = await screen.findByText('Version saved', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('ok')).toBe(true);
    expect(title.closest('.toast')?.textContent).toContain('Saved v2.0 for Scanner.');
    expect(screen.queryByText('New version added')).toBeNull();
    expect(
      main().getByText(/configurations set to follow latest versions update automatically when a new version is registered\./),
    ).toBeTruthy();
    expect(posted(api, '/applications/versions')).toHaveLength(1);
  });

  it('preserves split-bundle parts on PUT /private/applications/versions when uploading a bundle for an existing app', async () => {
    const parts = [
      { url: 'https://mdm.example/files/base.apk', sha256: 'a'.repeat(64), name: 'base.apk' },
      { url: 'https://mdm.example/files/arm64.apk', sha256: 'b'.repeat(64), name: 'config.arm64_v8a.apk' },
    ];
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files/bundle' && init?.method === 'POST') {
        return { name: 'Scanner', packageName: 'com.acme.scanner', version: '2.0', versionCode: 2, parts };
      }
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [{ id: 100, applicationId: 42, version: '1.0', versionCode: 1 }];
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 102, applicationId: 42, version: '2.0', versionCode: 2 };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await drop('scanner-2.0.apks');
    await screen.findByText('New version added', undefined, { timeout: 10_000 });
    await settled();

    expect(posted(api, '/applications/android')).toHaveLength(0);
    const versionCalls = posted(api, '/applications/versions');
    expect(versionCalls).toHaveLength(1);
    expect(jsonBody(versionCalls[0])).toEqual({
      applicationId: 42,
      version: '2.0',
      versionCode: 2,
      parts: JSON.stringify(parts),
    });
  });

  it('preserves sha256 and falls back to versionCode or "1" when adding a version from a link', async () => {
    const sha = 'A'.repeat(64);
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [{ id: 100, applicationId: 42, version: '1.0', versionCode: 1 }];
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 103, applicationId: 42, version: '3', versionCode: 3 };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    fireEvent.click(main().getByRole('radio', { name: 'Use a link' }));
    fireEvent.change(main().getByRole('textbox', { name: 'Link to the APK' }), {
      target: { value: 'https://downloads.example/scanner-3.apk' },
    });
    fireEvent.change(main().getByRole('textbox', { name: 'Package name' }), {
      target: { value: 'com.acme.scanner' },
    });
    fireEvent.change(main().getByRole('spinbutton', { name: 'Version code' }), { target: { value: '3' } });
    fireEvent.change(main().getByRole('textbox', { name: 'SHA-256 checksum' }), { target: { value: sha } });
    fireEvent.click(main().getByRole('button', { name: 'Add to library' }));

    await screen.findByText('New version added', undefined, { timeout: 10_000 });
    await settled();

    expect(posted(api, '/applications/android')).toHaveLength(0);
    const versionCalls = posted(api, '/applications/versions');
    expect(versionCalls).toHaveLength(1);
    expect(jsonBody(versionCalls[0])).toEqual({
      applicationId: 42,
      version: '3',
      versionCode: 3,
      url: 'https://downloads.example/scanner-3.apk',
      parts: null,
      sha256: sha.toLowerCase(),
    });
  });

  it('defaults version to "1" when adding a version from a link with no version code', async () => {
    const sha = 'c'.repeat(64);
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [];
      if (p === '/applications/versions' && init?.method === 'PUT') return { id: 104, applicationId: 42, version: '1' };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    fireEvent.click(main().getByRole('radio', { name: 'Use a link' }));
    fireEvent.change(main().getByRole('textbox', { name: 'Link to the APK' }), {
      target: { value: 'https://downloads.example/scanner.apk' },
    });
    fireEvent.change(main().getByRole('textbox', { name: 'Package name' }), {
      target: { value: 'com.acme.scanner' },
    });
    fireEvent.change(main().getByRole('textbox', { name: 'SHA-256 checksum' }), { target: { value: sha } });
    fireEvent.click(main().getByRole('button', { name: 'Add to library' }));

    await screen.findByText('New version added', undefined, { timeout: 10_000 });
    await settled();

    const versionCalls = posted(api, '/applications/versions');
    expect(versionCalls).toHaveLength(1);
    expect(jsonBody(versionCalls[0])).toEqual({
      applicationId: 42,
      version: '1',
      url: 'https://downloads.example/scanner.apk',
      parts: null,
      sha256: sha,
    });
  });

  it('warns, does not mark In library, and deploys with applicationId: undefined when role lacks edit_application_versions', async () => {
    const noVersionEdit = role(55, ['applications', 'edit_applications', 'edit_files', 'edit_devices']);
    const onDeploy = vi.fn();
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files' && init?.method === 'POST') {
        return {
          serverPath: 'tmp/scanner-2.0.apk',
          fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '2.0', versionCode: 2 },
        };
      }
      if (p === '/web-ui-files/update') return { url: 'https://mdm.example/files/scanner-2.0.apk' };
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      return null;
    });
    renderInConsole(
      <main>
        <AppsCustom tabs={null} baseUrl="https://mdm.example" onDeploy={onDeploy} onLibraryChanged={vi.fn()} />
      </main>,
      { path: '/apps?source=custom', user: noVersionEdit },
    );

    await drop('scanner-2.0.apk');
    const title = await screen.findByText('Hosted for one-off deploy', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('warn')).toBe(true);
    expect(title.closest('.toast')?.textContent).toContain('Your role cannot add versions to existing Library apps.');
    expect(posted(api, '/applications/versions')).toHaveLength(0);
    expect(posted(api, '/applications/android')).toHaveLength(0);
    expect(main().queryByRole('button', { name: 'In library' })).toBeNull();
    expect(main().getByRole('button', { name: 'Add to library' })).toBeTruthy();

    fireEvent.click(main().getByRole('button', { name: 'Add and deploy' }));
    await waitFor(() => expect(onDeploy).toHaveBeenCalledTimes(1));
    await settled();
    expect(onDeploy).toHaveBeenCalledWith(
      expect.objectContaining({
        applicationId: undefined,
        packageName: 'com.acme.scanner',
        url: 'https://mdm.example/files/scanner-2.0.apk',
      }),
    );
    expect(posted(api, '/applications/versions')).toHaveLength(0);
  });

  it('exposes the Custom APK tab to an edit_application_versions-only role without F-Droid', async () => {
    const versionsOnly = role(56, ['applications', 'edit_application_versions']);
    stubApi(() => []);
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: versionsOnly });

    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    const tabBar = within(main().getByRole('navigation', { name: 'App source' }));
    expect(tabBar.getAllByRole('link').map((t) => t.textContent?.replace(/\d+$/, ''))).toEqual([
      'Library',
      'Custom APK',
    ]);
    expect(tabBar.getByRole('link', { current: 'page' }).textContent).toBe('Custom APK');
  });

  it('does not invoke onDeploy when addAndDeploy is aborted mid-save', async () => {
    const sha = 'd'.repeat(64);
    const onDeploy = vi.fn();
    let release = () => {};
    const api = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/applications/search/com.acme.scanner') return [EXISTING_TENANT_APP];
      if (p === '/applications/42/versions') return [];
      return null;
    });
    const answer = api.getMockImplementation()!;
    api.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/applications/versions') && init?.method === 'PUT') {
        const res = Response.json({ status: 'OK', message: null, data: { id: 107, applicationId: 42, version: '4' } });
        return new Promise<Response>((done) => (release = () => done(res)));
      }
      return answer(input, init);
    });

    const { unmount } = renderInConsole(
      <main>
        <AppsCustom tabs={null} baseUrl="https://mdm.example" onDeploy={onDeploy} onLibraryChanged={vi.fn()} />
      </main>,
      { path: '/apps?source=custom', user: ROLES.admin },
    );

    await main().findByRole('heading', { name: 'Add your own app' });
    await settled();
    fireEvent.click(main().getByRole('radio', { name: 'Use a link' }));
    fireEvent.change(main().getByRole('textbox', { name: 'Link to the APK' }), {
      target: { value: 'https://downloads.example/scanner-4.apk' },
    });
    fireEvent.change(main().getByRole('textbox', { name: 'Package name' }), {
      target: { value: 'com.acme.scanner' },
    });
    fireEvent.change(main().getByRole('spinbutton', { name: 'Version code' }), { target: { value: '4' } });
    fireEvent.change(main().getByRole('textbox', { name: 'SHA-256 checksum' }), { target: { value: sha } });
    fireEvent.click(main().getByRole('button', { name: 'Add and deploy' }));

    await waitFor(() => expect(posted(api, '/applications/versions')).toHaveLength(1));
    unmount();
    release();
    await settled();
    expect(onDeploy).not.toHaveBeenCalled();
  });

  it.each([
    ['brand-new package', []],
    [
      'master commonApplication override for a non-master tenant',
      [{ ...EXISTING_TENANT_APP, id: 7, commonApplication: true }],
    ],
  ])('calls PUT /private/applications/android for %s', async (_, searchResult) => {
    const api = stubApi((path, init) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
      if (p === '/web-ui-files' && init?.method === 'POST') {
        return {
          serverPath: 'tmp/scanner.apk',
          fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', versionCode: 1 },
        };
      }
      if (p === '/web-ui-files/update') return { url: 'https://mdm.example/files/scanner.apk' };
      if (p === '/applications/search/com.acme.scanner') return searchResult;
      if (p === '/applications/android' && init?.method === 'PUT') return { id: 88, pkg: 'com.acme.scanner', name: 'Scanner' };
      return null;
    });
    renderInConsole(<AppRoutes />, { path: '/apps?source=custom', user: ROLES.admin });

    await drop('scanner.apk');
    const title = await screen.findByText('APK ready', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('ok')).toBe(true);
    expect(posted(api, '/applications/android')).toHaveLength(1);
    expect(posted(api, '/applications/versions')).toHaveLength(0);
  });

  it('falls back to PUT /private/applications/versions on a concurrent error.duplicate.application race', async () => {
    let searchCount = 0;
    const api = open(() => ({ url: 'https://mdm.example/files/scanner-2.0.apk' }), ROLES.admin);
    const answer = api.getMockImplementation()!;
    api.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/applications/search/com.acme.scanner')) {
        searchCount++;
        const data = searchCount === 1 ? [] : [EXISTING_TENANT_APP];
        return Promise.resolve(Response.json({ status: 'OK', message: null, data }));
      }
      if (url.endsWith('/applications/android') && init?.method === 'PUT') {
        return Promise.resolve(Response.json({ status: 'ERROR', message: 'error.duplicate.application', data: null }));
      }
      if (url.endsWith('/applications/42/versions')) {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: [] }));
      }
      if (url.endsWith('/applications/versions') && init?.method === 'PUT') {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: { id: 105, applicationId: 42, version: '1.0' } }));
      }
      return answer(input, init);
    });

    await drop('scanner-2.0.apk');
    const title = await screen.findByText('New version added', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('ok')).toBe(true);
    expect(posted(api, '/applications/android')).toHaveLength(1);
    expect(posted(api, '/applications/versions')).toHaveLength(1);
  });

  it('surfaces a translated error toast when PUT /private/applications/versions fails', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner-2.0.apk' }), ROLES.admin);
    const answer = api.getMockImplementation()!;
    api.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/applications/search/com.acme.scanner')) {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: [EXISTING_TENANT_APP] }));
      }
      if (url.endsWith('/applications/42/versions')) {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: [] }));
      }
      if (url.endsWith('/applications/versions') && init?.method === 'PUT') {
        return Promise.resolve(Response.json({ status: 'ERROR', message: 'error.application.sha256.invalid', data: null }));
      }
      return answer(input, init);
    });

    await drop('scanner-2.0.apk');
    const title = await screen.findByText('Could not save version', undefined, { timeout: 10_000 });
    await settled();

    expect(title.closest('.toast')?.classList.contains('err')).toBe(true);
    expect(title.closest('.toast')?.textContent).toContain('SHA-256 must be 64 hexadecimal characters.');
  });

  it('leaving the page while saving a version produces no toast', async () => {
    const api = open(() => ({ url: 'https://mdm.example/files/scanner-2.0.apk' }), ROLES.admin);
    const answer = api.getMockImplementation()!;
    let release = () => {};
    api.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/applications/search/com.acme.scanner')) {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: [EXISTING_TENANT_APP] }));
      }
      if (url.endsWith('/applications/42/versions')) {
        return Promise.resolve(Response.json({ status: 'OK', message: null, data: [] }));
      }
      if (url.endsWith('/applications/versions') && init?.method === 'PUT') {
        const res = Response.json({ status: 'OK', message: null, data: { id: 106, applicationId: 42, version: '1.0' } });
        return new Promise<Response>((done) => (release = () => done(res)));
      }
      return answer(input, init);
    });

    await drop('scanner-2.0.apk');
    await waitFor(() => expect(posted(api, '/applications/versions')).toHaveLength(1));
    fireEvent.click(screen.getByRole('link', { name: 'Devices' }));
    await screen.findByRole('heading', { name: 'Devices', level: 1 });
    release();
    await settled();
    expect(toasts()).toHaveLength(0);
  });
});
