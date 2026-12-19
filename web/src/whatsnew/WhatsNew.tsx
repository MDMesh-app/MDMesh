// The What's new dialog: a release's CHANGELOG.md section, once per version per browser after sign-in (seen.ts), and
// again from Settings (useWhatsNew). Mounted by AppShell, so never over the sign-in or set-password page.
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import { useAuth } from '../auth/AuthContext';
import { applyRunning, useSupervisor } from '../data/useSupervisor';
import { Button, ButtonAnchor } from '../ui/Button';
import { cx } from '../ui/cx';
import { fmtDate } from '../ui/format';
import { Modal } from '../ui/Modal';
import { useStickyValue } from '../ui/useStickyValue';
import { BUILD_VERSION, loadGap, releaseNotesUrl, whatsNewTarget, type ReleaseGap, type WhatsNewTarget } from './bundle';
import { digest } from './digest';
import type { ReleaseView } from './ReleaseView';
import { markSeen, markShownByItself, whatsNewOnSignIn } from './seen';
import './WhatsNew.css';

export interface WhatsNewApi {
  /** The notes this console has for the running version; null while unknown or when it has none. */
  target: WhatsNewTarget | null;
  open: () => void;
}

const Ctx = createContext<WhatsNewApi | null>(null);

/** What's new for Settings; null outside the signed-in shell. */
export function useWhatsNew(): WhatsNewApi | null {
  return useContext(Ctx);
}

interface Shown {
  target: WhatsNewTarget;
  /** Null when the notes couldn't be loaded. */
  gap: ReleaseGap | null;
  /** ReleaseView, from its own chunk (a dialog shown once per version); null when it couldn't be loaded. */
  View: typeof ReleaseView | null;
}

const messages = defineMessages<{ since: { since: string; count: number } }>({
  since: {
    id: 'whatsNew.dialog.since',
    defaultMessage: 'Since {since} in this browser: {count, plural, one {# release} other {# releases}}.',
  },
});

export function WhatsNewProvider({ children }: { children: ReactNode }) {
  const { status, loaded } = useSupervisor();
  const serverVersion = status?.current;
  // Until the supervisor answers, the server's version isn't known (a dev build's Unreleased needs none).
  const target = useMemo(
    () => (loaded ? whatsNewTarget([serverVersion, BUILD_VERSION]) : whatsNewTarget([])),
    [loaded, serverVersion],
  );
  // Releases the console knows of, whose notes it may not carry: the server's, and the one the last update came from.
  // A Roll back's fromVersion is newer than the version it went back to, so not in its gap.
  const apply = status?.apply;
  const from = apply && apply.trigger !== 'rollback' ? apply.fromVersion : null;
  const known = useMemo(() => [serverVersion, from], [serverVersion, from]);
  const [shown, setShown] = useState<Shown | null>(null);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  /** Whether it opened. */
  const show = useCallback(
    async (t: WhatsNewTarget, auto: boolean) => {
      const [gap, View] = await Promise.all([loadGap(t, known), import('./ReleaseView').then((m) => m.ReleaseView, () => null)]);
      if (!mounted.current || (auto && !(gap && View))) return false;
      // Seen once it is on screen: notes that never load are not marked, and open on the next page load.
      markSeen(t.id);
      setShown({ target: t, gap, View });
      return true;
    },
    [known],
  );

  // Once per version, after sign-in: once the server has accepted the session (a stored sign-in can be expired, and
  // the sign-in page would replace the dialog), and not while an update is still applying (the version is about to
  // change).
  const { sessionConfirmed } = useAuth();
  const decided = useRef<string | null>(null);
  const updating = applyRunning(status);
  useEffect(() => {
    if (!target || !sessionConfirmed || updating || decided.current === target.id) return;
    decided.current = target.id;
    const what = whatsNewOnSignIn(target.id);
    if (what === 'fresh') markSeen(target.id);
    if (what === 'show') {
      // Once per page load: a server version that changes later (a late or newer answer) doesn't open it again.
      markShownByItself();
      // Notes that didn't load opened nothing: a version the server reports later may still open it.
      void show(target, true).then((opened) => {
        if (!opened) markShownByItself(false);
      });
    }
  }, [target, sessionConfirmed, updating, show]);

  const api = useMemo<WhatsNewApi>(
    () => ({
      target,
      open: () => {
        if (target) void show(target, false);
      },
    }),
    [target, show],
  );

  return (
    <Ctx.Provider value={api}>
      {children}
      <WhatsNewDialog shown={shown} onClose={() => setShown(null)} />
    </Ctx.Provider>
  );
}

function WhatsNewDialog({ shown: current, onClose }: { shown: Shown | null; onClose: () => void }) {
  // The last notes shown stay rendered while the dialog animates closed.
  const shown = useStickyValue(current);
  // Focus starts at the top of the notes, so a long release opens at its title, not scrolled down to the buttons.
  const startRef = useRef<HTMLDivElement>(null);
  const intl = useIntl();
  const gap = shown?.gap;
  const View = shown?.View;
  const d = useMemo(() => (gap ? digest(gap.sections) : null), [gap]);
  const t = shown?.target;
  const releases = gap ? gap.sections.length + gap.missing.length : 0;
  const title = !t ? '' : t.version === null ? 'What’s new (unreleased)' : `What’s new in ${t.version}`;
  const description = !t
    ? undefined
    : t.version === null
      ? 'Not released yet: this dev build shows the Unreleased notes.'
      : gap?.since && releases > 1
        ? intl.formatMessage(messages.since, { since: gap.since, count: releases })
        : fmtDate(gap?.sections[0].date)
          ? `Released ${fmtDate(gap?.sections[0].date)}.`
          : undefined;
  return (
    <Modal
      open={current !== null}
      onClose={onClose}
      // Tabs need the width; a short run reads at the notes' measure (md: about 75 characters a line).
      size={d && !d.flat ? 'lg' : 'md'}
      // Tabs keep one height (the body scrolls), so the dialog doesn't jump from tab to tab.
      className={cx('v2-whatsnew-modal', d && !d.flat && 'v2-whatsnew-modal--tabs')}
      title={title}
      description={description}
      initialFocus={startRef}
      footer={
        t ? (
          <>
            <ButtonAnchor href={releaseNotesUrl(t)} target="_blank" rel="noopener noreferrer">
              {t.version === null ? 'CHANGELOG.md on GitHub ↗' : 'Full release notes on GitHub ↗'}
            </ButtonAnchor>
            <Button variant="primary" onClick={onClose}>
              Done
            </Button>
          </>
        ) : null
      }
    >
      <div ref={startRef} tabIndex={-1} className="v2-whatsnew__start">
        {gap && d && View ? (
          <View gap={gap} digest={d} onNavigate={onClose} />
        ) : (
          <p className="v2-whatsnew__p">Couldn’t load the release notes. Read them on GitHub.</p>
        )}
      </div>
    </Modal>
  );
}
