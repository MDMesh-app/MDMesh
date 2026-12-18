import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { FormattedMessage, defineMessage, useIntl } from 'react-intl';
import type { ActiveRollout } from '../../api/rollout';
import { applyUpdate, checkForUpdates, setAutoUpdate, type UpdateStatus } from '../../api/updates';
import { useMayManageDeployment } from '../../auth/useMayManageDeployment';
import {
  Badge,
  Button,
  ButtonAnchor,
  Callout,
  Card,
  CardHeader,
  CopyField,
  CopyText,
  IconAlert,
  IconCheck,
  IconDatabaseBackup,
  IconDevices,
  IconHourglass,
  IconInfo,
  IconShield,
  IconUndo,
  KeyValueList,
  type KeyValueItem,
  Modal,
  Notice,
  RelativeTime,
  Skeleton,
  Stepper,
  Toggle,
  Tooltip,
  cx,
  formatRelative,
  LinkButton,
} from '../../ui';
import { rolloutActive } from '../../data/rollout';
import { applyRunning, type SupervisorState } from '../../data/useSupervisor';
import { entrySize, type ReleaseEntry } from '../../data/releaseNotes';
import { sectionSize, type Block } from '../../whatsnew/changelog';
import { InlineText, NotesList } from '../../whatsnew/NotesView';
import {
  agentAfterServerUpdate,
  applyOutcome,
  applyPhaseLabel,
  blockedText,
  joinVersions,
  lastCheckError,
  missedSecurityLink,
  missedSecurityText,
  outcomeFailed,
  safeReleaseUrl,
  unverifiedRelease,
  upToDate,
  updateOffer,
} from '../../data/updateStatus';

/** Apply phases in order (supervisor APPLY_PHASES before `done`). */
const PHASES = ['authorizing', 'backup', 'pull', 'recreate', 'healthcheck'] as const;
const PHASE_STEP: Record<(typeof PHASES)[number], string> = {
  authorizing: 'Authorize',
  backup: 'Back up',
  pull: 'Download',
  recreate: 'Restart',
  healthcheck: 'Health check',
};
/** Why the automatic-updates switch is read-only for everyone but the admin who runs the install. */
const AUTO_LOCKED_REASON = 'Only a super-admin, or the admin of a single-customer install, can change this.';
/** Source installs (APPLY_SUPPORTED=0) update from the shell: the documented commands (README, classic Settings). */
const MANUAL_STEPS = [
  { label: 'Docker, installed from source', cmd: './setup.sh --update' },
  { label: 'Native install', cmd: 'sudo ./setup.sh --update --native' },
] as const;

const DONE_NOTICE_MS = 24 * 60 * 60 * 1000;
const UPDATING_FROM_06 = 'https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#updating-from-06x';

function releasedOn(iso: string | null | undefined): string | null {
  if (!iso) return null;
  const t = Date.parse(iso);
  if (!Number.isFinite(t)) return null;
  return new Date(t).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
}

/** "3 minutes ago", "yesterday", or a date, for use mid-sentence. */
function ago(ms: number): string {
  return formatRelative(ms, Date.now(), 'long');
}

function channelLabel(ch: string | null | undefined): string | null {
  if (!ch) return null;
  return `${ch.charAt(0).toUpperCase()}${ch.slice(1)} channel`;
}

/** Up to this many items per group, and no Under the hood, while the notes are folded. */
const FOLDED_ITEMS = 3;
/** Notes longer than this (items and paragraphs, all entries) start folded. */
const FOLD_OVER = 6;

/** "22 Oct 2026" from a heading's date or an ISO time. */
function noteDate(d: string | null): string | null {
  if (!d) return null;
  const t = Date.parse(/^\d{4}-\d{2}-\d{2}$/.test(d) ? `${d}T12:00:00` : d);
  return Number.isFinite(t) ? new Date(t).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : null;
}

