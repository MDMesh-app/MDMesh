// The What's new dialog in the console: once per version per browser after sign-in, never on a first visit or over
// the signed-out pages, and again from Settings. The bundled notes are this file's (the virtual module, mocked).
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';
import { fmtDate } from '../ui/format';
import { IconAlert, IconCircleArrowUp, IconShield, IconSparkles, IconWrench } from '../ui/icons';
import { parseNotes } from './markdown';
import { NotesView } from './NotesView';
import { ReleaseView } from './ReleaseView';
import { digest } from './digest';
import type { Highlight, ParsedSection } from './changelog';
import { readHistoryAgain, seenKey } from './seen';
import { render } from '../test/render';

const BODY = [
  'Upgrading',
  '- Update the server, then roll out agent 0.4.0.',
  '',
  'Heads-up',
  '- The console is new.',
  '',
  'Fixes',
  '- Fixed a thing in **Settings**.',
  '',
  'Under the hood',
  '- The console has unit tests (`vitest`).',
  '- Dependency updates.',
  '',
  'New',
  '- A device’s open tab is in its address. See [Updates](/settings#updates) and [GitHub](https://github.com/MDMesh-app/MDMesh).',
].join('\n');

/** A release long enough for tabs: 12 counted items of its own, Upgrading and Under the hood apart. */
const LONG = [
  'Upgrading',
  '- Back up first.',
  '',
  'New',
  ...['Groups', 'Kiosk', 'Reports', 'Maps', 'Search'].map((s) => `- ${s} are new.`),
  '',
  'Fixes',
  ...['Login', 'Uploads', 'Charts', 'Export', 'Filters'].map((s) => `- ${s} work again.`),
  '',
  'Security',
  '- A session fix.',
  '',
  'CI / release',
  '- Signed images.',
].join('\n');

/** A section as the build carries it: read into blocks (vite.changelog.ts). */
const read = (version: string, date: string, body: string) => ({ version, date, notes: parseNotes(body) });

vi.mock('virtual:mdmesh-changelog', () => ({
  // 0.3.6's section is listed but doesn't load.
  versions: ['0.5.0', '0.4.0', '0.3.7', '0.3.6'],
  hasUnreleased: false,
  load: async () => ({
    sections: {
      '0.5.0': read('0.5.0', '2026-12-01', LONG),
      '0.4.0': read('0.4.0', '2026-11-04', BODY),
      '0.3.7': read('0.3.7', '2026-10-22', 'Fixes\n- Kiosk fixes.'),
    },
    unreleased: null,
  }),
}));

const status = (current: string) => ({
  current, latest: current, updateAvailable: false, verified: true, channel: 'stable', checkedAt: 0, error: null,
  apply: null, auto: false, apk: null, release: null,
});

/** This page load: what the browser held before it (history is read as the console starts), then the console at `path`. */
function visit(
  path: string,
  {
    before = {},
    current = '0.4.0',
    user = ROLES.superAdmin,
    override,
  }: {
    before?: Record<string, string>;
    current?: string;
    user?: typeof ROLES.superAdmin | null;
    /** An answer of its own for some calls; undefined for the usual one. */
    override?: (path: string) => Response | Promise<Response> | undefined;
  } = {},
) {
  for (const [k, v] of Object.entries(before)) localStorage.setItem(k, v);
  readHistoryAgain();
  const fetch = stubApi();
  const rest = fetch.getMockImplementation();
  fetch.mockImplementation(async (input, init) => {
    const own = override?.(String(input));
    if (own) return own;
    return String(input).startsWith('/update/status') ? new Response(JSON.stringify(status(current))) : rest!(input, init);
  });
  renderInConsole(<AppRoutes />, { path, user });
  return fetch;
}

const SIGNED_IN = { 'hmdm.admin.user': JSON.stringify(ROLES.superAdmin) };
const dialog = () => screen.queryByRole('dialog', { name: /What’s new/ });
/** Until the status, the notes and a dialog that would open have come. */
const settle = async () => {
  await screen.findByRole('main');
  await settled();
  await new Promise((r) => setTimeout(r, 50));
};

