// The device page's Apps tab: the latest scan from the polled command history, the search and system-apps filter,
// Scan now (edit_devices only) followed through that same history, and its states. Rendered through the real routes,
// against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeAll, describe, expect, it } from 'vitest';
import type { CommandHistoryItem } from '../api/commands';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';

const DEVICE = { id: 7, number: 'WH-1', description: 'Front desk', configurationId: 3, lastUpdate: Date.now() };

const scan = (id: number, status: string, apps?: unknown, detail?: string): CommandHistoryItem => ({
  id,
  type: 'apps.scan',
  status,
  detail: detail ?? (apps ? JSON.stringify({ apps }) : null),
  createdAt: Date.now() - 60_000,
  completedAt: status === 'done' ? Date.now() - 60_000 : undefined,
});

const APPS = [
  { pkg: 'com.acme.scanner', label: 'Scanner', versionName: '2.1', versionCode: 21 },
  { pkg: 'com.android.settings', label: 'Settings', system: true },
  // What a broken agent might send: no label, a number for one, an object for a version.
  { pkg: 'com.acme.nolabel' },
  { pkg: 'com.acme.odd', label: 5, versionName: { v: 1 } },
];

/**
 * DEVICE's API with `history` as its command history. A queued apps.scan (id 42) is answered with `answer` in the
 * next history read, if given. History reads wait for `hold`, if given.
 */
function openApps({ history = [] as CommandHistoryItem[], answer = undefined as CommandHistoryItem | undefined, user = ROLES.superAdmin, library = null as unknown, hold = undefined as Promise<void> | undefined } = {}) {
  let rows = history;
  const fetch = stubApi((path, init) => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    const post = init?.method === 'POST';
    if (p === '/applications/search') return library;
    if (p === '/devices/search') return { devices: { items: [DEVICE], totalItemsCount: 1 }, configurations: {} };
    if (p === `/devices/number/${DEVICE.number}`) return DEVICE;
    if (p === `/agent/v1/devices/${DEVICE.number}/commands`) {
      if (!post) return rows;
      if (answer) rows = [answer, ...rows];
      return { id: 42 };
    }
    return null;
  });
  if (hold) {
    const answerNow = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).includes('/commands') && init?.method !== 'POST') await hold;
      return answerNow(input, init);
    });
  }
  renderInConsole(<AppRoutes />, { user, path: `/devices/${DEVICE.number}?tab=apps` });
  return fetch;
}

const panel = () => screen.getByRole('tabpanel');
const appNames = () =>
  within(panel())
    .getAllByRole('row')
    .slice(1)
    .map((r) => r.querySelector('td')?.textContent);

