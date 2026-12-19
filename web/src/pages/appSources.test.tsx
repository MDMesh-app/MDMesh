// One source vocabulary: the Custom kiosk dialog and the configuration editor's Add apps name a library app as the
// Apps library does (Uploaded, Link, Split bundle, F-Droid), plus System and Web app. Against a stubbed API whose
// base.url, which hosts the uploads, is not the console's own origin.
import { fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Application } from '../api/applications';
import { settled, stubApi } from '../test/console';
import { render } from '../test/render';
import { ToastProvider } from '../ui/toast';
import { AppPickerModal } from './configurations/modals';
import { DeviceKioskDialog } from './DeviceKioskDialog';

const HOST = 'https://mdm.acme.example';
const app = (id: number, name: string, more: Partial<Application>) =>
  ({ id, name, pkg: `com.acme.app${id}`, type: 'app', system: false, ...more }) as Application;
const LIBRARY = [
  app(1, 'Agent', { url: `${HOST}/files/agent.apk` }),
  // Uploaded per-CPU APKs and no universal one: still an upload.
  app(8, 'Scanner', { urlArmeabi: `${HOST}/files/scanner-armeabi.apk`, urlArm64: `${HOST}/files/scanner-arm64.apk` }),
  app(2, 'Chrome', { url: 'https://cdn.example/chrome.apk' }),
  app(3, 'Organic Maps', { url: 'https://f-droid.org/repo/app.organicmaps_1.apk' }),
  app(4, 'DataWedge', { parts: JSON.stringify([{ url: `${HOST}/files/a.apk` }, { url: `${HOST}/files/b.apk` }]) }),
  app(5, 'Settings', { system: true }),
  // Nothing to install, as for a system app.
  app(6, 'Package only', {}),
];
const WEB = app(7, 'Intranet', { type: 'web', url: 'https://intranet.example' });

function serve(library: Application[]) {
  stubApi((path) => {
    const p = new URL(path, 'http://console').pathname;
    if (p.endsWith('/applications/search')) return library;
    if (p.endsWith('/configurations/search')) return [{ id: 1, name: 'Default', baseUrl: HOST }];
    return null;
  });
}

afterEach(() => vi.restoreAllMocks());

describe('app sources', () => {
  it('Custom kiosk badges each library app with its source', async () => {
    serve([...LIBRARY, WEB]);
    render(
      <ToastProvider>
        <DeviceKioskDialog device={{ number: 'WH-1' }} onClose={() => undefined} onQueued={() => undefined} />
      </ToastProvider>,
    );
    const dialog = within(await screen.findByRole('dialog', { name: 'Custom kiosk' }));
    await settled();
    const badge = (name: string) => dialog.getByText(name).closest('label')?.lastElementChild?.textContent;
    expect(Object.fromEntries([...LIBRARY, WEB].map((a) => [a.name, badge(a.name)]))).toEqual({
      Agent: 'Uploaded',
      Scanner: 'Uploaded',
      Chrome: 'Link',
      'Organic Maps': 'F-Droid',
      DataWedge: 'Split bundle',
      Settings: 'System',
      'Package only': 'System',
      Intranet: 'Web app',
    });
  });

  it('Add apps has a tab per source, in the Library’s order, and lists each app under its own', async () => {
    serve(LIBRARY);
    render(<AppPickerModal open apps={LIBRARY} excludeIds={new Set()} onAdd={() => undefined} onClose={() => undefined} />);
    await settled();
    const tabs = within(screen.getByRole('radiogroup', { name: 'Source' }));
    expect(tabs.getAllByRole('radio').map((t) => t.textContent)).toEqual([
      'Uploaded 2',
      'Link 1',
      'Split bundle 1',
      'F-Droid 1',
      'System 2',
    ]);
    const listed = () => within(screen.getByRole('group', { name: 'Apps' })).getAllByRole('checkbox').map((c) => c.closest('label')?.textContent);
    expect(listed()).toEqual([expect.stringContaining('Agent'), expect.stringContaining('Scanner')]);
    fireEvent.click(tabs.getByRole('radio', { name: /Link/ }));
    expect(listed()).toEqual([expect.stringContaining('Chrome')]);
  });
});
