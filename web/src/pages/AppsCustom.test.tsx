// Custom APK: what a dropped file is told. A wrong file type is said once, inline; a file whose details were read but
// which the server couldn't host is a warning, not a success. An upload shows how far it got and can be cancelled. A
// click on Add or Deploy with something missing says so under the field and moves focus there, with no toast.
// Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { stubApi as StubApi } from '../test/console';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

function open(commit: () => unknown): ReturnType<typeof StubApi> {
  const api = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/web-ui-files' && init?.method === 'POST') {
      return { serverPath: 'tmp/scanner.apk', fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', versionCode: 1 } };
    }
    if (p === '/web-ui-files/update') return commit();
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/apps?source=custom' });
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
