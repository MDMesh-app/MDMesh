// Custom APK: what a dropped file is told. A wrong file type is said once, inline; a file whose details were read but
// which the server couldn't host is a warning, not a success. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

function open(commit: () => unknown) {
  stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/web-ui-files' && init?.method === 'POST') {
      return { serverPath: 'tmp/scanner.apk', fileDetails: { name: 'Scanner', pkg: 'com.acme.scanner', version: '1.0', versionCode: 1 } };
    }
    if (p === '/web-ui-files/update') return commit();
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/apps?source=custom' });
}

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
});