const noNavigation = () => {};
function NotesBlocks({ blocks, folded }: { blocks: Block[]; folded: boolean }) {
  return (
    <>
      {blocks.map((b, i) =>
        b.kind === 'list' ? (
          <NotesList
            key={i}
            items={folded ? b.items.slice(0, FOLDED_ITEMS) : b.items}
            onNavigate={noNavigation}
            className="v2-relnotes__list"
            links="feed"
          />
        ) : (
          <p key={i} className="v2-relnotes__p">
            <InlineText inlines={b.inlines} onNavigate={noNavigation} links="feed" />
          </p>
        ),
      )}
    </>
  );
}

/** One release: version and date, its one-line summary, then its items grouped under New, Fixes, Security and so on. */
function ReleaseNotesEntry({ entry, folded }: { entry: ReleaseEntry; folded: boolean }) {
  const headId = useId();
  const date = noteDate(entry.date);
  const groups = folded ? entry.groups.filter((g) => g.kind !== 'underTheHood') : entry.groups;
  return (
    <article className="v2-relnotes__entry" aria-labelledby={headId}>
      <header className="v2-relnotes__head">
        <h3 id={headId} className="v2-relnotes__version">
          {entry.version ? (
            <>
              Version <span className="v2-num">{entry.version}</span>
            </>
          ) : (
            'Release notes'
          )}
        </h3>
        {date ? <span className="v2-relnotes__date">{date}</span> : null}
        {entry.security ? (
          <Badge tone="alert" size="sm">
            Security fixes
          </Badge>
        ) : null}
      </header>
      {entry.headline ? (
        <p className="v2-relnotes__headline">
          <InlineText inlines={entry.headline} onNavigate={noNavigation} links="feed" />
        </p>
      ) : null}
      {!folded && entry.intro.length ? <NotesBlocks blocks={entry.intro} folded={false} /> : null}
      {groups.map((g, i) => (
        <div key={i} className="v2-relnotes__group">
          <h4 className="v2-eyebrow v2-relnotes__label">
            {g.title}
            <span className="v2-relnotes__count v2-num">{sectionSize(g)}</span>
          </h4>
          <NotesBlocks blocks={g.blocks} folded={folded} />
        </div>
      ))}
    </article>
  );
}

type FeedReader = typeof import('../../data/feedNotes');
/** The Markdown reader once its chunk has loaded (QrCode's pattern): later notes are read in the same render. */
let loadedReader: FeedReader | null = null;

/**
 * The ready release's notes as a short changelog: an entry per release, newest first. Long notes start folded (the
 * newest entry, a few items per group, no Under the hood) behind "Show all notes". The reader loads on first use (its
 * own chunk, vite.config.ts); if it can't, the notes show as their plain text.
 */
function ReleaseNotes({ status }: { status: UpdateStatus }) {
  const notes = status.release?.notes;
  const [reader, setReader] = useState<FeedReader | 'failed' | null>(loadedReader);
  useEffect(() => {
    if (reader || !notes?.trim()) return;
    let live = true;
    import('../../data/feedNotes')
      .then((m) => {
        loadedReader = m;
        if (live) setReader(m);
      })
      // The chunk failed to load (console upgraded under an open tab, network).
      .catch(() => {
        if (live) setReader('failed');
      });
    return () => {
      live = false;
    };
  }, [reader, notes]);
  const entries = useMemo(
    () => (reader && reader !== 'failed' ? reader.parseReleaseEntries(notes, status.latest, status.release?.publishedAt) : []),
    [reader, notes, status.latest, status.release?.publishedAt],
  );
  const total = entries.reduce((n, e) => n + entrySize(e), 0);
  const long = total > FOLD_OVER || entries.length > 1;
  const [open, setOpen] = useState(false);
  const id = useId();
  if (reader === 'failed' && notes?.trim()) {
    return (
      <div className="v2-relnotes">
        <p className="v2-relnotes__p v2-relnotes__plain">{notes.trim()}</p>
      </div>
    );
  }
  if (entries.length === 0) return null;
  const folded = long && !open;
  return (
    <div className="v2-relnotes-wrap">
      <div id={id} className="v2-relnotes">
        {(folded ? entries.slice(0, 1) : entries).map((e, i) => (
          <ReleaseNotesEntry key={i} entry={e} folded={folded} />
        ))}
      </div>
      {long ? (
        <LinkButton aria-expanded={open} aria-controls={id} onClick={() => setOpen((v) => !v)}>
          {open ? 'Show less' : `Show all notes (${total})`}
        </LinkButton>
      ) : null}
    </div>
  );
}

