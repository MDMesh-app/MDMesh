// The sidebar's update card: which state it shows for the updater's status, in which words, and when it counts as a
// security update (security releases skipped, or a Security section in the offered release's own notes).
import { screen } from '@testing-library/react';
import { createIntl } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ApplyState, UpdateStatus } from '../api/updates';
import { updatesNavMeta } from '../data/updateStatus';
import { SupervisorProvider } from '../data/useSupervisor';
import { ROLES, renderInConsole, settled, stubApi } from '../test/console';
import { rollbackStatus } from '../test/rollbackStatus';
import { Sidebar } from './Sidebar';

const STATUS: UpdateStatus = {
  current: '0.1.12', latest: '0.1.15', updateAvailable: true, verified: true, channel: 'stable', checkedAt: 0,
  error: null, apply: null, auto: false, apk: null, applySupported: true, missedSecurity: ['0.1.13'],
  release: { notes: null, url: 'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.1.15', publishedAt: null },
};
const LINE = 'Includes security fixes from 0.1.13 that this server is missing.';
const ROUTINE: UpdateStatus = { ...STATUS, missedSecurity: [] };
const withNotes = (notes: string, s: UpdateStatus = ROUTINE): UpdateStatus => ({ ...s, release: { ...s.release!, notes } });
const run = (a: Partial<ApplyState>): ApplyState => ({
  phase: 'pull', fromVersion: '0.1.12', toVersion: '0.1.15', trigger: 'manual', startedAt: 1, finishedAt: null, error: null, ...a,
});
const BLOCKED: UpdateStatus = { ...STATUS, updateAvailable: false, blocked: 'r', blockedCode: 'owner', missedSecurity: [] };
const UNVERIFIED_NEWER: UpdateStatus = { ...ROUTINE, updateAvailable: false, verified: false,
  error: 'manifest not verified: minisign signature check failed (details in the supervisor log)' };

/** The supervisor answers `status`; every other call gets an empty OK. */
function stub(status: UpdateStatus) {
  const fetch = stubApi();
  const rest = fetch.getMockImplementation()!;
  fetch.mockImplementation(async (input, init) =>
    String(input).includes('/update/status') ? new Response(JSON.stringify(status)) : rest(input, init),
  );
}
const sidebar = (status: UpdateStatus, user = ROLES.superAdmin) => {
  stub(status);
  renderInConsole(<SupervisorProvider><Sidebar /></SupervisorProvider>, { user });
};
const shownCard = () => document.querySelector<HTMLElement>('.v2-sidebar .v2-updcard');

afterEach(() => vi.unstubAllGlobals());

interface Shown {
  title: string;
  text: string | null;
  action: string;
  href: string;
  /** The card's variant: the amber security card, a running update or Roll back, a failed one; null for the plain card. */
  tone: 'sec' | 'busy' | 'alert' | null;
  dot: 'ok' | 'warn' | 'idle' | 'busy' | 'alert';
  tag: boolean;
}
const card = (c: Partial<Shown> & Pick<Shown, 'title' | 'text'>): Shown => ({
  action: 'Review update', href: '/settings#updates', tone: null, dot: 'ok', tag: false, ...c,
});
const security = (text: string): Shown => card({ title: 'Update 0.1.15', text, tone: 'sec', dot: 'warn', tag: true });
const ROUTINE_CARD = card({ title: 'Server update 0.1.15', text: 'Verified release. About 2 minutes to apply.' });
const UNVERIFIED_CARD = card({ title: 'Server update 0.1.15', text: 'Signature not verified. About 2 minutes to apply.', dot: 'warn' });

const TABLE: Array<[string, UpdateStatus, Shown | null]> = [
  ['a routine verified update', ROUTINE, ROUTINE_CARD],
  ['an unverified one', { ...ROUTINE, verified: false }, UNVERIFIED_CARD],
  ['one that skips a security release', STATUS, security(LINE)],
  ['one whose own notes have a Security section', withNotes('Fixes a token leak.\n\n### Security\n- Tokens no longer reach the log.'),
    security('Includes security fixes.')],
  ['a Security section in a skipped release’s notes only (that one is in missedSecurity)',
    withNotes('## 0.1.15\n### Fixes\n- A fix.\n\n## 0.1.14\n### Security\n- A security fix.'), ROUTINE_CARD],
  ['"security" only as a word in a feature note', withNotes('### New\n- Wi-Fi security settings per network.'), ROUTINE_CARD],
  // The sidebar sits outside the page's error boundary: notes it can't read must not take the console down.
  ['notes that aren’t text (a broken updater answer)', { ...ROUTINE, release: { ...ROUTINE.release!, notes: { body: 1 } as unknown as string } },
    ROUTINE_CARD],
  ['a Security section in an unverified release’s notes', withNotes('### Security\n- A fix.', { ...ROUTINE, verified: false }),
    UNVERIFIED_CARD],
  ['both: the skipped releases are named', withNotes('### Security\n- A fix.', STATUS), security(LINE)],
  ['notes security, updated from the shell', withNotes('### Security\n- A fix.', { ...ROUTINE, applySupported: false }),
    security('Includes security fixes. Update from the server shell.')],
  ['an update running', { ...ROUTINE, apply: run({}) },
    card({ title: 'Updating to 0.1.15', text: 'Downloading the new images…', action: 'View progress', tone: 'busy', dot: 'busy' })],
  ['a Roll back running', { ...ROUTINE, latest: '0.6.2', ...rollbackStatus('running') },
    card({ title: 'Roll back from 0.6.1', text: 'Rolling back…', action: 'View progress', tone: 'busy', dot: 'busy' })],
  ['an update that failed', { ...ROUTINE, apply: run({ phase: 'failed', finishedAt: 2, error: 'pull failed' }) },
    card({ title: 'Update failed', text: 'pull failed', action: 'Open recovery', href: '/recovery', tone: 'alert', dot: 'alert' })],
  ['an update rolled back', { ...ROUTINE, apply: run({ phase: 'rolled_back', finishedAt: 2 }) },
    card({ title: 'Update rolled back', text: null, action: 'Open recovery', href: '/recovery', tone: 'alert', dot: 'alert' })],
  ['a release this server can’t install', BLOCKED,
    card({ title: '0.1.15 can’t be installed', text: 'Its images are published under another owner.', action: 'See why', dot: 'idle' })],
  ['one that leaves security fixes missing', { ...BLOCKED, missedSecurity: ['0.1.13', '0.1.15'] },
    card({ title: '0.1.15 can’t be installed', action: 'See why', dot: 'warn',
      text: 'This server is missing security fixes from 0.1.13 and 0.1.15, and can’t install them itself.' })],
  ['up to date', { ...ROUTINE, latest: '0.1.12', updateAvailable: false }, null],
  ['a newer release whose signature didn’t verify', UNVERIFIED_NEWER, null],
  ['a failed check', { ...ROUTINE, latest: null, updateAvailable: false, verified: false, error: 'github 500' }, null],
];

