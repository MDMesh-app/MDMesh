import { createElement, useMemo, useState, type ReactNode } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { Link, NavLink } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import { useMayManageDeployment } from '../auth/useMayManageDeployment';
import { useTheme } from './theme';
import type { UpdateStatus } from '../api/updates';
import { useSupervisor } from '../data/useSupervisor';
import {
  applyOutcome,
  applyPhaseLabel,
  blockedShort,
  missedSecurityShort,
  offerHasSecurityNotes,
  outcomeFailed,
  rollbackCardMessages,
  updateOffer,
} from '../data/updateStatus';
import { ExtensionBoundary } from '../ext/ExtensionBoundary';
import { useContributions } from '../ext/useContributions';
import { paths, UPDATES_HREF } from '../routes';
import * as DM from '@radix-ui/react-dropdown-menu';
import { usePrefetchRoute } from '../ext/usePrefetchRoute';
import { IconChevronDown, IconMoon, IconSignOut, IconSun } from './icons';
import { cx } from './cx';
import './Menu.css';
import './Sidebar.css';

/** MDMesh wordmark: ink square + "MDM" 600 + "esh" 400 secondary, at the card-title size. */
export function Wordmark({ size = 17, className }: { size?: 17 | 18; className?: string }) {
  return (
    <span className={cx('v2-wordmark', size === 18 && 'v2-wordmark--18', className)} role="img" aria-label="MDMesh">
      <span className="v2-wordmark__mark" aria-hidden="true" />
      <span aria-hidden="true">
        MDM<span className="v2-wordmark__esh">esh</span>
      </span>
    </span>
  );
}

const cardMessages = defineMessages<{ securityTag: NoMessageValues; securityFixes: NoMessageValues }>({
  securityTag: { id: 'updates.card.securityTag', defaultMessage: 'Security' },
  securityFixes: { id: 'updates.card.securityFixes', defaultMessage: 'Includes security fixes.' },
});

/** The card's look: plain (raised), amber for missing security fixes, a running update or Roll back, a failed one. */
type CardTone = 'plain' | 'sec' | 'busy' | 'alert';

/** The card's title row (status dot, title, the Security tag), its one line and its action, drawn as a button. */
function UpdateCardBody({ dot, title, text, action, security = false }: {
  dot: 'ok' | 'warn' | 'idle' | 'busy' | 'alert';
  title: ReactNode;
  text: ReactNode;
  action: string;
  security?: boolean;
}) {
  const intl = useIntl();
  return (
    <>
      <span className="v2-updcard__title">
        <span className={`v2-updcard__dot is-${dot}`} aria-hidden="true" />
        {title}
        {security ? (
          <>
            {/* The link's name reads "Update 0.1.15, Security", not "0.1.15Security". */}
            <span className="v2-visually-hidden">, </span>
            <span className="v2-updcard__tag">{intl.formatMessage(cardMessages.securityTag)}</span>
          </>
        ) : null}
      </span>
      {text ? <span className="v2-updcard__text">{text}</span> : null}
      <span className="v2-updcard__action">{action}</span>
    </>
  );
}

const cardClass = (tone: CardTone) => cx('v2-updcard', tone !== 'plain' && `v2-updcard--${tone}`);

/**
 * The sidebar's server-update card, above the account row: the whole card is the link to Settings → Updates (or to
 * /recovery after a failed update), with a status dot, the title, one short line and the action. An update with
 * security fixes (releases it skips over, or a Security section in its own notes) turns the card amber, with a
 * Security tag and an ink button. Hidden when there is nothing to say.
 */
function UpdateCard({ status, onNavigate }: { status: UpdateStatus | null; onNavigate?: () => void }) {
  // Only the admin who runs the install may update; anyone else is told so instead of how long it takes.
  const canUpdate = useMayManageDeployment();
  const intl = useIntl();
  const notesSecurity = useMemo(() => offerHasSecurityNotes(status), [status]);
  if (!status) return null;
  const apply = status.apply;
  // A Roll back that worked is no failure: the card goes on to what is on offer.
  const outcome = applyOutcome(apply);
  const active = outcome === 'updating' || outcome === 'rollingBack';
  const failed = outcomeFailed(outcome);

  if (active && apply) {
    return (
      <Link to={UPDATES_HREF} className={cardClass('busy')} onClick={onNavigate}>
        <UpdateCardBody
          dot="busy"
          title={
            outcome === 'rollingBack'
              ? intl.formatMessage(rollbackCardMessages.running, { version: apply.fromVersion })
              : `Updating to ${apply.toVersion}`
          }
          text={applyPhaseLabel(apply.phase)}
          action="View progress"
        />
      </Link>
    );
  }
  if (failed && apply) {
    return (
      <a href="/recovery" className={cardClass('alert')}>
        <UpdateCardBody
          dot="alert"
          title={
            outcome === 'rollbackFailed'
              ? intl.formatMessage(rollbackCardMessages.failed)
              : outcome === 'updateRolledBack'
                ? 'Update rolled back'
                : 'Update failed'
          }
          text={apply.error}
          action="Open recovery"
        />
      </a>
    );
  }
  const offer = updateOffer(status);
  if (!offer) return null;
  // Found but not installable here: quiet, unless it leaves security fixes missing (amber dot, and it says so).
  if (offer.kind === 'blocked') {
    return (
      <Link to={UPDATES_HREF} className={cardClass('plain')} onClick={onNavigate}>
        <UpdateCardBody
          dot={offer.missed.length > 0 ? 'warn' : 'idle'}
          title={<>{offer.latest} can&rsquo;t be installed</>}
          text={blockedShort(status, offer.missed)}
          action="See why"
        />
      </Link>
    );
  }
  const how =
    status.applySupported === false
      ? 'Update from the server shell.'
      : canUpdate
        ? 'About 2 minutes to apply.'
        : 'An admin can apply it.';
  // Security fixes (verified releases only): the ones it skips over by name, else the offered release's own. Who can
  // apply it, or how, still shows where it isn't this admin's one click.
  const missed = offer.missed;
  if (missed.length > 0 || notesSecurity) {
    return (
      <Link to={UPDATES_HREF} className={cardClass('sec')} onClick={onNavigate}>
        <UpdateCardBody
          dot="warn"
          security
          title={`Update ${offer.latest}`}
          text={
            <>
              {missed.length > 0 ? missedSecurityShort(missed) : intl.formatMessage(cardMessages.securityFixes)}
              {status.applySupported === false || !canUpdate ? ` ${how}` : null}
            </>
          }
          action="Review update"
        />
      </Link>
    );
  }
  return (
    <Link to={UPDATES_HREF} className={cardClass('plain')} onClick={onNavigate}>
      <UpdateCardBody
        dot={status.verified ? 'ok' : 'warn'}
        title={`Server update ${offer.latest}`}
        text={`${status.verified ? 'Verified release.' : 'Signature not verified.'} ${how}`}
        action="Review update"
      />
    </Link>
  );
}