/** What an update does, one short point each, in the order it happens. */
const POINTS = [
  { Icon: IconHourglass, text: defineMessage({ id: 'settings.updates.plan.downtime', defaultMessage: 'About 2 minutes of downtime' }) },
  { Icon: IconDatabaseBackup, text: defineMessage({ id: 'settings.updates.plan.backup', defaultMessage: 'Database backed up first' }) },
  { Icon: IconUndo, text: defineMessage({ id: 'settings.updates.plan.rollback', defaultMessage: 'Rolls back on its own if it fails' }) },
  { Icon: IconDevices, text: defineMessage({ id: 'settings.updates.plan.devices', defaultMessage: 'Devices keep working and reconnect' }) },
];

/**
 * The Update dialog's body: what an update does (supervisor/apply.sh backs the database up first and rolls back on its
 * own on any failure), what it changes on this server right now, and the way back if the console doesn't return: the
 * recovery page, which the updater serves, not the server (docker/Caddyfile).
 */
function UpdatePlan({
  status: s,
  missed,
  rollout,
  releaseUrl,
}: {
  status: UpdateStatus;
  missed: readonly string[];
  rollout: ActiveRollout | null;
  releaseUrl: string | null;
}) {
  const intl = useIntl();
  const now: KeyValueItem[] = [
    {
      key: 'version',
      label: <FormattedMessage id="settings.updates.plan.version" defaultMessage="Version" />,
      value: `${s.current} → ${s.latest}`,
      mono: true,
    },
  ];
  if (missed.length > 0) {
    now.push({
      key: 'security',
      label: <FormattedMessage id="settings.updates.plan.security" defaultMessage="Security" />,
      value: (
        <FormattedMessage
          id="settings.updates.plan.securityValue"
          defaultMessage="Also brings {count, plural, one {security release} other {security releases}} {versions}"
          values={{ count: missed.length, versions: joinVersions(missed) }}
        />
      ),
    });
  }
  if (rolloutActive(rollout)) {
    now.push({
      key: 'rollout',
      label: <FormattedMessage id="settings.updates.plan.rollout" defaultMessage="Agent rollout" />,
      value: (
        <FormattedMessage
          id="settings.updates.plan.rolloutValue"
          defaultMessage="{version}, {stage, select, canary {Canary} other {Everyone else}} stage"
          values={{ version: rollout.targetVersion, stage: rollout.stage }}
        />
      ),
    });
  }
  return (
    <div className="v2-settings-plan">
      <ul className="v2-settings-plan__points">
        {POINTS.map(({ Icon, text }) => (
          <li key={text.id}>
            <span className="v2-settings-plan__tile" aria-hidden="true">
              <Icon size={14} />
            </span>
            <FormattedMessage {...text} />
          </li>
        ))}
      </ul>
      <div className="v2-settings-plan__part">
        <h3 className="v2-eyebrow">
          <FormattedMessage id="settings.updates.plan.now" defaultMessage="Right now" />
        </h3>
        <KeyValueList variant="facts" items={now} />
      </div>
      <div className="v2-settings-plan__part">
        <h3 className="v2-eyebrow">
          <FormattedMessage id="settings.updates.plan.keep" defaultMessage="Keep this" />
        </h3>
        <p className="v2-settings-modal-text">
          <FormattedMessage
            id="settings.updates.plan.recovery"
            defaultMessage="If the console doesn’t come back, recovery can roll it back to the backup."
          />
        </p>
        <CopyText value={`${window.location.origin}/recovery`} aria-label={intl.formatMessage({ id: 'settings.updates.plan.recoveryLabel', defaultMessage: 'Recovery address' })} />
        {releaseUrl ? (
          <a className="v2-settings-link v2-settings-plan__notes" href={releaseUrl} target="_blank" rel="noreferrer">
            <FormattedMessage id="settings.updates.plan.notes" defaultMessage="Full release notes ↗" />
          </a>
        ) : null}
      </div>
    </div>
  );
}

