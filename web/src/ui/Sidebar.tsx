import { createElement, Fragment, useId, useRef, useState } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { Link, NavLink } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import { useMayManageDeployment } from '../auth/useMayManageDeployment';
import { serverAddress } from '../api/client';
import { roleLabel } from '../auth/roleLabel';
import type { NavItemContribution } from '../ext/types';
import { ChangePasswordModal } from '../pages/settings/ChangePasswordModal';
import { useTheme, type ThemePreference } from './theme';
import type { UpdateStatus } from '../api/updates';
import { useSupervisor } from '../data/useSupervisor';
import {
  applyOutcome,
  applyPhaseLabel,
  blockedShort,
  missedSecurityShort,
  outcomeFailed,
  rollbackCardMessages,
  updateOffer,
} from '../data/updateStatus';
import { ExtensionBoundary } from '../ext/ExtensionBoundary';
import { useContributions } from '../ext/useContributions';
import { paths, UPDATES_HREF } from '../routes';
import * as DM from '@radix-ui/react-dropdown-menu';
import { usePrefetchRoute } from '../ext/usePrefetchRoute';
import { IconChevronsUpDown } from './icons';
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

/**
 * The sidebar's server-update card, above the account row: a status dot and "Server update 0.1.15", one short line,
 * and the action. When the update brings security fixes from releases this server skipped, the dot is amber, the
 * title "Update 0.1.15" and the line says which. The Overview's Server card says the same in the same words; both
 * lead to Settings → Updates. Hidden when there is nothing to say.
 */
function UpdateCard({ status, onNavigate }: { status: UpdateStatus | null; onNavigate?: () => void }) {
  // Only the admin who runs the install may update; anyone else is told so instead of how long it takes.
  const canUpdate = useMayManageDeployment();
  const intl = useIntl();
  if (!status) return null;
  const apply = status.apply;
  // A Roll back that worked is no failure: the card goes on to what is on offer.
  const outcome = applyOutcome(apply);
  const active = outcome === 'updating' || outcome === 'rollingBack';
  const failed = outcomeFailed(outcome);

  if (active && apply) {
    return (
      <Link to={UPDATES_HREF} className="v2-updcard" onClick={onNavigate}>
        <span className="v2-updcard__title">
          <span className="v2-updcard__dot is-warn" aria-hidden="true" />
          {outcome === 'rollingBack' ? (
            intl.formatMessage(rollbackCardMessages.running, { version: apply.fromVersion })
          ) : (
            <>Updating to {apply.toVersion}</>
          )}
        </span>
        <span className="v2-updcard__text">{applyPhaseLabel(apply.phase)}</span>
        <span className="v2-updcard__action">View progress</span>
      </Link>
    );
  }
  if (failed && apply) {
    return (
      <a href="/recovery" className="v2-updcard">
        <span className="v2-updcard__title">
          <span className="v2-updcard__dot is-alert" aria-hidden="true" />
          {outcome === 'rollbackFailed'
            ? intl.formatMessage(rollbackCardMessages.failed)
            : outcome === 'updateRolledBack'
              ? 'Update rolled back'
              : 'Update failed'}
        </span>
        {apply.error ? <span className="v2-updcard__text">{apply.error}</span> : null}
        <span className="v2-updcard__action">Open recovery</span>
      </a>
    );
  }
  const offer = updateOffer(status);
  if (!offer) return null;
  // Found but not installable here: quiet, unless it leaves security fixes missing (amber, and it says so).
  if (offer.kind === 'blocked') {
    return (
      <Link to={UPDATES_HREF} className="v2-updcard" onClick={onNavigate}>
        <span className="v2-updcard__title">
          <span className={cx('v2-updcard__dot', offer.missed.length > 0 ? 'is-warn' : 'is-idle')} aria-hidden="true" />
          {offer.latest} can&rsquo;t be installed
        </span>
        <span className="v2-updcard__text">{blockedShort(status, offer.missed)}</span>
        <span className="v2-updcard__action">See why</span>
      </Link>
    );
  }
  const how =
    status.applySupported === false
      ? 'Update from the server shell.'
      : canUpdate
        ? 'About 2 minutes to apply.'
        : 'An admin can apply it.';
  // The update skips over security releases (verified manifest only): amber, and the card says which. Who can apply
  // it, or how, still shows where it isn't this admin's one click.
  const missed = offer.missed;
  if (missed.length > 0) {
    return (
      <Link to={UPDATES_HREF} className="v2-updcard" onClick={onNavigate}>
        <span className="v2-updcard__title">
          <span className="v2-updcard__dot is-warn" aria-hidden="true" />
          Update {status.latest}
        </span>
        <span className="v2-updcard__text">
          {missedSecurityShort(missed)}
          {status.applySupported === false || !canUpdate ? ` ${how}` : null}
        </span>
        <span className="v2-updcard__action">Review update</span>
      </Link>
    );
  }
  return (
    <Link to={UPDATES_HREF} className="v2-updcard" onClick={onNavigate}>
      <span className="v2-updcard__title">
        <span className={cx('v2-updcard__dot', status.verified ? 'is-ok' : 'is-warn')} aria-hidden="true" />
        Server update {status.latest}
      </span>
      <span className="v2-updcard__text">
        {status.verified ? 'Verified release.' : 'Signature not verified.'} {how}
      </span>
      <span className="v2-updcard__action">Review update</span>
    </Link>
  );
}