describe('What’s new: when it opens by itself', () => {
  it('opens once after an upgrade (this browser used the console before), and not again', async () => {
    visit('/devices', { before: SIGNED_IN });
    const d = await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' });
    // The date as the console writes dates, not ISO.
    expect(fmtDate('2026-11-04')).not.toContain('2026-11-04');
    expect(within(d).getByText(`Released ${fmtDate('2026-11-04')}.`)).toBeTruthy();
    // Flat notes: the dialog fits them.
    expect(d.classList).not.toContain('v2-whatsnew-modal--tabs');
    expect(localStorage.getItem(seenKey('0.4.0'))).toBe('seen');
    fireEvent.click(within(d).getByRole('button', { name: 'Done' }));
    await waitFor(() => expect(dialog()).toBeNull());

    // The next page load, same browser.
    cleanup();
    visit('/devices');
    await settle();
    expect(dialog()).toBeNull();
  });

  it('opens after an upgrade from a version that already had it', async () => {
    visit('/', { before: { [seenKey('0.3.7')]: 'seen' }, user: ROLES.admin });
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
    await settled();
  });

  it('stays closed on a version this browser has seen', async () => {
    visit('/', { before: { ...SIGNED_IN, [seenKey('0.4.0')]: 'seen' } });
    await settle();
    expect(dialog()).toBeNull();
  });

  it('stays closed on a first visit (a fresh install, a new browser), and remembers the version as seen', async () => {
    visit('/');
    await waitFor(() => expect(localStorage.getItem(seenKey('0.4.0'))).toBe('seen'));
    await settle();
    expect(dialog()).toBeNull();
  });

  it('stays closed for a version this console has no notes for', async () => {
    visit('/', { before: SIGNED_IN, current: '0.9.9' });
    await settle();
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.9.9'))).toBeNull();
  });

  it('opens after an upgrade from a v0.3 tab that lost its sign-in when the server restarted', async () => {
    // What a v0.3.9 console leaves in the browser: it writes its theme and density on every load, and its sign-in.
    localStorage.setItem('mdmesh-theme', 'light');
    localStorage.setItem('mdmesh-density', 'comfortable');
    localStorage.setItem('hmdm.admin.user', JSON.stringify(ROLES.superAdmin));
    // The update restarts the server, the open v0.3.9 tab's next poll gets 401, and that console deletes its sign-in.
    localStorage.removeItem('hmdm.admin.user');
    // The admin reloads the tab: 0.4.0 loads signed out.
    visit('/devices', {
      user: null,
      override: (path) =>
        path.includes('/public/auth/login')
          ? new Response(JSON.stringify({ status: 'OK', message: null, data: ROLES.superAdmin }))
          : undefined,
    });
    expect(await screen.findByRole('button', { name: 'Sign in' })).toBeTruthy();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBeNull();
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBe('seen');
    await settled();
  });

  it('counts the v0.3 density key as history, but not the theme key this console writes itself', async () => {
    visit('/', { before: { 'mdmesh-density': 'compact' } });
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
    cleanup();
    localStorage.clear();
    // A browser whose first visit (the sign-in page, say) was this console's: only the theme key, so still a first visit.
    visit('/', { before: { 'mdmesh-theme': 'system' } });
    await waitFor(() => expect(localStorage.getItem(seenKey('0.4.0'))).toBe('seen'));
    await settle();
    expect(dialog()).toBeNull();
  });

  it('waits for the server to accept a stored sign-in: an expired session opens it only after signing in again', async () => {
    let expired = true;
    visit('/devices', {
      before: SIGNED_IN,
      // The refusal comes late, after the version and the notes: the dialog must not have opened (or been marked) meanwhile.
      override: (path) =>
        expired && path.includes('/private/')
          ? new Promise<Response>((r) => setTimeout(() => r(new Response('', { status: 401 })), 150))
          : path.includes('/public/auth/login')
            ? new Response(JSON.stringify({ status: 'OK', message: null, data: ROLES.superAdmin }))
            : undefined,
    });
    // The shell mounts from the stored sign-in, the session is refused, and the sign-in page replaces it.
    expect(await screen.findByRole('button', { name: 'Sign in' })).toBeTruthy();
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBeNull();

    expired = false;
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBe('seen');
    await settled();
  });

  it('doesn’t decide while an update is still applying', async () => {
    const apply = { phase: 'pull', fromVersion: '0.3.7', toVersion: '0.4.0', trigger: 'manual', startedAt: 0, finishedAt: null, error: null };
    visit('/', {
      before: SIGNED_IN,
      override: (path) => (path.startsWith('/update/status') ? new Response(JSON.stringify({ ...status('0.4.0'), apply })) : undefined),
    });
    await settle();
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBeNull();
  });

  it('opens by itself once per page load, even when the server’s version changes after', async () => {
    visit('/settings', {
      before: SIGNED_IN,
      current: '0.3.7',
      // A later answer (Check now) reports another version this console has notes for.
      override: (path) => (path.startsWith('/update/check') ? new Response(JSON.stringify(status('0.4.0'))) : undefined),
    });
    const first = await screen.findByRole('dialog', { name: 'What’s new in 0.3.7' });
    fireEvent.click(within(first).getByRole('button', { name: 'Done' }));
    await waitFor(() => expect(dialog()).toBeNull());
    fireEvent.click(await screen.findByRole('button', { name: 'Check now' }));
    // Settings' link follows the new version; the dialog stays closed, and 0.4.0 is still unseen for the next load.
    const link = await screen.findByRole('button', { name: 'What’s new' });
    await waitFor(() => expect(link.closest('dd')?.textContent).toContain('0.4.0'));
    await settle();
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBeNull();
    // It still opens by hand.
    fireEvent.click(link);
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
  });

  it('notes that didn’t load don’t use up the page load’s one opening', async () => {
    visit('/settings', {
      before: SIGNED_IN,
      current: '0.3.6',
      override: (path) => (path.startsWith('/update/check') ? new Response(JSON.stringify(status('0.4.0'))) : undefined),
    });
    await settle();
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.3.6'))).toBeNull();
    fireEvent.click(await screen.findByRole('button', { name: 'Check now' }));
    expect(await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' })).toBeTruthy();
  });

  it.each(['/login', '/set-password'])('never opens over %s', async (path) => {
    visit(path, { before: SIGNED_IN, user: null });
    await settled();
    await new Promise((r) => setTimeout(r, 100));
    expect(dialog()).toBeNull();
    expect(localStorage.getItem(seenKey('0.4.0'))).toBeNull();
  });
});

describe('What’s new: the dialog', () => {
  it('opens again from Settings, beside the version, and gives focus back to the link', async () => {
    visit('/settings', { before: { ...SIGNED_IN, [seenKey('0.4.0')]: 'seen' } });
    const link = await screen.findByRole('button', { name: 'What’s new' });
    expect(link.closest('dd')?.textContent).toContain('0.4.0');
    link.focus();
    fireEvent.click(link);
    const d = await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' });
    // New first, then Heads-up, Upgrading and Fixes; Under the hood behind its toggle.
    expect(within(d).getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['New', 'Heads-up', 'Upgrading', 'Fixes']);
    // One label, open or not: aria-expanded says which.
    const more = within(d).getByRole('button', { name: 'Under the hood (2)' });
    expect(more.getAttribute('aria-expanded')).toBe('false');
    fireEvent.click(more);
    expect(within(d).getByRole('heading', { name: 'Under the hood' })).toBeTruthy();
    expect(within(d).getByRole('button', { name: 'Under the hood (2)' })).toBe(more);
    expect(more.getAttribute('aria-expanded')).toBe('true');
    expect(within(d).getByText('vitest').tagName).toBe('CODE');
    expect(within(d).getByText('Settings').tagName).toBe('STRONG');
    expect(within(d).getByRole('link', { name: 'Full release notes on GitHub ↗' }).getAttribute('href')).toBe(
      'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.4.0',
    );
    // Focus starts at the top of the notes (a long release opens at its title), inside the dialog.
    expect(d.contains(document.activeElement)).toBe(true);
    expect(document.activeElement?.className).toContain('v2-whatsnew__start');
    fireEvent.click(within(d).getByRole('button', { name: 'Done' }));
    await waitFor(() => expect(dialog()).toBeNull());
    expect(document.activeElement).toBe(link);
  });

  it('has no link in Settings for a version without notes', async () => {
    visit('/settings', { before: SIGNED_IN, current: '0.9.9' });
    const server = await screen.findByRole('region', { name: 'Server' });
    await within(server).findByText('0.9.9');
    expect(screen.queryByRole('button', { name: 'What’s new' })).toBeNull();
  });

  it('closes when a link into the console is followed, and goes there', async () => {
    // jsdom doesn't scroll; the shell scrolls a #hash target into view.
    Object.defineProperty(Element.prototype, 'scrollIntoView', { configurable: true, value: () => {} });
    try {
      visit('/', { before: SIGNED_IN });
      const d = await screen.findByRole('dialog', { name: 'What’s new in 0.4.0' });
      fireEvent.click(within(d).getByRole('link', { name: 'Updates' }));
      await waitFor(() => expect(dialog()).toBeNull());
      expect(await screen.findByRole('heading', { name: 'Settings', level: 1 })).toBeTruthy();
      await settled();
    } finally {
      delete (Element.prototype as { scrollIntoView?: unknown }).scrollIntoView;
    }
  });
});

describe('NotesView', () => {
  function show(body: string, onNavigate = () => {}) {
    const router = createMemoryRouter([{ path: '*', element: <NotesView notes={parseNotes(body)} onNavigate={onNavigate} /> }]);
    return render(<RouterProvider router={router} />);
  }

  it('renders only safe links: http(s) in a new tab, console paths in place, anything else as text', () => {
    const onNavigate = vi.fn();
    show(
      'New\n- [GitHub](https://github.com/MDMesh-app/MDMesh), [Updates](/settings#updates), [bad](javascript:void0), [file](RELEASING.md), <b>not bold</b>',
      onNavigate,
    );
    const gh = screen.getByRole('link', { name: 'GitHub' });
    expect(gh.getAttribute('href')).toBe('https://github.com/MDMesh-app/MDMesh');
    expect(gh.getAttribute('target')).toBe('_blank');
    expect(gh.getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.getByRole('link', { name: 'Updates' }).getAttribute('href')).toBe('/settings#updates');
    expect(screen.queryByRole('link', { name: 'bad' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'file' })).toBeNull();
    expect(screen.getByRole('listitem').textContent).toContain('bad, file, <b>not bold</b>');
    expect(document.querySelector('b')).toBeNull();
    // Ctrl/Cmd-click opens a new tab and leaves the dialog open here.
    const updates = screen.getByRole('link', { name: 'Updates' });
    updates.addEventListener('click', (e) => e.preventDefault()); // jsdom can't open the tab
    fireEvent.click(updates, { ctrlKey: true });
    fireEvent.click(updates, { metaKey: true });
    expect(onNavigate).not.toHaveBeenCalled();
    fireEvent.click(updates);
    expect(onNavigate).toHaveBeenCalledTimes(1);
  });

  it('marks each kind of section with its icon, Security by its label, and Under the hood with none', () => {
    show(['New', '- a', '', 'Heads-up', '- b', '', 'Upgrading', '- c', '', 'Fixes', '- d', '', 'Security (agent 0.3.4)', '- e', '', 'CI / release', '- f'].join('\n'));
    const icon = (name: string) => screen.getByRole('heading', { name }).querySelector('svg')?.outerHTML ?? null;
    const shown = ['New', 'Heads-up', 'Upgrading', 'Fixes', 'Security (agent 0.3.4)', 'CI / release'].map(icon);
    const drawn = [IconSparkles, IconAlert, IconCircleArrowUp, IconWrench, IconShield].map((I) => render(<I />).container.innerHTML);
    expect(shown).toEqual([...drawn, null]);
  });

  it('shows Under the hood without a toggle when it is all there is', () => {
    show('Under the hood\n- Tests.');
    expect(screen.getByRole('heading', { name: 'Under the hood' })).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
  });
});

describe('What’s new: a run of releases', () => {
  /**
   * From Settings, `current` on a browser that last saw 0.3.7, after an update from `from`, a release this console has
   * no notes for. By default 0.5.0, after 0.4.1.
   */
  async function open(trigger = 'manual', current = '0.5.0', from = '0.4.1') {
    const apply = { phase: 'done', fromVersion: from, toVersion: current, trigger, startedAt: 0, finishedAt: 1, error: null };
    visit('/settings', {
      before: { ...SIGNED_IN, [seenKey('0.3.7')]: 'seen', [seenKey(current)]: 'seen' },
      current,
      override: (path) => (path.startsWith('/update/status') ? new Response(JSON.stringify({ ...status(current), apply })) : undefined),
    });
    const link = await screen.findByRole('button', { name: 'What’s new' });
    link.focus();
    fireEvent.click(link);
    return { d: await screen.findByRole('dialog', { name: `What’s new in ${current}` }), link };
  }
  const tiles = (d: HTMLElement) => [...d.querySelectorAll('.v2-stat')].map((c) => c.textContent);

  it('counts every release since the one this browser saw, and lists the one it has no notes for', async () => {
    const { d } = await open();
    expect(within(d).getByText('Since 0.3.7 in this browser: 3 releases.')).toBeTruthy();
    // 0.5.0's and 0.4.0's together; Upgrading and "CI / release" not counted.
    expect(tiles(d)).toEqual(['New6', 'Heads-up1', 'Fixes6', 'Security1']);
    // Wide, for the tabs, and one height whatever the tab holds.
    expect(d.classList).toContain('v2-modal--lg');
    expect(d.classList).toContain('v2-whatsnew-modal--tabs');
    expect(within(d).getByText(/Notes for 0\.4\.1 aren’t in this console/)).toBeTruthy();
    expect(within(d).getByRole('link', { name: 'Read them on GitHub ↗' }).getAttribute('href')).toBe(
      'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.4.1',
    );
    // Each release under its version, newest first.
    expect(within(d).getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual([`0.5.0${fmtDate('2026-12-01')}`, `0.4.0${fmtDate('2026-11-04')}`]);
  });

  it('has a tab per section, moved through with the arrow keys, Home and End', async () => {
    const { d } = await open();
    const tabs = within(d).getByRole('tablist', { name: 'Release notes by section' });
    const names = within(tabs).getAllByRole('tab').map((t) => t.textContent);
    expect(names).toEqual(['Overview', 'New6', 'Heads-up1', 'Fixes6', 'Security1', 'Under the hood3']);
    const overview = within(tabs).getByRole('tab', { name: /^Overview/ });
    expect(overview.getAttribute('aria-selected')).toBe('true');
    overview.focus();
    fireEvent.keyDown(overview, { key: 'ArrowRight' });
    const added = within(tabs).getByRole('tab', { name: /^New/ });
    expect(added.getAttribute('aria-selected')).toBe('true');
    expect(document.activeElement).toBe(added);
    const panel = within(d).getByRole('tabpanel');
    expect(panel.getAttribute('aria-labelledby')).toBe(added.id);
    expect(within(panel).getByText('Kiosk are new.')).toBeTruthy();
    expect(within(panel).queryByText('Login work again.')).toBeNull();
    // Each release's items under its version.
    expect(within(panel).getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['0.5.0', '0.4.0']);

    fireEvent.keyDown(added, { key: 'End' });
    const hood = within(tabs).getByRole('tab', { name: /^Under the hood/ });
    expect(document.activeElement).toBe(hood);
    // A section whose label says more than the tab's keeps its own heading.
    expect(within(within(d).getByRole('tabpanel')).getByRole('heading', { name: 'CI / release' })).toBeTruthy();
    fireEvent.keyDown(hood, { key: 'Home' });
    expect(document.activeElement).toBe(overview);
  });

  it('starts a new tab at its top when the notes were scrolled past the tab row', async () => {
    const { d } = await open();
    const body = d.querySelector<HTMLElement>('.v2-modal__body')!;
    const notes = d.querySelector<HTMLElement>('.v2-whatsnew')!;
    // Scrolled 500px down, the notes' top 400px above the body's.
    body.scrollTop = 500;
    vi.spyOn(body, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 100, 600, 400));
    vi.spyOn(notes, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, -300, 600, 2000));
    fireEvent.click(within(d).getByRole('tab', { name: /^Fixes/ }));
    expect(body.scrollTop).toBe(100);
  });

  it('shows a short run flat at the notes’ width, every count with its zero, and the release it has no notes for', async () => {
    // 0.4.0 alone, after an update from 0.3.9: 3 items, no tabs.
    const { d } = await open('manual', '0.4.0', '0.3.9');
    expect(d.classList).toContain('v2-modal--md');
    expect(within(d).queryByRole('tablist')).toBeNull();
    expect(tiles(d)).toEqual(['New1', 'Heads-up1', 'Fixes1', 'Security0']);
    expect(within(d).getByText(/Notes for 0\.3\.9 aren’t in this console/)).toBeTruthy();
  });

  it('shows the newest release’s upgrade steps open, and folds an older one’s', async () => {
    const { d } = await open();
    const panel = within(d).getByRole('tabpanel');
    expect(within(panel).getByText('Back up first.')).toBeTruthy();
    const older = within(panel).getByRole('button', { name: 'Upgrading (1)' });
    expect(older.getAttribute('aria-expanded')).toBe('false');
    expect(within(panel).queryByText('Update the server, then roll out agent 0.4.0.')).toBeNull();
    fireEvent.click(older);
    expect(older.getAttribute('aria-expanded')).toBe('true');
    expect(within(panel).getByText('Update the server, then roll out agent 0.4.0.').closest('[hidden]')).toBeNull();
  });

  it('leaves out the version a Roll back came from', async () => {
    const { d } = await open('rollback');
    expect(within(d).queryByText(/Notes for 0\.4\.1/)).toBeNull();
    expect(within(d).getByText('Since 0.3.7 in this browser: 2 releases.')).toBeTruthy();
  });

  it('closes on Escape and gives focus back', async () => {
    const { d, link } = await open();
    fireEvent.keyDown(d, { key: 'Escape' });
    await waitFor(() => expect(dialog()).toBeNull());
    expect(document.activeElement).toBe(link);
  });
});