/** Settings → Updates: check, the ready release, apply with live progress, automatic updates. */
export function UpdatesSection({
  id,
  sup,
  rolloutHref,
  rollout,
}: {
  id: string;
  sup: SupervisorState;
  /** In-page link to the agent rollout section. */
  rolloutHref: string;
  /** The agent rollout on the same page, which the Update dialog names while it runs. */
  rollout: ActiveRollout | null;
}) {
  const { status: s, loaded, reachable } = sup;
  const [checking, setChecking] = useState(false);
  const [checkMsg, setCheckMsg] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const [starting, setStarting] = useState(false);
  const [applyErr, setApplyErr] = useState<string | null>(null);
  const [autoSaving, setAutoSaving] = useState(false);
  const [autoErr, setAutoErr] = useState<string | null>(null);
  // The supervisor refuses checking, updating, rolling back and the switch to anyone but the admin who runs the install
  // (v0.3.8: a super-admin, or the org admin of a single-customer install; the server's deploymentAdmin). Anyone else
  // sees the status only.
  const canManage = useMayManageDeployment();

  const checkNow = async () => {
    setChecking(true);
    setCheckMsg(null);
    const x = await checkForUpdates();
    setChecking(false);
    if (x) sup.setStatus(x);
    else setCheckMsg('Couldn’t check for updates. Try again in a minute.');
  };

  const applyNow = async () => {
    setStarting(true);
    setApplyErr(null);
    const r = await applyUpdate();
    setStarting(false);
    setConfirming(false);
    if (!r.ok) setApplyErr(r.error ?? ''); // the updater's reason, if it gave one
    void sup.refresh(); // shows the progress at once and polls every 3 s while it runs
  };

  const toggleAuto = async (next: boolean) => {
    setAutoSaving(true);
    setAutoErr(null);
    const r = await setAutoUpdate(next);
    setAutoSaving(false);
    if (!r.ok) {
      setAutoErr(r.error ? `Could not save: ${r.error}` : 'Could not save.');
      return;
    }
    sup.patch({ auto: next });
  };

  const apply = s?.apply ?? null;
  const running = applyRunning(s);
  // An update or a Roll back, and how it ended: a Roll back that worked ends rolled_back too, and is no failure.
  const outcome = applyOutcome(apply);
  const failed = outcomeFailed(outcome);
  const justDone =
    (outcome === 'updated' || outcome === 'rolledBack') &&
    !!apply?.finishedAt &&
    Date.now() - apply.finishedAt < DONE_NOTICE_MS;
  const canApply = s?.applySupported !== false;
  const lastError = lastCheckError(s);
  const releaseUrl = safeReleaseUrl(s?.release?.url);
  const offer = updateOffer(s);
  const nextAgent = agentAfterServerUpdate(s);
  const missed = offer?.missed ?? [];
  const missedLink = missedSecurityLink(missed, s?.release?.url);

  const header = (
    <CardHeader
      title="Updates"
      titleId={`${id}-title`}
      actions={
        !loaded ? null : s ? (
          <>
            <span className="v2-settings-meta">
              {s.checkedAt ? <RelativeTime value={s.checkedAt} style="long" prefix="Checked " /> : 'Not checked yet'}
            </span>
            {canManage ? (
              <Button size="sm" onClick={() => void checkNow()} disabled={running} pending={checking} pendingLabel="Checking">
                Check now
              </Button>
            ) : null}
          </>
        ) : (
          <Button size="sm" onClick={() => void sup.refresh()}>
            Retry
          </Button>
        )
      }
    />
  );

  return (
    <Card id={id} aria-labelledby={`${id}-title`} gap={12} className="v2-settings-card">
      {header}

      {!loaded ? (
        <div className="v2-settings-skel" role="status">
          <span className="v2-visually-hidden">Checking for updates</span>
          <Skeleton height="title" width="45%" />
          <Skeleton width="80%" />
        </div>
      ) : null}

      {loaded && !s ? (
        <Callout tone="info" icon={<IconInfo />}>
          The updater isn&rsquo;t reachable, so this console can&rsquo;t check for or install updates. It runs next to
          the server (the <span className="v2-mono">supervisor</span> service) and serves{' '}
          <span className="v2-mono">/update</span>.
        </Callout>
      ) : null}

      {s && !reachable ? (
        <p className="v2-settings-muted" role="status">
          Can&rsquo;t reach the updater right now. Showing the last state it reported.
        </p>
      ) : null}

      {/* An updater before 0.7.0 sends no supervisorUpdate: updates never move it, so it is moved once by hand. */}
      {s && canApply && !('supervisorUpdate' in s) ? (
        <Callout tone="warn" icon={<IconAlert />}>
          <FormattedMessage
            id="settings.updates.oldUpdater"
            defaultMessage="This install runs an updater from before 0.7.0, and updates don’t move it to newer versions. Move it once by hand: <link>Updating from 0.6.x</link>."
            values={{
              link: (chunks) => (
                <a className="v2-settings-link" href={UPDATING_FROM_06} target="_blank" rel="noreferrer">
                  {chunks}
                </a>
              ),
            }}
          />
        </Callout>
      ) : null}
      {s?.supervisorUpdate?.state === 'running' ? (
        <p className="v2-settings-muted" role="status">
          <FormattedMessage
            id="settings.updates.updaterUpdating"
            defaultMessage="The updater is updating itself to {version}."
            values={{ version: <span className="v2-num">{s.supervisorUpdate.to}</span> }}
          />
        </p>
      ) : null}
      {s?.supervisorUpdate?.state === 'failed' ? (
        <Callout tone="warn" icon={<IconAlert />}>
          <FormattedMessage
            id="settings.updates.updaterUpdateFailed"
            defaultMessage="The updater couldn’t update itself from {from} to {to}: {error}. Its log is <mono>supervisor-update.log</mono> in the install directory."
            values={{
              from: <span className="v2-num">{s.supervisorUpdate.from}</span>,
              to: <span className="v2-num">{s.supervisorUpdate.to}</span>,
              error: s.supervisorUpdate.error ?? '',
              mono: (chunks) => <span className="v2-mono">{chunks}</span>,
            }}
          />
        </Callout>
      ) : null}

      {checkMsg ? (
        <Callout tone="alert" role="alert" icon={<IconAlert />}>
          {checkMsg}
        </Callout>
      ) : null}
      {s && lastError && !checkMsg ? (
        <Callout tone="warn" icon={<IconAlert />}>
          The last check failed: {lastError}
        </Callout>
      ) : null}
      {applyErr !== null ? (
        <Callout tone="alert" role="alert" icon={<IconAlert />}>
          The update didn&rsquo;t start{applyErr ? <>: {applyErr}</> : '.'}
        </Callout>
      ) : null}

      {/* Apply in progress: live phase, polled every 3 s. */}
      {s && running && apply ? (
        <div className="v2-settings-upd v2-settings-upd--busy">
          <div className="v2-settings-upd__titleline">
            <span className="v2-settings-upd__title">
              {outcome === 'rollingBack' ? (
                <FormattedMessage
                  id="settings.updates.rollbackRunning"
                  defaultMessage="Roll back from MDMesh {version}"
                  values={{ version: <span className="v2-num">{apply.fromVersion}</span> }}
                />
              ) : (
                <>
                  Updating to MDMesh <span className="v2-num">{apply.toVersion}</span>
                </>
              )}
            </span>
            {apply.trigger === 'auto' ? <Badge tone="neutral" size="md">Started automatically</Badge> : null}
          </div>
          {apply.phase === 'rollback' ? null : (
            <Stepper
              aria-label="Update progress"
              steps={PHASES.map((p) => PHASE_STEP[p])}
              current={Math.max(0, PHASES.indexOf(apply.phase as (typeof PHASES)[number]))}
            />
          )}
          {/* Amber when an update is undoing itself; a Roll back the admin chose is no warning. */}
          <p
            className={cx('v2-settings-upd__line', apply.phase === 'rollback' && outcome !== 'rollingBack' && 'is-warn')}
            role="status"
            aria-live="polite"
          >
            {applyPhaseLabel(apply.phase)}
            {apply.startedAt ? ` Started ${ago(apply.startedAt)}.` : null}
          </p>
          {apply.error ? <p className="v2-settings-upd__line is-warn">{apply.error}</p> : null}
          <p className="v2-settings-upd__help">
            The console may stop answering for a minute while the server restarts. This page keeps checking and
            catches up on its own.
          </p>
        </div>
      ) : null}

      {/* The last update failed or rolled itself back, or a Roll back failed. */}
      {s && failed && apply ? (
        <div className="v2-settings-upd v2-settings-upd--alert" role="alert">
          <span className="v2-settings-upd__title">
            {outcome === 'rollbackFailed' ? (
              <FormattedMessage
                id="settings.updates.rollbackFailed"
                defaultMessage="The Roll back from MDMesh {version} failed"
                values={{ version: <span className="v2-num">{apply.fromVersion}</span> }}
              />
            ) : (
              <>
                The update to <span className="v2-num">{apply.toVersion}</span>
                {outcome === 'updateRolledBack' ? ' was rolled back' : ' failed'}
              </>
            )}
          </span>
          <p className="v2-settings-upd__help">
            {outcome === 'rollbackFailed' ? (
              <FormattedMessage
                id="settings.updates.rollbackFailedHelp"
                defaultMessage="It didn’t finish: the detail below says where it stopped and what to do."
              />
            ) : outcome === 'updateRolledBack' ? (
              <>
                It didn&rsquo;t pass its checks, so the server went back to{' '}
                <span className="v2-num">{apply.fromVersion}</span> and its database backup.
              </>
            ) : s.rollback === null ? (
              // Its own rollback used the backup (supervisor 0.6.3+): Roll back would be refused.
              <FormattedMessage
                id="settings.updates.failedNoRollback"
                defaultMessage="It stopped and could not roll back on its own. Roll back has no backup left to restore: the detail below says what to do."
              />
            ) : s.rollback && s.rollback.from !== apply.toVersion ? (
              // It stopped before it armed its own backup: Roll back would undo the update before this one.
              <FormattedMessage
                id="settings.updates.failedNothingChanged"
                defaultMessage="It stopped before it changed anything, so there is nothing to roll back: the detail below says why."
              />
            ) : (
              <>It stopped and could not roll back on its own. Recovery can roll it back to the backup.</>
            )}
            {apply.finishedAt ? <> Finished {ago(apply.finishedAt)}.</> : null}
          </p>
          {apply.error ? <p className="v2-settings-upd__error v2-mono">{apply.error}</p> : null}
          <div className="v2-settings-upd__actions">
            <ButtonAnchor href="/recovery" size="lg">
              Open recovery
            </ButtonAnchor>
          </div>
        </div>
      ) : null}

      {/* A refused Update or Roll back: nothing ran, so no failure and nothing to recover. */}
      {s && s.refused && !running ? (
        <Callout tone="info" role="status" icon={<IconInfo />}>
          <FormattedMessage
            id="settings.updates.refused"
            defaultMessage="{trigger, select, rollback {A Roll back} other {An update}} {ago} didn’t start: {reason}"
            values={{ trigger: s.refused.trigger, ago: ago(s.refused.at), reason: s.refused.reason }}
          />
        </Callout>
      ) : null}

      {s && justDone && apply && !running ? (
        <Callout tone="ok" role="status" icon={<IconCheck />}>
          <span className="v2-settings-callout-row">
            <span>
              {outcome === 'rolledBack' ? (
                <FormattedMessage
                  id="settings.updates.rolledBack"
                  defaultMessage="Rolled back from {from} to MDMesh {to} {ago}. Reload to use the {to} console."
                  values={{
                    from: <span className="v2-num">{apply.fromVersion}</span>,
                    to: <span className="v2-num">{apply.toVersion}</span>,
                    ago: ago(apply.finishedAt as number),
                  }}
                />
              ) : (
                <>
                  Updated to MDMesh <span className="v2-num">{apply.toVersion}</span>{' '}
                  {ago(apply.finishedAt as number)}. Reload to use the new console.
                </>
              )}
            </span>
            <Button size="sm" onClick={() => window.location.reload()}>
              Reload
            </Button>
          </span>
        </Callout>
      ) : null}

      {/* The offered release skips over security releases this server never got (the supervisor's missedSecurity, from
          the verified manifest). Amber, not red: nothing failed, and the update below includes the fixes. */}
      {s && s.latest && missed.length > 0 && !running ? (
        <Notice
          tone="warn"
          icon={<IconShield size={16} />}
          title="Missing security fixes"
          className="v2-settings-secnotice"
          action={
            missedLink ? (
              <a className="v2-settings-link" href={missedLink.href} target="_blank" rel="noreferrer">
                {missedLink.label} ↗
              </a>
            ) : undefined
          }
        >
          <p>{missedSecurityText(missed, s.current, s.latest, offer?.kind === 'blocked')}</p>
        </Notice>
      ) : null}

      {/* A release is ready. */}
      {s && offer?.kind === 'ready' && !running ? (
        <div className="v2-settings-upd v2-settings-upd--ready">
          <div className="v2-settings-upd__titleline">
            <span className="v2-settings-upd__title">
              MDMesh <span className="v2-num">{s.latest}</span> is ready
            </span>
            {s.verified ? (
              <Badge tone="ok" size="md" icon={<IconCheck size={12} />}>
                Signature verified
              </Badge>
            ) : (
              <Badge tone="warn" size="md" icon={<IconAlert size={12} />}>
                Signature not verified
              </Badge>
            )}
            {channelLabel(s.channel) || releasedOn(s.release?.publishedAt) ? (
              <span className="v2-settings-meta">
                {[channelLabel(s.channel), releasedOn(s.release?.publishedAt) && `released ${releasedOn(s.release?.publishedAt)}`]
                  .filter(Boolean)
                  .join(' · ')}
              </span>
            ) : null}
          </div>

          <ReleaseNotes status={s} />

          {canApply ? (
            // What an update does is said once, in its dialog. Without the Update button a line says who can update;
            // the unverified warning stays.
            <div className="v2-settings-upd__actions">
              {canManage ? (
                <Button
                  variant="primary"
                  size="lg"
                  disabled={!s.verified || starting}
                  onClick={() => setConfirming(true)}
                >
                  Update server and console
                </Button>
              ) : null}
              {releaseUrl ? (
                <a className="v2-settings-link" href={releaseUrl} target="_blank" rel="noreferrer">
                  Full release notes ↗
                </a>
              ) : null}
              {!canManage ? (
                <span className="v2-settings-upd__help v2-settings-upd__sentence">
                  Only a super-admin, or the admin of a single-customer install, can update.
                </span>
              ) : null}
              {!s.verified ? (
                <span className="v2-settings-upd__help v2-settings-upd__sentence is-alert">
                  The release signature could not be verified, so it can’t be installed.
                </span>
              ) : null}
            </div>
          ) : (
            <div className="v2-settings-manual">
              <p className="v2-settings-upd__help">
                <FormattedMessage
                  id="settings.updates.manualIntro"
                  defaultMessage="This server doesn’t update itself from the console. Update it from the server’s shell, in the MDMesh folder:"
                />
              </p>
              {MANUAL_STEPS.map((m) => (
                <div key={m.label} className="v2-settings-manual__row">
                  <span className="v2-settings-manual__label">{m.label}</span>
                  <CopyField value={m.cmd} aria-label={`${m.label} update command`} />
                </div>
              ))}
              {releaseUrl ? (
                <a className="v2-settings-link" href={releaseUrl} target="_blank" rel="noreferrer">
                  Full release notes ↗
                </a>
              ) : null}
            </div>
          )}
          {/* The new release's agent waits for its server (the rule Agent rollout follows too: agentAfterServerUpdate).
              When the updater already offers it (the running release is unknown), Agent rollout offers it now. */}
          {nextAgent ? (
            <p className="v2-settings-upd__help">
              The release carries agent <span className="v2-num">{nextAgent}</span>. Once the server runs it,{' '}
              <a href={rolloutHref}>roll it out to devices</a>.
            </p>
          ) : null}
        </div>
      ) : null}

      {/* A newer release this updater can't install: why, and what to do, instead of an update or "the latest". */}
      {s && offer?.kind === 'blocked' && !running ? (
        // Quiet, as in the sidebar and on the Overview, unless it leaves security fixes missing (the notice above).
        <Callout tone={offer.missed.length > 0 ? 'warn' : 'info'} icon={offer.missed.length > 0 ? <IconAlert /> : <IconInfo />}>
          MDMesh <span className="v2-num">{offer.latest}</span> can&rsquo;t be installed on this server. {blockedText(s)}
        </Callout>
      ) : null}

      {/* Nothing newer: not on offer, blocked, or found unverified. */}
      {s && upToDate(s) && !running ? (
        <div className="v2-settings-uptodate">
          <span className="v2-settings-uptodate__icon" aria-hidden="true">
            <IconCheck size={12} />
          </span>
          <span>
            MDMesh <span className="v2-num">{s.current}</span> is the latest release
            {channelLabel(s.channel) ? ` on the ${channelLabel(s.channel)?.toLowerCase()}` : ''}.
          </span>
        </div>
      ) : null}
      {s && unverifiedRelease(s) ? (
        <Callout tone="warn" icon={<IconAlert />}>
          MDMesh <span className="v2-num">{s.latest}</span> was found, but its signature couldn&rsquo;t be verified, so it
          won&rsquo;t be offered or installed.
        </Callout>
      ) : null}

      {/* Automatic updates: only where the updater can apply (APPLY_SUPPORTED); stored in its auto.json. */}
      {s && canApply ? (
        <div className="v2-settings-auto">
          <div className="v2-settings-auto__text">
            <span id={`${id}-auto`} className="v2-settings-auto__label">
              Install updates automatically
            </span>
            <span id={`${id}-auto-help`} className="v2-settings-auto__help">
              Verified releases install within a few hours of release. Unverified releases never install on their
              own.
            </span>
            {canManage ? null : (
              <span id={`${id}-auto-locked`} className="v2-visually-hidden">
                {AUTO_LOCKED_REASON}
              </span>
            )}
          </div>
          {canManage ? (
            <Toggle
              aria-labelledby={`${id}-auto`}
              aria-describedby={`${id}-auto-help`}
              checked={!!s.auto}
              disabled={autoSaving}
              onChange={(v) => void toggleAuto(v)}
            />
          ) : (
            // Read-only, not `disabled`: it stays focusable so keyboard users get the reason too (aria-disabled).
            <Tooltip content={AUTO_LOCKED_REASON}>
              <Toggle
                className="is-locked"
                aria-labelledby={`${id}-auto`}
                aria-describedby={`${id}-auto-help ${id}-auto-locked`}
                aria-disabled="true"
                checked={!!s.auto}
                onClick={(e) => e.preventDefault()}
                onChange={() => {}}
              />
            </Tooltip>
          )}
          {s.auto && s.autoSkipped && s.autoSkipped === s.latest ? (
            <p className="v2-settings-auto__note">
              Automatic updates won&rsquo;t install <span className="v2-num">{s.autoSkipped}</span> again, because its
              last update failed or was rolled back.{' '}
              {canManage ? 'Update installs it by hand; a newer release installs on its own.' : 'A newer release installs on its own.'}
            </p>
          ) : null}
          {autoErr ? (
            <p className="v2-settings-auto__note is-alert" role="alert">
              {autoErr}
            </p>
          ) : null}
        </div>
      ) : null}

      <Modal
        open={confirming}
        onClose={() => !starting && setConfirming(false)}
        role="alertdialog"
        size="sm"
        dismissOnBackdrop={!starting}
        title={`Update to MDMesh ${s?.latest ?? ''}?`}
        // Cancel, not the recovery address: the first control in the body would otherwise take focus.
        initialFocus={cancelRef}
        footer={
          <>
            <Button ref={cancelRef} size="lg" onClick={() => setConfirming(false)} disabled={starting}>
              Cancel
            </Button>
            <Button variant="primary" size="lg" onClick={() => void applyNow()} pending={starting} pendingLabel="Starting">
              Update now
            </Button>
          </>
        }
      >
        {s ? <UpdatePlan status={s} missed={missed} rollout={rollout} releaseUrl={releaseUrl} /> : null}
      </Modal>
    </Card>
  );
}