const accountMessages = defineMessages<
  Record<'account' | 'theme' | 'light' | 'dark' | 'system' | 'changePassword' | 'signOut', NoMessageValues> & {
    signedInTo: { host: string };
  }
>({
  account: { id: 'sidebar.account', defaultMessage: 'Account:', description: 'Read before the user’s name' },
  signedInTo: { id: 'sidebar.account.signedInTo', defaultMessage: 'Signed in to {host}' },
  theme: { id: 'sidebar.account.theme', defaultMessage: 'Theme' },
  light: { id: 'sidebar.account.theme.light', defaultMessage: 'Light' },
  dark: { id: 'sidebar.account.theme.dark', defaultMessage: 'Dark' },
  system: { id: 'sidebar.account.theme.system', defaultMessage: 'System', description: 'Follow the computer’s setting' },
  changePassword: { id: 'sidebar.account.changePassword', defaultMessage: 'Change password' },
  signOut: { id: 'sidebar.account.signOut', defaultMessage: 'Sign out' },
});
const THEMES = ['light', 'dark', 'system'] as const satisfies readonly ThemePreference[];

function hostOf(address: string): string {
  try {
    return new URL(address).host;
  } catch {
    return address;
  }
}

/**
 * The signed-in user's row (name and role), and its menu: the server you are signed in to, the theme (Light, Dark,
 * or System, as in Settings), Change password and Sign out.
 */