describe('What’s new: highlights', () => {
  const HIGHLIGHTS: Highlight[] = [
    { title: 'Kiosk mode', text: 'Lock a device to one app.', icon: 'sparkles', image: '/assets/kiosk-abc123.png' },
    { title: 'Maps', text: 'See devices on a map.' },
  ];
  function view(sections: ParsedSection[]) {
    const gap = { since: null, sections, missing: [] };
    const router = createMemoryRouter([{ path: '*', element: <ReleaseView gap={gap} digest={digest(sections)} onNavigate={() => {}} /> }]);
    return render(<RouterProvider router={router} />);
  }
  const before = (a: Node, b: Node) => (a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0;

  it('shows a release’s highlights above its notes: picture, icon, title and text', () => {
    view([{ ...read('0.4.0', '2026-11-04', BODY), highlights: HIGHLIGHTS }]);
    const list = screen.getByRole('list', { name: 'Highlights' });
    const items = within(list).getAllByRole('listitem');
    expect(items.map((i) => i.textContent)).toEqual(['Kiosk modeLock a device to one app.', 'MapsSee devices on a map.']);
    const img = items[0].querySelector('img');
    expect(img?.getAttribute('src')).toBe('/assets/kiosk-abc123.png');
    // The title and text say what the picture shows.
    expect(img?.getAttribute('alt')).toBe('');
    expect(items[0].querySelector('svg')?.outerHTML).toBe(render(<IconSparkles />).container.innerHTML);
    expect(items[1].querySelector('img, svg')).toBeNull();
    expect(before(list, screen.getByRole('heading', { name: 'New' }))).toBe(true);
  });

  it('shows them in a long run’s Overview, under their own release', () => {
    view([{ ...read('0.5.0', '2026-12-01', LONG), highlights: HIGHLIGHTS }, read('0.4.0', '2026-11-04', BODY)]);
    expect(screen.getByRole('tab', { name: /^Overview/ }).getAttribute('aria-selected')).toBe('true');
    const list = screen.getByRole('list', { name: 'Highlights' });
    const [v5, v4] = screen.getAllByRole('heading', { level: 3 });
    expect(v5.textContent).toContain('0.5.0');
    expect(before(v5, list) && before(list, v4)).toBe(true);
  });

  it('shows the notes alone for a release without highlights', () => {
    view([read('0.4.0', '2026-11-04', BODY)]);
    expect(screen.queryByRole('list', { name: 'Highlights' })).toBeNull();
    expect(screen.getByRole('heading', { name: 'New' })).toBeTruthy();
  });
});