/** The signed-in user's row: their login, and a menu with the theme switch and Sign out. */
function AccountMenu() {
  const { user, signOut } = useAuth();
  const { theme, toggleTheme } = useTheme();
  const nextTheme = theme === 'dark' ? 'light' : 'dark';
  const name = user?.login || user?.name || '—';
  const [open, setOpen] = useState(false);
  return (
    <DM.Root modal={false} open={open} onOpenChange={setOpen}>
      <DM.Trigger
        className="v2-account"
        onClick={(e) => {
          // A click with no pointer behind it (a screen reader's activation) toggles, as on Menu.
          if (e.detail === 0) setOpen((o) => !o);
        }}
      >
        <span className="v2-account__avatar" aria-hidden="true">
          {name.slice(0, 1).toUpperCase()}
        </span>
        <span className="v2-account__name">
          <span className="v2-visually-hidden">Account: </span>
          {name}
        </span>
        <IconChevronDown />
      </DM.Trigger>
      <DM.Portal>
        <DM.Content className="v2-menu__popup" side="top" align="start" sideOffset={4} collisionPadding={8} loop>
          <DM.Item className="v2-menu__item" onSelect={toggleTheme}>
            <span className="v2-menu__icon" aria-hidden="true">
              {theme === 'dark' ? <IconSun /> : <IconMoon />}
            </span>
            Switch to {nextTheme} mode
          </DM.Item>
          <DM.Separator className="v2-menu__sep" />
          <DM.Item className="v2-menu__item" onSelect={() => void signOut()}>
            <span className="v2-menu__icon" aria-hidden="true">
              <IconSignOut />
            </span>
            Sign out
          </DM.Item>
        </DM.Content>
      </DM.Portal>
    </DM.Root>
  );
}

export interface SidebarProps {
  /** Called when a link is followed (closes the mobile drawer). */
  onNavigate?: () => void;
  id?: string;
  className?: string;
}

/**
 * The left column: wordmark, main nav (--nav-item rows; hovering or focusing one starts loading its page), the
 * server-update card when there is one, and the account row (theme and sign out in its menu).
 * The nav is the registry's `nav.item` slot (core's items are ext/core/nav.ts), filtered by the user's role.
 */
export function Sidebar({ onNavigate, id, className }: SidebarProps) {
  const navItems = useContributions('nav.item');
  const prefetch = usePrefetchRoute();
  // The shell's shared status (at the fastest cadence any mounted consumer asks for: 30 min for the sidebar alone,
  // every minute in a versioned build because of ReloadPrompt, fast while an apply runs); hidden while the
  // supervisor is unreachable.
  const supervisor = useSupervisor();
  const update = supervisor.reachable ? supervisor.status : null;

  return (
    <nav id={id} aria-label="Main" className={cx('v2-sidebar', className)}>
      <Link to={paths.overview} className="v2-sidebar__brand" onClick={onNavigate}>
        <Wordmark />
      </Link>
      <div className="v2-sidebar__nav">
        {navItems.map((entry) => {
          const { to, label, icon, badge } = entry.contribution;
          return (
            <NavLink
              key={entry.key}
              to={to}
              end={to === paths.overview}
              className={({ isActive }) => cx('v2-navitem', isActive && 'is-active')}
              onClick={onNavigate}
              onPointerEnter={() => prefetch(to)}
              onFocus={() => prefetch(to)}
            >
              <ExtensionBoundary entry={entry} fallback="none">
                {createElement(icon)}
              </ExtensionBoundary>
              {badge ? (
                <>
                  <span className="v2-navitem__label">{label}</span>
                  <ExtensionBoundary entry={entry} fallback="none">
                    {createElement(badge)}
                  </ExtensionBoundary>
                </>
              ) : (
                label
              )}
            </NavLink>
          );
        })}
      </div>
      <div className="v2-sidebar__foot">
        <UpdateCard status={update} onNavigate={onNavigate} />
        <AccountMenu />
      </div>
    </nav>
  );
}