function AccountMenu() {
  const intl = useIntl();
  const { user, signOut } = useAuth();
  const { preference, setPreference } = useTheme();
  const name = user?.login || user?.name || '—';
  const role = roleLabel(intl, user);
  const [open, setOpen] = useState(false);
  const [pwOpen, setPwOpen] = useState(false);
  const [pwSession, setPwSession] = useState(0);
  // Change password opens once the menu has closed and focus is back on this row, so the dialog returns it here.
  const pwNext = useRef(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const themeLabel = useId();
  return (
    <>
      <DM.Root modal={false} open={open} onOpenChange={setOpen}>
        <DM.Trigger
          ref={trigger}
          className="v2-account"
          onClick={(e) => {
            // A click with no pointer behind it (a screen reader's activation) toggles, as on Menu.
            if (e.detail === 0) setOpen((o) => !o);
          }}
        >
          <span className="v2-account__avatar" aria-hidden="true">
            {name.slice(0, 1).toUpperCase()}
          </span>
          <span className="v2-account__who">
            <span className="v2-account__name">
              <span className="v2-visually-hidden">{intl.formatMessage(accountMessages.account)} </span>
              {name}
            </span>
            {role ? (
              <span className="v2-account__role">
                <span className="v2-visually-hidden">, </span>
                {role}
              </span>
            ) : null}
          </span>
          <IconChevronsUpDown />
        </DM.Trigger>
        <DM.Portal>
          <DM.Content
            className="v2-menu__popup v2-acctmenu"
            side="top"
            align="start"
            sideOffset={8}
            collisionPadding={8}
            loop
            onCloseAutoFocus={(e) => {
              if (!pwNext.current) return;
              pwNext.current = false;
              e.preventDefault();
              trigger.current?.focus();
              setPwSession((n) => n + 1);
              setPwOpen(true);
            }}
          >
            <DM.Label className="v2-acctmenu__who">
              {intl.formatMessage(accountMessages.signedInTo, { host: hostOf(serverAddress()) })}
            </DM.Label>
            <div className="v2-acctmenu__theme">
              <span id={themeLabel}>{intl.formatMessage(accountMessages.theme)}</span>
              <DM.RadioGroup
                className="v2-acctmenu__seg"
                aria-labelledby={themeLabel}
                value={preference}
                onValueChange={(v) => setPreference(v as ThemePreference)}
              >
                {THEMES.map((t) => (
                  // The menu stays open, so the choice shows at once, as on a segmented control.
                  <DM.RadioItem key={t} value={t} className="v2-acctmenu__segitem" onSelect={(e) => e.preventDefault()}>
                    {intl.formatMessage(accountMessages[t])}
                  </DM.RadioItem>
                ))}
              </DM.RadioGroup>
            </div>
            <DM.Item className="v2-menu__item" disabled={!user} onSelect={() => (pwNext.current = true)}>
              {intl.formatMessage(accountMessages.changePassword)}
            </DM.Item>
            <DM.Separator className="v2-menu__sep" />
            <DM.Item className="v2-menu__item" onSelect={() => void signOut()}>
              {intl.formatMessage(accountMessages.signOut)}
            </DM.Item>
          </DM.Content>
        </DM.Portal>
      </DM.Root>
      <ChangePasswordModal key={pwSession} open={pwOpen} user={user} onClose={() => setPwOpen(false)} />
    </>
  );
}

export interface SidebarProps {
  /** Called when a link is followed (closes the mobile drawer). */
  onNavigate?: () => void;
  id?: string;
  className?: string;
}

const groupMessages = defineMessages<Record<NavGroup, NoMessageValues>>({
  fleet: { id: 'sidebar.group.fleet', defaultMessage: 'Fleet', description: 'Sidebar group: the devices and what runs on them' },
  admin: { id: 'sidebar.group.admin', defaultMessage: 'Admin', description: 'Sidebar group: people and the server' },
});
type NavGroup = NonNullable<NavItemContribution['group']>;
const GROUPS: readonly NavGroup[] = ['fleet', 'admin'];

/**
 * The left column: wordmark, main nav in two labelled groups (Fleet, then Admin) (--nav-item rows; hovering or focusing one starts loading its page), the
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
  const intl = useIntl();
  const uid = useId();

  return (
    <nav id={id} aria-label="Main" className={cx('v2-sidebar', className)}>
      <Link to={paths.overview} className="v2-sidebar__brand" onClick={onNavigate}>
        <Wordmark />
      </Link>
      <div className="v2-sidebar__nav">
        {GROUPS.map((group) => {
          const items = navItems.filter((e) => (e.contribution.group ?? 'fleet') === group);
          if (items.length === 0) return null;
          const labelId = `${uid}-${group}`;
          return (
            <Fragment key={group}>
              <span id={labelId} className="v2-sidebar__label">
                {intl.formatMessage(groupMessages[group])}
              </span>
              {/* role="list": Safari drops a list's semantics when its markers are hidden. */}
              <ul role="list" className="v2-sidebar__group" aria-labelledby={labelId}>
                {items.map((entry) => {
                  const { to, label, icon, badge } = entry.contribution;
                  return (
                    <li key={entry.key}>
                      <NavLink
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
                    </li>
                  );
                })}
              </ul>
            </Fragment>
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