describe('sidebar update card, state by state', () => {
  it.each(TABLE)('%s', async (_name, status, want) => {
    sidebar(status);
    await settled();
    const el = shownCard();
    if (!want) {
      expect(el).toBeNull();
      return;
    }
    expect(el).toBeTruthy();
    const titleRow = el!.querySelector('.v2-updcard__title')!;
    const tag = titleRow.querySelector('.v2-updcard__tag');
    // The title without the tag and the separator only a screen reader hears.
    const title = titleRow.cloneNode(true) as HTMLElement;
    title.querySelectorAll('.v2-updcard__tag, .v2-visually-hidden').forEach((n) => n.remove());
    const dot = el!.querySelector('.v2-updcard__dot')!;
    const tones = (['sec', 'busy', 'alert'] as const).filter((t) => el!.classList.contains(`v2-updcard--${t}`));
    expect({
      title: title.textContent,
      text: el!.querySelector('.v2-updcard__text')?.textContent ?? null,
      action: el!.querySelector('.v2-updcard__action')?.textContent,
      href: el!.getAttribute('href'),
      tone: tones.join() || null,
      dot: (['ok', 'warn', 'idle', 'busy', 'alert'] as const).filter((d) => dot.classList.contains(`is-${d}`)).join(),
      tag: !!tag,
    }).toEqual(want);
    if (tag) expect(titleRow.textContent).toBe(`${want.title}, Security`);
  });
});

// Settings' section list said "1 ready" in green while the sidebar was amber for a release with its own Security section.
describe('Settings’ section list agrees with the card', () => {
  const intl = createIntl({ locale: 'en' });
  // A running or failed update comes first in both, in its own words.
  const offers = TABLE.filter(([, , want]) => want?.tone !== 'busy' && want?.tone !== 'alert');
  it.each(offers)('%s', (_name, status, want) => {
    const securityCard = want?.tone === 'sec' || (want?.action === 'See why' && want.dot === 'warn');
    expect(updatesNavMeta(status, intl).meta === 'Security fixes').toBe(securityCard);
  });
});

describe('sidebar update card', () => {
  it('still tells someone who can’t apply it who can', async () => {
    sidebar(STATUS, ROLES.user);
    expect(await screen.findByText(`${LINE} An admin can apply it.`)).toBeTruthy();
    await settled();
  });
  it('says who can apply a release whose notes have security fixes', async () => {
    sidebar(withNotes('### Security\n- A fix.'), ROLES.user);
    expect(await screen.findByText('Includes security fixes. An admin can apply it.')).toBeTruthy();
    await settled();
  });
});

describe('a Roll back (from /recovery) on the sidebar card', () => {
  // Back on 0.6.0 after a Roll back from 0.6.1; 0.6.2 is on offer and has 0.6.1's security fixes.
  const at = (state: 'running' | 'worked' | 'failed'): UpdateStatus => ({
    ...STATUS,
    latest: '0.6.2',
    missedSecurity: ['0.6.1'],
    ...rollbackStatus(state),
  });
  const OFFER = 'Includes security fixes from 0.6.1 that this server is missing.';

  it('that worked is no failed update: the card shows the update on offer, not "rolled back" or recovery', async () => {
    sidebar(at('worked'));
    await screen.findByText(OFFER);
    expect(screen.queryByText(/Update rolled back|Update failed|Open recovery/)).toBeNull();
    await settled();
  });

  it('that failed says the Roll back failed, with the way to recovery', async () => {
    sidebar(at('failed'));
    const el = (await screen.findByText('Roll back failed')).closest('.v2-updcard') as HTMLElement;
    expect(el.getAttribute('href')).toBe('/recovery');
    expect(el.classList.contains('v2-updcard--alert')).toBe(true);
    expect(screen.queryByText(/Update rolled back|Update failed/)).toBeNull();
    await settled();
  });

  it('while it runs names the version it rolls back from, not an update to no version', async () => {
    sidebar(at('running'));
    await screen.findByText('Roll back from 0.6.1');
    expect(screen.queryByText(/Updating to/)).toBeNull();
    await settled();
  });
});