describe('the Apps tab', () => {
  // The device page is a lazy route. Load it here, so the first test's waits don't also cover compiling it cold, which
  // a busy machine stretches past Testing Library's timeout (src/test/setup.ts).
  beforeAll(() => import('./DeviceDetailPage'), 30_000);

  it('lists the latest scan by name, user apps first, a missing or odd label as its package', async () => {
    openApps({ history: [scan(9, 'done', APPS), scan(3, 'done', [{ pkg: 'com.old', label: 'Old' }])] });
    await within(await screen.findByRole('tabpanel')).findByRole('table');
    expect(appNames()).toEqual(['com.acme.nolabel', 'com.acme.odd', 'Scanner']);
    expect(within(panel()).getByText('3 apps', { exact: false })).toBeTruthy();
    expect(within(panel()).getByText('2.1 (21)')).toBeTruthy();

    fireEvent.click(within(panel()).getByRole('checkbox', { name: 'Show system apps' }));
    expect(appNames()).toEqual(['com.acme.nolabel', 'com.acme.odd', 'Scanner', 'Settings']);
    expect(within(panel()).getByText('4 apps', { exact: false })).toBeTruthy();
    fireEvent.change(within(panel()).getByRole('searchbox', { name: 'Search apps' }), { target: { value: 'android' } });
    expect(appNames()).toEqual(['Settings']);
    fireEvent.change(within(panel()).getByRole('searchbox', { name: 'Search apps' }), { target: { value: 'nothing' } });
    expect(within(panel()).getByText('No apps match.')).toBeTruthy();
    await settled();
  });

  it('names an app the library has by its library name; a system record and an unknown app keep the device’s label', async () => {
    const library = [
      { id: 1, name: 'Acme Scanner for Business', pkg: 'com.acme.scanner', type: 'app' },
      { id: 2, name: 'Settings (usually must be disabled!)', pkg: 'com.android.settings', type: 'app', system: true },
    ];
    openApps({ history: [scan(9, 'done', APPS)], library });
    await within(await screen.findByRole('tabpanel')).findByText('Acme Scanner for Business');
    fireEvent.click(within(panel()).getByRole('checkbox', { name: 'Show system apps' }));
    expect(appNames()).toEqual(['Acme Scanner for Business', 'com.acme.nolabel', 'com.acme.odd', 'Settings']);
    await settled();
  });

  it('lets a package name wrap after its dots, so a long one doesn’t widen the table', async () => {
    openApps({ history: [scan(9, 'done', APPS)] });
    await within(await screen.findByRole('tabpanel')).findByRole('table');
    const cell = within(panel()).getByText('com.acme.scanner');
    expect(cell.innerHTML).toBe('com.<wbr>acme.<wbr>scanner');
    // An app without a name is listed by its package, which wraps the same way; a name is left as it is.
    const nameless = within(panel()).getAllByText('com.acme.nolabel');
    expect(nameless.map((c) => c.innerHTML)).toEqual(['com.<wbr>acme.<wbr>nolabel', 'com.<wbr>acme.<wbr>nolabel']);
    expect(within(panel()).getByText('Scanner').innerHTML).toBe('Scanner');
    // Both columns may also break inside a part too long for its line (overflow-wrap: anywhere, DeviceDetailPage.css).
    for (const c of [...nameless, cell]) expect(c.classList.contains('v2-device-apps__name')).toBe(true);
    await settled();
  });

  it('says there is no recent scan rather than never scanned, offers Scan now to a role with edit_devices, and hides Export CSV', async () => {
    openApps({ history: [scan(5, 'pending'), scan(4, 'failed', undefined, 'Result too large')] });
    expect(await screen.findByText('No recent scan')).toBeTruthy();
    // One Scan now, in the empty state that points to it, and none in the card's header.
    const scanNow = within(panel()).getByRole('button', { name: 'Scan now' });
    expect(scanNow.closest('.v2-empty')).not.toBeNull();
    expect(scanNow.closest('.v2-cardhead')).toBeNull();
    // Nothing to export yet: the button waits for a scan that lists apps.
    expect(within(panel()).queryByRole('button', { name: 'Export CSV' })).toBeNull();
    await settled();
  });

  it('offers Scan now in the header while the history loads, and keeps its focus as it moves to the empty state', async () => {
    let release!: () => void;
    openApps({ hold: new Promise<void>((r) => (release = r)) });
    const inHeader = await within(await screen.findByRole('tabpanel')).findByRole('button', { name: 'Scan now' });
    expect(inHeader.closest('.v2-cardhead')).not.toBeNull();
    expect(within(panel()).getByText('Loading the last scan')).toBeTruthy();
    inHeader.focus();
    release();
    expect(await screen.findByText('No recent scan')).toBeTruthy();
    const inEmpty = within(panel()).getByRole('button', { name: 'Scan now' });
    expect(inEmpty.closest('.v2-empty')).not.toBeNull();
    expect(document.activeElement).toBe(inEmpty);
    await settled();
  });

  it('keeps Scan now in the card header once a scan lists apps', async () => {
    openApps({ history: [scan(9, 'done', APPS)] });
    await within(await screen.findByRole('tabpanel')).findByRole('table');
    expect(within(panel()).getByRole('button', { name: 'Scan now' }).closest('.v2-cardhead')).not.toBeNull();
    await settled();
  });

  it('shows the list without Scan now to a role without edit_devices', async () => {
    openApps({ user: ROLES.observer, history: [scan(9, 'done', APPS)] });
    await within(await screen.findByRole('tabpanel')).findByRole('table');
    expect(within(panel()).queryByRole('button', { name: 'Scan now' })).toBeNull();
    expect((within(panel()).getByRole('button', { name: 'Export CSV' }) as HTMLButtonElement).disabled).toBe(false);
    await settled();
  });

  it('Scan now queues apps.scan and shows its result from the history', async () => {
    const fetch = openApps({ answer: scan(42, 'done', [{ pkg: 'com.fresh', label: 'Fresh' }]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Scan now' }));
    await waitFor(() => expect(appNames()).toEqual(['Fresh']));
    const posts = fetch.mock.calls.filter(([input, init]) => String(input).endsWith(`/devices/${DEVICE.number}/commands`) && init?.method === 'POST');
    expect(posts.map(([, init]) => JSON.parse(String(init?.body)))).toEqual([{ type: 'apps.scan' }]);
    await settled();
  });

  it('keeps focus on Scan now as it moves from the empty state to the header with the list', async () => {
    openApps({ answer: scan(42, 'done', [{ pkg: 'com.fresh', label: 'Fresh' }]) });
    const inEmpty = await screen.findByRole('button', { name: 'Scan now' });
    inEmpty.focus();
    fireEvent.click(inEmpty);
    await waitFor(() => expect(appNames()).toEqual(['Fresh']));
    const inHeader = within(panel()).getByRole('button', { name: 'Scan now' });
    expect(inHeader.closest('.v2-cardhead')).not.toBeNull();
    expect(document.activeElement).toBe(inHeader);
    await settled();
  });

  it('leaves focus where it is when the list comes and Scan now did not have it', async () => {
    openApps({ answer: scan(42, 'done', [{ pkg: 'com.fresh', label: 'Fresh' }]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Scan now' }));
    const tab = screen.getByRole('tab', { name: /Apps/ });
    tab.focus();
    await waitFor(() => expect(appNames()).toEqual(['Fresh']));
    expect(document.activeElement).toBe(tab);
    await settled();
  });

  it('Scan now shows why the device gave no list', async () => {
    openApps({ answer: scan(42, 'failed', undefined, 'Scan refused') });
    fireEvent.click(await screen.findByRole('button', { name: 'Scan now' }));
    expect((await within(panel()).findByRole('alert')).textContent).toBe('Scan refused');
    expect(within(panel()).getByRole('button', { name: 'Scan now' })).toBeTruthy();
    await settled();
  });

  it('follows a scan asked for the moment the page shows', async () => {
    openApps({ answer: scan(42, 'failed', undefined, 'Scan refused') });
    // Inside waitFor, the click comes right after the commit that adds the button, before React runs its effects.
    await waitFor(() => screen.getByRole('button', { name: 'Scan now' }).click());
    expect((await screen.findByRole('alert')).textContent).toBe('Scan refused');
    await settled();
  });
});
