import { createElement, Fragment, Suspense, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { Link, NavLink } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import { useMayManageDeployment } from '../auth/useMayManageDeployment';
import { serverAddress } from '../api/client';
import { useServerReach } from '../api/connection';
import { roleLabel } from '../auth/roleLabel';
import { lazyComponent, loadComponent, preloadComponent, type NavItemContribution } from '../ext/types';
import { THEME_PREFERENCES, themeMessages, useTheme, type ThemePreference } from './theme';
import type { UpdateStatus } from '../api/updates';
import { useSupervisor } from '../data/useSupervisor';
import { useToast } from './toast';
import {
  applyOutcome,
  applyPhaseLabel,
  blockedShort,
  missedSecurityShort,
  offerHasSecurity,
  outcomeFailed,
  rollbackCardMessages,
  updateOffer,
} from '../data/updateStatus';
import { ExtensionBoundary } from '../ext/ExtensionBoundary';
import { CORE_NAV_MESSAGES } from '../ext/core/nav';
import { useContributions } from '../ext/useContributions';
import { paths, UPDATES_HREF } from '../routes';
import * as DM from '@radix-ui/react-dropdown-menu';
import { usePrefetchRoute } from '../ext/usePrefetchRoute';
import { IconChevronsUpDown, IconKey, IconSignOut } from './icons';
import { StatusDot } from './Status';
import { Tooltip } from './Tooltip';
import { CommandDeckTrigger } from './CommandPalette';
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
  const security = useMemo(() => offerHasSecurity(status), [status]);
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
          dot={security ? 'warn' : 'idle'}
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
  if (security) {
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

const accountMessages = defineMessages<
  Record<
    | 'account'
    | 'theme'
    | 'changePassword'
    | 'changePasswordFailed'
    | 'reloadHint'
    | 'signOut'
    | 'serverUnreachable'
    | 'scopeAll'
    | 'scopeLimited',
    NoMessageValues
  >
>({
  account: { id: 'sidebar.account', defaultMessage: 'Account:', description: 'Read before the user’s name' },
  theme: { id: 'sidebar.account.theme', defaultMessage: 'Theme' },
  changePassword: { id: 'sidebar.account.changePassword', defaultMessage: 'Change password' },
  changePasswordFailed: { id: 'sidebar.account.changePasswordFailed', defaultMessage: 'Couldn’t open Change password' },
  reloadHint: {
    id: 'sidebar.account.reloadHint',
    defaultMessage: 'The console was probably updated while this tab was open. Reload to get the current version.',
  },
  signOut: { id: 'sidebar.account.signOut', defaultMessage: 'Sign out' },
  serverUnreachable: { id: 'sidebar.account.unreachable', defaultMessage: 'Unreachable' },
  scopeAll: { id: 'sidebar.account.scopeAll', defaultMessage: 'All devices' },
  scopeLimited: { id: 'sidebar.account.scopeLimited', defaultMessage: 'Scoped access' },
});
const updateAvailableMsg = defineMessages<{
  version: { version: string };
  versionOnly: { version: string };
  versionWithChannel: { version: string; channel: string };
}>({
  version: { id: 'sidebar.account.updateBadge', defaultMessage: 'Update {version}' },
  versionOnly: { id: 'sidebar.account.versionOnly', defaultMessage: 'v{version}' },
  versionWithChannel: { id: 'sidebar.account.versionWithChannel', defaultMessage: 'v{version} · {channel}' },
});

function hostOf(address: string): string {
  try {
    return new URL(address).host;
  } catch {
    return address;
  }
}

// Its own chunk: the dialog pulls in the ui/ barrel (and Radix Select and Popover), which the shell doesn't need.
// Fetched when the menu opens and rendered once it is in, so a failed download is a toast, not a crashed console.
const ChangePasswordModal = lazyComponent(() => import('../pages/settings/ChangePasswordModal'), 'ChangePasswordModal');

/**
 * The signed-in user's row (name and role), and its menu: the server you are signed in to, the theme (Light, Dark,
 * or Match system, as in Settings), Change password and Sign out.
 */
function AccountMenu({ update }: { update: UpdateStatus | null }) {
  const intl = useIntl();
  const { user, signOut } = useAuth();
  const reach = useServerReach();
  const { preference, setPreference } = useTheme();
  const name = user?.login || user?.name || '—';
  const role = roleLabel(intl, user);
  const host = hostOf(serverAddress());
  const offer = update ? updateOffer(update) : null;
  const scope = user?.allDevicesAvailable === false || user?.allConfigAvailable === false
    ? intl.formatMessage(accountMessages.scopeLimited)
    : intl.formatMessage(accountMessages.scopeAll);
  const toast = useToast();
  const [open, setOpen] = useState(false);
  const [pwOpen, setPwOpen] = useState(false);
  const [pwSession, setPwSession] = useState(0);
  // Change password opens once the menu has closed and focus is back on this row, so the dialog returns it here.
  const pwNext = useRef(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const themeLabel = useId();
  const whoId = useId();
  return (
    <>
      <DM.Root
        modal={false}
        open={open}
        onOpenChange={(o) => {
          setOpen(o);
          if (o) preloadComponent(ChangePasswordModal);
        }}
      >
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
            // The server is said with the menu: arrow keys never land on it.
            aria-describedby={whoId}
            onCloseAutoFocus={(e) => {
              if (!pwNext.current) return;
              pwNext.current = false;
              e.preventDefault();
              trigger.current?.focus();
              loadComponent(ChangePasswordModal).then(
                () => {
                  setPwSession((n) => n + 1);
                  setPwOpen(true);
                },
                () =>
                  toast.push(
                    'err',
                    intl.formatMessage(accountMessages.changePasswordFailed),
                    intl.formatMessage(accountMessages.reloadHint),
                  ),
              );
            }}
          >
            <DM.Label id={whoId} className="v2-acctmenu__head">
              <Tooltip content={host}>
                <span className="v2-acctmenu__who">
                  <StatusDot tone={reach.reachable ? 'ok' : 'alert'} size={7} />
                  <span className="v2-visually-hidden">
                    <FormattedMessage
                      id="sidebar.account.signedInTo"
                      defaultMessage="Signed in to {host}"
                      values={{ host }}
                    />
                  </span>
                  <code className="v2-acctmenu__host" aria-hidden="true">
                    {host}
                  </code>
                  {!reach.reachable ? (
                    <span className="v2-acctmenu__badge is-warn">
                      {intl.formatMessage(accountMessages.serverUnreachable)}
                    </span>
                  ) : null}
                </span>
              </Tooltip>
              {update ? (
                <span className="v2-acctmenu__meta">
                  <span className="v2-acctmenu__ellipsis">
                    {update.channel
                      ? intl.formatMessage(updateAvailableMsg.versionWithChannel, {
                          version: update.current,
                          channel: update.channel,
                        })
                      : intl.formatMessage(updateAvailableMsg.versionOnly, { version: update.current })}
                  </span>
                  {offer ? (
                    <span className="v2-acctmenu__badge is-warn">
                      {intl.formatMessage(updateAvailableMsg.version, { version: offer.latest })}
                    </span>
                  ) : null}
                </span>
              ) : null}
              <span className="v2-acctmenu__meta">
                {role ? <span className="v2-acctmenu__badge">{role}</span> : null}
                <Tooltip content={user?.email || scope}>
                  <span className="v2-acctmenu__ellipsis">{user?.email || scope}</span>
                </Tooltip>
              </span>
            </DM.Label>
            <div className="v2-acctmenu__theme">
              <span id={themeLabel}>{intl.formatMessage(accountMessages.theme)}</span>
              <DM.RadioGroup
                className="v2-acctmenu__seg"
                aria-labelledby={themeLabel}
                value={preference}
                onValueChange={(v) => setPreference(v as ThemePreference)}
              >
                {THEME_PREFERENCES.map((t) => (
                  // The menu stays open, so the choice shows at once, as on a segmented control.
                  <DM.RadioItem key={t} value={t} className="v2-acctmenu__segitem" onSelect={(e) => e.preventDefault()}>
                    <span className="v2-acctmenu__seglabel">{intl.formatMessage(themeMessages[t])}</span>
                  </DM.RadioItem>
                ))}
              </DM.RadioGroup>
            </div>
            <DM.Item className="v2-menu__item" disabled={!user} onSelect={() => (pwNext.current = true)}>
              <span className="v2-menu__icon" aria-hidden="true">
                <IconKey size={15} />
              </span>
              {intl.formatMessage(accountMessages.changePassword)}
            </DM.Item>
            <DM.Separator className="v2-menu__sep" />
            <DM.Item className="v2-menu__item" onSelect={() => void signOut()}>
              <span className="v2-menu__icon" aria-hidden="true">
                <IconSignOut size={15} />
              </span>
              {intl.formatMessage(accountMessages.signOut)}
            </DM.Item>
          </DM.Content>
        </DM.Portal>
      </DM.Root>
      {pwSession > 0 ? (
        <Suspense fallback={null}>
          <ChangePasswordModal key={pwSession} open={pwOpen} user={user} onClose={() => setPwOpen(false)} />
        </Suspense>
      ) : null}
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
      <CommandDeckTrigger onOpen={onNavigate} />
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
                  const text =
                    entry.extension.core && entry.contribution.id in CORE_NAV_MESSAGES
                      ? intl.formatMessage(CORE_NAV_MESSAGES[entry.contribution.id as keyof typeof CORE_NAV_MESSAGES])
                      : label;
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
                            <span className="v2-navitem__label">{text}</span>
                            <ExtensionBoundary entry={entry} fallback="none">
                              {createElement(badge)}
                            </ExtensionBoundary>
                          </>
                        ) : (
                          text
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
        <AccountMenu update={update} />
      </div>
    </nav>
  );
}
