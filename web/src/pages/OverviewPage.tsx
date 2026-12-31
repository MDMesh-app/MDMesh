import { useMemo, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import type { ConfigSyncSummary } from '../api/configSync';
import type { ConfigurationLookup, DeviceView } from '../api/devices';
import type { ActiveRollout } from '../api/rollout';
import type { UpdateStatus } from '../api/updates';
import { rolloutStalledOn } from '../data/rollout';
import { useSyncNow } from '../data/useSyncNow';
import { LOAD_DEVICES_FAILED } from '../data/useDevices';
import { useNow } from '../data/useNow';
import { useLanding } from '../data/useLanding';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { CoreOverviewProvider } from '../ext/core/overview';
import { OverviewRows, OverviewStats, useHasExtensionStats } from '../ext/hosts/OverviewCards';
import { useCurrentUser, usePermission } from '../ext/permissions';
import { paths } from '../routes';
import {
  ActivityList,
  ActivityRow,
  AttentionList,
  Button,
  ButtonLink,
  Card,
  CardHeader,
  CountMeta,
  DeviceIdentity,
  DeviceInspectorDrawer,
  EmptyState,
  ErrorState,
  FleetSummary,
  InspectorStage,
  NumberedSteps,
  Grid,
  GridCell,
  IconCheck,
  IconPlus,
  IconSync,
  PageHeader,
  RelativeTime,
  Segmented,
  StackedBar,
  StatCell,
  StatGrid,
  Skeleton,
  SkeletonRows,
  STATUS_META,
  deriveDeviceKind,
  useStickyValue,
  type AttentionItem,
  type BarSegment,
  type StatNote,
} from '../ui';
import { eventView } from './overview/eventView';
import { ServerCard } from './overview/ServerCard';
import { countFleet, type FleetCounts, type SyncCheck } from '../data/fleetHealth';
import { wipedOnlyLine } from './configurations/sync';
import { bucketOf, reasonFor, topReason, type ConfigIssue } from './overview/attention';
import { useOverviewData, type ActivityItem, type OverviewData } from './overview/useOverviewData';
import './OverviewPage.css';

/** Rows in "Needs attention" and "Recent activity". */
const ATTENTION_ROWS = 6;
const ACTIVITY_ROWS = 8;
/** Settings sections the Overview links to (Settings side-nav anchors). */
const SETTINGS_ROLLOUT = `${paths.settings}#agent-rollout`;

const plural = (n: number, one: string, many: string) => (n === 1 ? one : many);
const Num = ({ children }: { children: ReactNode }) => <span className="v2-num">{children}</span>;

const messages = defineMessages<{
  offlineChecking: { count: number };
  offlineCheckFailed: { count: number };
  offlinePartly: { count: number };
  moreChecking: NoMessageValues;
  moreFailed: NoMessageValues;
  morePartly: NoMessageValues;
  moreNone: NoMessageValues;
  moreFound: { count: number; shown: string };
  allOnline: NoMessageValues;
  allClearTitle: NoMessageValues;
  noIssuesLoadedTitle: NoMessageValues;
  outsideScheduleLegend: NoMessageValues;
  outsideScheduleTitle: NoMessageValues;
  noIssuesTitle: NoMessageValues;
  allOutsideSchedule: { count: number };
  allOutsideScheduleCapped: { count: number; total: number };
  allOnlineCappedComplete: { shown: number; total: number };
  allOnlineCappedLate: { shown: number; total: number };
  allOnlineCappedChecking: { shown: number; total: number };
  allOnlineCappedFailed: { shown: number; total: number };
  allOnlineCappedPartly: { shown: number; total: number };
  mixedOnlineAndQuiet: { online: number; quiet: number };
  mixedOnlineAndQuietChecking: { online: number; quiet: number };
  mixedOnlineAndQuietFailed: { online: number; quiet: number };
  mixedOnlineAndQuietPartly: { online: number; quiet: number };
  mixedOnlineAndQuietCapped: { online: number; quiet: number; total: number };
  subtitleOutsideScheduleSuffix: { count: number };
  subtitleCappedSuffix: { loaded: number; total: number };
  show: NoMessageValues;
  checking: NoMessageValues;
  allInSync: NoMessageValues;
  applyFailed: { count: number };
  fromLast: NoMessageValues;
  atLast: { state: string };
}>({
  offlineChecking: {
    id: 'overview.subtitle.offlineChecking',
    defaultMessage: '{count, plural, one {# device is} other {# devices are}} offline. Checking configuration sync on the others',
  },
  offlineCheckFailed: {
    id: 'overview.subtitle.offlineCheckFailed',
    defaultMessage: '{count, plural, one {# device is} other {# devices are}} offline. Configuration sync could not be checked.',
  },
  offlinePartly: {
    id: 'overview.subtitle.offlinePartly',
    defaultMessage: '{count, plural, one {# device is} other {# devices are}} offline. Configuration sync was only partly checked.',
  },
  moreChecking: { id: 'overview.attention.checking', defaultMessage: 'Checking the online devices' },
  moreFailed: { id: 'overview.attention.checkFailed', defaultMessage: 'Couldn’t check the online devices' },
  morePartly: { id: 'overview.attention.partly', defaultMessage: 'Not all online devices were checked' },
  moreNone: { id: 'overview.attention.none', defaultMessage: 'No online device needs attention' },
  moreFound: { id: 'overview.attention.found', defaultMessage: '{count, plural, one {{shown} online needs attention} other {{shown} online need attention}}' },
  allOnline: { id: 'overview.attention.allOnline', defaultMessage: 'Every device is online.' },
  allClearTitle: { id: 'overview.attention.allClearTitle', defaultMessage: 'All clear' },
  noIssuesLoadedTitle: {
    id: 'overview.attention.noIssuesLoadedTitle',
    defaultMessage: 'No issues in loaded devices',
  },
  outsideScheduleLegend: { id: 'overview.fleet.outsideSchedule', defaultMessage: 'Outside schedule' },
  outsideScheduleTitle: { id: 'overview.attention.outsideScheduleTitle', defaultMessage: 'Outside schedule' },
  noIssuesTitle: { id: 'overview.attention.noIssuesTitle', defaultMessage: 'No issues found' },
  allOutsideSchedule: {
    id: 'overview.subtitle.allOutsideSchedule',
    defaultMessage: '{count, plural, one {# device is outside its connectivity schedule.} other {All # devices are outside their connectivity schedule.}}',
  },
  allOutsideScheduleCapped: {
    id: 'overview.subtitle.allOutsideScheduleCapped',
    defaultMessage: 'All {count} loaded devices are outside their connectivity schedule (of {total} enrolled).',
  },
  allOnlineCappedComplete: {
    id: 'overview.subtitle.allOnlineCappedComplete',
    defaultMessage: 'All {shown} loaded devices are online and in sync ({total} enrolled).',
  },
  allOnlineCappedLate: {
    id: 'overview.subtitle.allOnlineCappedLate',
    defaultMessage: 'All {shown} loaded devices are online ({total} enrolled).',
  },
  allOnlineCappedChecking: {
    id: 'overview.subtitle.allOnlineCappedChecking',
    defaultMessage: 'All {shown} loaded devices are online ({total} enrolled). Checking configuration sync',
  },
  allOnlineCappedFailed: {
    id: 'overview.subtitle.allOnlineCappedFailed',
    defaultMessage: 'All {shown} loaded devices are online ({total} enrolled). Configuration sync could not be checked.',
  },
  allOnlineCappedPartly: {
    id: 'overview.subtitle.allOnlineCappedPartly',
    defaultMessage: 'All {shown} loaded devices are online ({total} enrolled). Configuration sync was only partly checked.',
  },
  mixedOnlineAndQuiet: {
    id: 'overview.subtitle.mixedOnlineAndQuiet',
    defaultMessage: '{online} online and in sync, {quiet} outside schedule.',
  },
  mixedOnlineAndQuietChecking: {
    id: 'overview.subtitle.mixedOnlineAndQuietChecking',
    defaultMessage: '{online} online, {quiet} outside schedule. Checking configuration sync',
  },
  mixedOnlineAndQuietFailed: {
    id: 'overview.subtitle.mixedOnlineAndQuietFailed',
    defaultMessage: '{online} online, {quiet} outside schedule. Configuration sync could not be checked.',
  },
  mixedOnlineAndQuietPartly: {
    id: 'overview.subtitle.mixedOnlineAndQuietPartly',
    defaultMessage: '{online} online, {quiet} outside schedule. Configuration sync was only partly checked.',
  },
  mixedOnlineAndQuietCapped: {
    id: 'overview.subtitle.mixedOnlineAndQuietCapped',
    defaultMessage: '{online} online and {quiet} outside schedule among the first loaded of {total} enrolled.',
  },
  subtitleOutsideScheduleSuffix: {
    id: 'overview.subtitle.outsideScheduleSuffix',
    defaultMessage: ', and {count} outside schedule',
  },
  subtitleCappedSuffix: {
    id: 'overview.subtitle.cappedSuffix',
    defaultMessage: ' among the first {loaded} of {total} enrolled',
  },
  show: { id: 'overview.attention.show', defaultMessage: 'Show' },
  checking: { id: 'overview.byConfiguration.checking', defaultMessage: 'Checking sync' },
  allInSync: { id: 'overview.sync.all', defaultMessage: 'All in sync' },
  applyFailed: { id: 'overview.sync.applyFailed', defaultMessage: '{count} apply failed' },
  fromLast: { id: 'overview.sync.fromLast', defaultMessage: 'From the last check' },
  atLast: { id: 'overview.byConfiguration.atLast', defaultMessage: '{state} at the last check' },
});

/** Overview. Classic: pages/DashboardPage.tsx. */
export function OverviewPage() {
  const intl = useIntl();
  const data = useOverviewData();
  const now = useNow(30_000);
  // Enrolling writes to devices (ext/core/access.ts).
  const canEnroll = usePermission(CORE_ACTION_ACCESS.editDevices);
  const { devices, issues, isChecked } = data;
  const [inspectedId, setInspectedId] = useState<number | null>(null);
  const inspectedDevice = useMemo(
    () => (inspectedId == null ? null : devices.find((d) => d.id === inspectedId) ?? null),
    [inspectedId, devices],
  );
  const shownInspected = useStickyValue(inspectedDevice);
  const configList = useMemo(
    () =>
      Object.values(data.configurations).sort((a, b) =>
        a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' }),
      ),
    [data.configurations],
  );

  const counts = useMemo(() => countFleet(devices, (d) => bucketOf(d, issues, now), isChecked), [devices, issues, isChecked, now]);
  // What the counts can claim: with no device online there is nothing to check, and one that has come online or moved
  // to another configuration since the last check isn't covered by it.
  const live = counts.online + counts.attention + counts.unchecked;
  const syncCheck: SyncCheck =
    data.loadedAt === null
      ? data.syncCheck
      : live === 0
        ? 'complete'
        : data.syncCheck === 'complete' && counts.unchecked > 0
          ? 'partial'
          : data.syncCheck;

  // Attention or offline (a wiped device is neither): configuration problems first, then the longest silent (classic
  // order).
  const needsAttention = useMemo(
    () =>
      devices
        .filter((d) => {
          const b = bucketOf(d, issues, now);
          return b === 'attention' || b === 'offline';
        })
        .sort((a, b) => Number(!!issues[b.id]) - Number(!!issues[a.id]) || (a.lastUpdate ?? 0) - (b.lastUpdate ?? 0)),
    [devices, issues, now],
  );

  const inspectedIndex = useMemo(
    () => (inspectedId == null ? -1 : needsAttention.findIndex((d) => d.id === inspectedId)),
    [inspectedId, needsAttention],
  );

  // The first load failed: nothing is known, so the cards say so instead of showing an empty fleet.
  const unknown = data.loadedAt === null && !!data.error;
  // The fleet, its subtitle and Needs attention appear together, once the sync check has answered or after a second.
  // Landed without it, the card keeps one line for what the check finds, so no row moves; Show, or the next list, lays
  // it out in full.
  const { loadedAt } = data;
  const { landed, late, release } = useLanding(loadedAt !== null, syncCheck);
  const [seen, setSeen] = useState(loadedAt);
  if (loadedAt !== seen) {
    setSeen(loadedAt);
    if (syncCheck !== 'pending') release();
  }
  const loadingList = data.loading && loadedAt === null;
  const firstLoad = loadingList || (loadedAt !== null && !landed);
  // Nothing enrolled yet: the first-run steps instead of a fleet of zeros.
  // Only for someone who sees the whole fleet (a scoped user's empty view says nothing about the fleet) and may enroll;
  // anyone else gets the cards' own "No devices yet".
  const user = useCurrentUser();
  const firstRun = !firstLoad && !unknown && data.total === 0 && canEnroll && !!user?.allDevices;
  const extensionStats = useHasExtensionStats();
  // Online (and healthy) and Needs attention rest on the sync check: unknown until it has answered.
  const claimed = (n: number) => (syncCheck === 'pending' || syncCheck === 'failed' ? null : n);
  const atLeast = syncCheck === 'partial';

  // Core's cards, which the contributions in ext/core/overview.tsx pick out; extensions' cards are placed among them.
  const core = {
    sync: <SyncStat summary={data.summary} failed={data.summaryFailed} />,
    rollout: data.rollout ? <RolloutStat rollout={data.rollout} update={data.update} /> : null,
    needsAttention: (
      <NeedsAttention
        loading={firstLoad}
        unknown={unknown}
        rows={needsAttention}
        issues={issues}
        now={now}
        syncCheck={syncCheck}
        partly={data.syncCheck === 'partial'}
        found={counts.attention}
        late={late}
        onShow={release}
        hasDevices={devices.length > 0}
        allWiped={devices.length > 0 && counts.wiped === devices.length}
        outsideScheduleCount={counts.outsideSchedule}
        onlineCount={counts.online + counts.unchecked}
        loadedCount={devices.length}
        totalCount={data.total}
        activeId={inspectedId}
        onInspect={(d) => setInspectedId(d.id)}
      />
    ),
    byConfiguration: (
      <ByConfiguration
        devices={devices}
        configurations={data.configurations}
        summary={data.summary}
        summaryFailed={data.summaryFailed}
        loading={loadingList}
        unknown={unknown}
      />
    ),
    recentActivity: <RecentActivity activity={unknown ? null : data.activity} appNames={data.appNames} unknown={unknown} />,
    server: (
      <ServerCard
        status={data.update}
        loadedAt={data.loadedAt}
        nextAt={data.nextAt}
        error={data.error}
        loading={data.loading}
        syncCheck={syncCheck}
        onRefresh={data.refresh}
      />
    ),
  };

  return (
    <CoreOverviewProvider parts={core}>
      <PageHeader
        title="Overview"
        className="v2-ov-header"
        subtitle={landed ? <Subtitle data={data} counts={counts} syncCheck={syncCheck} now={now} /> : null}
        actions={
          canEnroll ? (
            <ButtonLink to={paths.enroll} variant="primary" size="lg" icon={<IconPlus />}>
              Enroll device
            </ButtonLink>
          ) : null
        }
      />

      {data.error ? (
        <ErrorState
          thing="the fleet"
          detail={data.error === LOAD_DEVICES_FAILED ? undefined : data.error}
          note={data.loadedAt !== null ? 'Showing the last data loaded.' : undefined}
          onRetry={data.refresh}
        />
      ) : null}

      {/* First run: no device yet, so no dashboard of zeros, the three steps to the first one instead. */}
      {firstRun ? (
        <Card aria-labelledby="v2-ov-first" className="v2-ov-first">
          <CardHeader
            title="Enroll your first device"
            titleId="v2-ov-first"
            subtitle="The fleet, its health and its activity show here once a device reports in."
          />
          <NumberedSteps
            steps={[
              <>
                Pick what new devices get in <Link to={paths.configurations}>Configurations</Link> (the default one works to
                start).
              </>,
              <>Make an enrollment code on the Enroll page.</>,
              <>Factory-reset the device and scan the code at its welcome screen, or type the token on a device that's set up.</>,
            ]}
          />
          <div>
            <ButtonLink to={paths.enroll} variant="primary" icon={<IconPlus />}>
              Enroll device
            </ButtonLink>
          </div>
        </Card>
      ) : null}
      {/* First run hides the fleet and core's stats (all zeros), not an extension's: those may be about anything. */}
      {firstRun && extensionStats ? (
        <Card aria-label="Fleet status" className="v2-ov-stats">
          <StatGrid>
            <OverviewStats extensionsOnly />
          </StatGrid>
        </Card>
      ) : null}

      {/* The 12-column page grid + docked push-in inspector aligned with the top Fleet / Configuration-in-sync row. */}
      <InspectorStage
        open={inspectedDevice !== null}
        inspector={
          <DeviceInspectorDrawer
            placement="docked"
            open={inspectedDevice !== null}
            device={shownInspected}
            configurations={configList}
            configName={
              shownInspected?.configurationId != null
                ? data.configurations[String(shownInspected.configurationId)]?.name
                : undefined
            }
            presence={shownInspected ? bucketOf(shownInspected, issues, now) : undefined}
            syncReason={
              shownInspected && bucketOf(shownInspected, issues, now) === 'attention' && issues[shownInspected.id]
                ? reasonFor(issues[shownInspected.id]).text
                : undefined
            }
            canEdit={canEnroll}
            position={
              inspectedIndex >= 0
                ? {
                    index: inspectedIndex,
                    total: needsAttention.length,
                    onPrev: () => {
                      const prev = needsAttention[Math.max(0, inspectedIndex - 1)];
                      if (prev) setInspectedId(prev.id);
                    },
                    onNext: () => {
                      const next = needsAttention[Math.min(needsAttention.length - 1, inspectedIndex + 1)];
                      if (next) setInspectedId(next.id);
                    },
                  }
                : undefined
            }
            onClose={() => setInspectedId(null)}
            onMutated={data.refresh}
          />
        }
      >
        {firstRun ? null : (
          <Grid stretch>
            <GridCell span={8}>
              <FleetSummary
                headingId="v2-ov-fleet"
                loading={firstLoad}
                total={unknown ? null : data.total}
                caption={
                  <>
                    {plural(data.total, 'device enrolled', 'devices enrolled')}
                    {data.total > devices.length && devices.length > 0 ? (
                      <>
                        {' '}
                        · status of the first <Num>{devices.length}</Num>
                      </>
                    ) : null}
                    {/* Beside the total, not in the bar and legend: a wiped device is enrolled but no longer reports. */}
                    {counts.wiped > 0 ? (
                      <>
                        {' · '}
                        <Link to={`${paths.devices}?status=wiped`}>
                          <Num>{counts.wiped}</Num> wiped
                        </Link>
                      </>
                    ) : null}
                  </>
                }
                legend={[
                  { key: 'online', label: 'Online', count: claimed(counts.online), atLeast, tone: 'ok', to: `${paths.devices}?status=online` },
                  {
                    key: 'attention',
                    label: 'Needs attention',
                    count: claimed(counts.attention),
                    atLeast,
                    tone: 'warn',
                    to: `${paths.devices}?status=attention`,
                  },
                  ...(counts.outsideSchedule > 0
                    ? [
                        {
                          key: 'outsideSchedule',
                          label: intl.formatMessage(messages.outsideScheduleLegend),
                          count: counts.outsideSchedule,
                          tone: 'idle' as const,
                          shape: STATUS_META.outsideSchedule.shape,
                          barTone: 'pending' as const,
                          to: `${paths.devices}?status=outsideSchedule`,
                        },
                      ]
                    : []),
                  { key: 'offline', label: 'Offline', count: counts.offline, tone: 'idle', to: `${paths.devices}?status=offline` },
                ]}
              />
            </GridCell>
            <GridCell span={4}>
              <Card aria-label="Fleet status" className="v2-ov-stats">
                <StatGrid>
                  <OverviewStats />
                </StatGrid>
              </Card>
            </GridCell>
          </Grid>
        )}
        <OverviewRows />
      </InspectorStage>
    </CoreOverviewProvider>
  );
}

/* ---- header ------------------------------------------------------------------------------------------------------ */

/** "Most of the fleet is healthy. 14 devices need attention, mostly for an out-of-date agent." from real counts. */
function Subtitle({ data, counts, syncCheck, now }: { data: OverviewData; counts: FleetCounts; syncCheck: SyncCheck; now: number }) {
  const intl = useIntl();
  const { devices, issues, total } = data;
  // Wiped devices are left out: they no longer report, so they are neither healthy nor offline.
  const shown = devices.length - counts.wiped;
  const capped = total > devices.length && devices.length > 0;
  if (devices.length === 0) return <>No devices enrolled yet. Enroll one to see it here.</>;
  if (shown === 0) return <>Every enrolled device was wiped.</>;

  if (counts.attention === 0 && counts.offline === 0) {
    if (counts.outsideSchedule > 0) {
      const onlineTotal = counts.online + counts.unchecked;
      if (onlineTotal === 0) {
        return (
          <>
            {capped
              ? intl.formatMessage(messages.allOutsideScheduleCapped, { count: counts.outsideSchedule, total })
              : intl.formatMessage(messages.allOutsideSchedule, { count: counts.outsideSchedule })}
          </>
        );
      }
      if (capped) {
        return (
          <>
            {intl.formatMessage(messages.mixedOnlineAndQuietCapped, {
              online: onlineTotal,
              quiet: counts.outsideSchedule,
              total,
            })}
          </>
        );
      }
      if (syncCheck === 'complete') {
        return <>{intl.formatMessage(messages.mixedOnlineAndQuiet, { online: counts.online, quiet: counts.outsideSchedule })}</>;
      }
      if (syncCheck === 'pending') {
        return <>{intl.formatMessage(messages.mixedOnlineAndQuietChecking, { online: onlineTotal, quiet: counts.outsideSchedule })}</>;
      }
      if (syncCheck === 'failed') {
        return <>{intl.formatMessage(messages.mixedOnlineAndQuietFailed, { online: onlineTotal, quiet: counts.outsideSchedule })}</>;
      }
      return <>{intl.formatMessage(messages.mixedOnlineAndQuietPartly, { online: onlineTotal, quiet: counts.outsideSchedule })}</>;
    }
    if (capped) {
      if (syncCheck === 'complete') {
        return <>{intl.formatMessage(messages.allOnlineCappedComplete, { shown, total })}</>;
      }
      if (syncCheck === 'pending') {
        return <>{intl.formatMessage(messages.allOnlineCappedChecking, { shown, total })}</>;
      }
      if (syncCheck === 'failed') {
        return <>{intl.formatMessage(messages.allOnlineCappedFailed, { shown, total })}</>;
      }
      return <>{intl.formatMessage(messages.allOnlineCappedPartly, { shown, total })}</>;
    }
    if (syncCheck === 'complete') return <>Every device is online and in sync.</>;
    if (syncCheck === 'pending') return <>Every device is online. Checking configuration sync</>;
    if (syncCheck === 'failed') return <>Every device is online. Configuration sync could not be checked.</>;
    return <>Every device is online. Configuration sync was only partly checked.</>;
  }

  // Without the check's answer nothing says the devices that are online are healthy.
  if (counts.offline > 0 && (syncCheck === 'pending' || syncCheck === 'failed')) {
    const m = syncCheck === 'pending' ? messages.offlineChecking : messages.offlineCheckFailed;
    return <>{intl.formatMessage(m, { count: counts.offline })}</>;
  }
  if (counts.attention === 0 && syncCheck === 'partial') return <>{intl.formatMessage(messages.offlinePartly, { count: counts.offline })}</>;

  const lead = !capped && counts.online * 2 > shown ? 'Most of the fleet is healthy. ' : '';
  const cappedSuffix = capped ? intl.formatMessage(messages.subtitleCappedSuffix, { loaded: devices.length, total }) : null;
  if (counts.attention === 0) {
    return (
      <>
        {lead}
        <Num>{counts.offline}</Num> {plural(counts.offline, 'device is', 'devices are')} offline
        {counts.outsideSchedule > 0
          ? intl.formatMessage(messages.subtitleOutsideScheduleSuffix, { count: counts.outsideSchedule })
          : null}
        {cappedSuffix}.
      </>
    );
  }
  const n = counts.attention;
  const reason = topReason(devices, issues, now);
  const why = reason ? `, ${reason.share === 'all' ? 'all' : 'mostly'} for ${reason.phrase}` : '';
  return (
    <>
      {lead}
      {syncCheck === 'partial' ? 'At least ' : null}
      <Num>{n}</Num> {plural(n, 'device needs', 'devices need')} attention{why}
      {counts.offline > 0 ? (
        <>
          , and <Num>{counts.offline}</Num> {plural(counts.offline, 'is', 'are')} offline
        </>
      ) : null}
      {counts.outsideSchedule > 0
        ? intl.formatMessage(messages.subtitleOutsideScheduleSuffix, { count: counts.outsideSchedule })
        : null}
      {cappedSuffix}.
    </>
  );
}

/* ---- stats beside the fleet bar ---------------------------------------------------------------------------------- */

function SyncStat({ summary, failed }: { summary: ConfigSyncSummary[] | null; failed: boolean }) {
  const intl = useIntl();
  if (!summary) {
    return (
      <StatCell
        label="Configuration in sync"
        value="—"
        notes={[failed ? { text: 'Could not be checked', tone: 'alert' } : { text: 'Checking' }]}
      />
    );
  }
  const t = summary.reduce(
    (a, s) => ({
      total: a.total + s.total,
      inSync: a.inSync + s.inSync,
      outOfSync: a.outOfSync + s.outOfSync,
      failed: a.failed + Math.min(s.failed ?? 0, s.outOfSync),
      unsupported: a.unsupported + s.unsupported,
      neverSeen: a.neverSeen + s.neverSeen,
    }),
    { total: 0, inSync: 0, outOfSync: 0, failed: 0, unsupported: 0, neverSeen: 0 },
  );
  const otherOutOfSync = t.outOfSync - t.failed;
  const notes: StatNote[] = [];
  // The last check failed: these are an earlier one's numbers, so nothing here says the fleet is in sync now.
  if (failed) notes.push({ text: intl.formatMessage(messages.fromLast) });
  if (t.failed > 0) notes.push({ text: intl.formatMessage(messages.applyFailed, { count: t.failed }), tone: 'alert' });
  if (otherOutOfSync > 0) notes.push({ text: `${otherOutOfSync} out of sync`, tone: 'warn' });
  if (t.unsupported > 0) notes.push({ text: `${t.unsupported} agent too old`, tone: 'warn' });
  if (t.neverSeen > 0) notes.push({ text: `${t.neverSeen} not reported` });
  if (t.total === 0) notes.push({ text: 'No device has a configuration' });
  else if (t.inSync === t.total) notes.push({ text: intl.formatMessage(messages.allInSync), tone: failed ? undefined : 'ok' });
  return <StatCell label="Configuration in sync" value={t.inSync} of={`/${t.total}`} notes={notes.slice(0, 2)} />;
}

/** While an agent rollout runs: devices updated in its current stage (Settings → Agent rollout has the controls). */
function RolloutStat({ rollout, update }: { rollout: ActiveRollout; update: UpdateStatus | null }) {
  const intl = useIntl();
  const fleet = rollout.stage === 'fleet' ? rollout.progress.fleet : null;
  const c = fleet ?? rollout.progress.canary;
  // Stalled, nothing installs, so the reason replaces the stage and counts.
  const stalledOn = rolloutStalledOn(rollout, update);
  const notes: StatNote[] = [];
  if (stalledOn) {
    const text = intl.formatMessage(
      { id: 'overview.rollout.stalled', defaultMessage: 'Stalled: newer than the server ({server})' },
      { server: stalledOn },
    );
    notes.push({ text, tone: 'alert' });
  }
  else {
    notes.push({ text: fleet ? 'Rolling out to the fleet' : 'Canary devices first' });
    if (c.pending > 0) notes.push({ text: `${c.pending} installing`, tone: 'warn' });
    else if (c.outstanding > 0) notes.push({ text: `${c.outstanding} queued` });
    else if (c.ineligible > 0) notes.push({ text: `${c.ineligible} too old to update` });
  }
  return (
    <StatCell
      label={
        <Link to={SETTINGS_ROLLOUT} className="v2-ov-statlink">
          Agent {rollout.targetVersion} rollout
        </Link>
      }
      value={c.updated}
      of={`/${Math.max(c.total - c.ineligible, 0)}`}
      notes={notes}
    />
  );
}

/* ---- Needs attention ---------------------------------------------------------------------------------------------- */

function NeedsAttention({
  loading,
  unknown,
  rows,
  issues,
  now,
  syncCheck,
  partly,
  found,
  late,
  onShow,
  hasDevices,
  allWiped,
  outsideScheduleCount,
  onlineCount,
  loadedCount,
  totalCount,
  activeId,
  onInspect,
}: {
  loading: boolean;
  unknown?: boolean;
  rows: DeviceView[];
  issues: Record<number, ConfigIssue>;
  now: number;
  syncCheck: SyncCheck;
  /** The last check left some devices out. */
  partly: boolean;
  /** Online devices the check found a problem on. */
  found: number;
  /** Shown before the check had answered: what it finds is offered in the last line, not inserted among the rows. */
  late: boolean;
  onShow: () => void;
  hasDevices: boolean;
  /** Every enrolled device was wiped: none is online, so "All clear" would say the opposite. */
  allWiped: boolean;
  outsideScheduleCount: number;
  onlineCount: number;
  loadedCount: number;
  totalCount: number;
  activeId: number | null;
  onInspect: (d: DeviceView) => void;
}) {
  const intl = useIntl();
  const { spinning, sync } = useSyncNow();
  // Syncing and rolling out write to devices (ext/core/access.ts): a role without edit_devices opens the device.
  const canEdit = usePermission(CORE_ACTION_ACCESS.editDevices);

  const listed = late ? rows.filter((d) => bucketOf(d, issues, now) === 'offline') : rows;
  const shown = listed.slice(0, ATTENTION_ROWS);
  const byId = new Map(shown.map((d) => [d.id, d]));
  const items: AttentionItem[] = shown.map((d) => {
    const issue = bucketOf(d, issues, now) === 'attention' ? issues[d.id] : undefined;
    const r = reasonFor(issue);
    const to = paths.device(d.number);
    const name = d.description || d.number;
    let action: ReactNode;
    if (r.action === 'sync' && canEdit) {
      action = (
        <Button
          size="sm"
          icon={<IconSync size={14} />}
          pending={spinning(d.number)}
          pendingLabel="Syncing"
          aria-label={`Sync now: ${name}`}
          onClick={() => void sync(d.number)}
        >
          Sync now
        </Button>
      );
    } else if (r.action === 'agent' && canEdit) {
      action = (
        <ButtonLink size="sm" to={SETTINGS_ROLLOUT} aria-label={`Update agent: ${name}`}>
          Update agent
        </ButtonLink>
      );
    }
    return {
      key: d.id,
      device: (
        <DeviceIdentity
          variant="attention"
          to={to}
          name={name}
          number={d.number}
          kind={deriveDeviceKind({ kioskMode: d.kioskMode, name: d.description })}
        />
      ),
      reason: r.text,
      tone: r.tone,
      when: <RelativeTime value={d.lastUpdate} />,
      action,
    };
  });

  // Known to be fine, also when the answer came late: its tick then takes the place of the line about the check.
  const clear = items.length === 0 && syncCheck === 'complete' && found === 0;
  let body: ReactNode;
  if (loading) body = <SkeletonRows count={5} label="Loading devices that need attention" />;
  else if (unknown)
    body = (
      <EmptyState bare title="Not known">
        The devices couldn’t be loaded, so it isn’t known which need attention.
      </EmptyState>
    );
  else if (!hasDevices)
    body = (
      <EmptyState bare title="No devices yet">
        Devices that are offline or whose configuration didn’t apply show up here.
      </EmptyState>
    );
  else if (allWiped)
    body = (
      <EmptyState bare title="No active devices">
        Every enrolled device was wiped.
      </EmptyState>
    );
  else if (items.length === 0) {
    const capped = totalCount > loadedCount && loadedCount > 0;
    if (outsideScheduleCount > 0 && onlineCount === 0) {
      body = (
        <EmptyState bare title={intl.formatMessage(messages.outsideScheduleTitle)}>
          {capped
            ? intl.formatMessage(messages.allOutsideScheduleCapped, { count: outsideScheduleCount, total: totalCount })
            : intl.formatMessage(messages.allOutsideSchedule, { count: outsideScheduleCount })}
        </EmptyState>
      );
    } else if (outsideScheduleCount > 0) {
      body = (
        <EmptyState
          bare
          icon={clear && !capped ? <IconCheck /> : undefined}
          title={intl.formatMessage(capped ? messages.noIssuesLoadedTitle : clear ? messages.allClearTitle : messages.noIssuesTitle)}
        >
          {capped
            ? intl.formatMessage(messages.mixedOnlineAndQuietCapped, {
                online: onlineCount,
                quiet: outsideScheduleCount,
                total: totalCount,
              })
            : clear
              ? intl.formatMessage(messages.mixedOnlineAndQuiet, { online: onlineCount, quiet: outsideScheduleCount })
              : syncCheck === 'pending'
                ? intl.formatMessage(messages.mixedOnlineAndQuietChecking, { online: onlineCount, quiet: outsideScheduleCount })
                : syncCheck === 'failed'
                  ? intl.formatMessage(messages.mixedOnlineAndQuietFailed, { online: onlineCount, quiet: outsideScheduleCount })
                  : intl.formatMessage(messages.mixedOnlineAndQuietPartly, { online: onlineCount, quiet: outsideScheduleCount })}
        </EmptyState>
      );
    } else if (capped) {
      body = (
        <EmptyState bare title={intl.formatMessage(messages.noIssuesLoadedTitle)}>
          {clear
            ? intl.formatMessage(messages.allOnlineCappedComplete, { shown: loadedCount, total: totalCount })
            : late
              ? intl.formatMessage(messages.allOnlineCappedLate, { shown: loadedCount, total: totalCount })
              : syncCheck === 'pending'
                ? intl.formatMessage(messages.allOnlineCappedChecking, { shown: loadedCount, total: totalCount })
                : syncCheck === 'failed'
                  ? intl.formatMessage(messages.allOnlineCappedFailed, { shown: loadedCount, total: totalCount })
                  : intl.formatMessage(messages.allOnlineCappedPartly, { shown: loadedCount, total: totalCount })}
        </EmptyState>
      );
    } else {
      body = (
        <EmptyState
          bare
          icon={clear ? <IconCheck /> : undefined}
          title={clear ? 'All clear' : 'All online'}
        >
          {clear
            ? 'Every device is online and in sync.'
            : late
            ? intl.formatMessage(messages.allOnline)
            : syncCheck === 'pending'
              ? 'Every device is online. Checking configuration sync'
              : syncCheck === 'failed'
                ? 'Every device is online. Configuration sync could not be checked.'
                : 'Every device is online. Configuration sync was only partly checked.'}
        </EmptyState>
      );
    }
  }
  else
    body = (
      <AttentionList
        aria-label="Devices that need attention"
        items={items}
        activeKey={activeId}
        onRowClick={(it) => {
          const d = byId.get(Number(it.key));
          if (d) onInspect(d);
        }}
      />
    );

  // What the list leaves out, on a line of its own: where the check's answer is offered when it comes late.
  let more: ReactNode = null;
  if (!loading && !unknown && hasDevices && !allWiped && !clear) {
    if (late && found > 0 && syncCheck !== 'failed')
      more = (
        <>
          <span>{intl.formatMessage(messages.moreFound, syncCheck === 'partial' ? { count: 2, shown: `${found}+` } : { count: found, shown: String(found) })}</span>
          <Button size="sm" onClick={onShow}>
            {intl.formatMessage(messages.show)}
          </Button>
        </>
      );
    else if (late || (items.length > 0 && (syncCheck === 'failed' || partly)))
      more = intl.formatMessage(
        syncCheck === 'pending'
          ? messages.moreChecking
          : syncCheck === 'failed'
            ? messages.moreFailed
            : syncCheck === 'partial'
              ? messages.morePartly
              : messages.moreNone,
      );
  }

  return (
    <Card padding="list" clip aria-labelledby="v2-ov-att" className="v2-ov-att">
      <CardHeader
        inset
        title="Needs attention"
        titleId="v2-ov-att"
        actions={
          !loading && syncCheck !== 'pending' && rows.length > 0 ? (
            <CountMeta shown={shown.length} total={rows.length} to={`${paths.devices}?status=attention`} />
          ) : null
        }
      />
      {body}
      {more ? (
        <div className="v2-ov-more" role="status">
          {more}
        </div>
      ) : null}
    </Card>
  );
}

/* ---- By configuration ---------------------------------------------------------------------------------------------- */

interface ConfigRow {
  key: string;
  name: string;
  to?: string;
  count: number;
  segments: BarSegment[];
  note: string;
  tone: 'ok' | 'warn' | 'alert' | 'muted';
}

function ByConfiguration({
  devices,
  configurations,
  summary,
  summaryFailed,
  loading,
  unknown,
}: {
  devices: DeviceView[];
  configurations: Record<string, ConfigurationLookup>;
  summary: ConfigSyncSummary[] | null;
  summaryFailed: boolean;
  loading: boolean;
  unknown?: boolean;
}) {
  const intl = useIntl();
  const checking = !summary && !summaryFailed ? intl.formatMessage(messages.checking) : null;
  const rows = useMemo<ConfigRow[]>(() => {
    // Devices per configuration from the device list (the classic card); sync detail from the summary when loaded.
    const byId = new Map<number, number>();
    let none = 0;
    for (const d of devices) {
      if (d.configurationId == null || !configurations[String(d.configurationId)]) none++;
      else byId.set(d.configurationId, (byId.get(d.configurationId) ?? 0) + 1);
    }
    const sums = new Map<number, ConfigSyncSummary>((summary ?? []).map((s) => [s.configurationId, s]));
    const ids = new Set<number>(byId.keys());
    for (const s of sums.values()) if (s.total > 0 && configurations[String(s.configurationId)]) ids.add(s.configurationId);
    const out: ConfigRow[] = [...ids].map((id) => {
      const s = sums.get(id);
      const name = configurations[String(id)]?.name ?? `Configuration ${id}`;
      const to = paths.configuration(id);
      if (!s || s.total === 0) {
        return {
          key: String(id),
          name,
          to,
          count: byId.get(id) ?? 0,
          // The bar's place is kept while the summary is on its way.
          segments: checking ? [{ value: 1, tone: 'track' }] : [],
          note: checking ?? wipedOnlyLine(s) ?? (summary ? 'Sync not reported' : 'Sync status unavailable'),
          tone: 'muted',
        };
      }
      const failedCount = Math.min(s.failed ?? 0, s.outOfSync);
      const otherOutOfSync = s.outOfSync - failedCount;
      const parts = [s.inSync === s.total ? intl.formatMessage(messages.allInSync) : `${s.inSync} in sync`];
      if (failedCount) parts.push(intl.formatMessage(messages.applyFailed, { count: failedCount }));
      if (otherOutOfSync) parts.push(`${otherOutOfSync} out of sync`);
      if (s.unsupported) parts.push(`${s.unsupported} agent too old`);
      if (s.neverSeen) parts.push(`${s.neverSeen} not reported`);
      if (s.deferred) parts.push(`${s.deferred} deferred settings`);
      return {
        key: String(id),
        name,
        to,
        count: s.total,
        segments: [
          // The last check failed: what an earlier one said isn't shown as healthy now.
          { value: s.inSync, tone: summaryFailed ? 'idle' : 'ok' },
          ...(failedCount > 0 ? [{ value: failedCount, tone: 'alert' as const }] : []),
          { value: otherOutOfSync + s.unsupported, tone: 'warn' },
          { value: s.neverSeen, tone: 'pending' },
        ],
        note: summaryFailed ? intl.formatMessage(messages.atLast, { state: parts.join(' · ') }) : parts.join(' · '),
        tone: failedCount
          ? 'alert'
          : s.outOfSync || s.unsupported || s.deferred
            ? 'warn'
            : s.inSync === s.total && !summaryFailed
              ? 'ok'
              : 'muted',
      };
    });
    out.sort((a, b) => b.count - a.count || a.name.localeCompare(b.name));
    if (none > 0) {
      out.push({
        key: 'none',
        name: 'No configuration',
        count: none,
        segments: [{ value: none, tone: 'pending' }],
        note: `${none} ${plural(none, 'device has', 'devices have')} nothing assigned`,
        tone: 'muted',
      });
    }
    return out;
  }, [devices, configurations, summary, summaryFailed, checking, intl]);

  return (
    <Card aria-labelledby="v2-ov-cfg">
      <CardHeader
        spacing={8}
        title="By configuration"
        titleId="v2-ov-cfg"
        actions={<Link to={paths.configurations}>Manage</Link>}
      />
      {loading ? (
        // The rows' own shape (name and count, bar, note), so the card keeps its height when they arrive.
        <div role="status">
          <span className="v2-visually-hidden">Loading configurations</span>
          <ul className="v2-ov-cfgs" aria-hidden="true">
            {[44, 56, 36].map((w) => (
              <li key={w} className="v2-ov-cfg">
                <div className="v2-ov-cfg__head">
                  <Skeleton width={`${w}%`} />
                  <Skeleton width="2ch" />
                </div>
                <Skeleton height="6px" radius="full" />
                <Skeleton width={`${w + 20}%`} />
              </li>
            ))}
          </ul>
        </div>
      ) : unknown ? (
        <EmptyState bare title="Not known">
          The devices couldn’t be loaded.
        </EmptyState>
      ) : rows.length === 0 ? (
        <EmptyState bare title="No devices yet">
          Devices are counted here by the configuration they use.
        </EmptyState>
      ) : (
        <ul className="v2-ov-cfgs">
          {rows.map((r) => (
            <li key={r.key} className="v2-ov-cfg">
              <div className="v2-ov-cfg__head">
                {r.to ? (
                  <Link to={r.to} className="v2-ov-cfg__name">
                    {r.name}
                  </Link>
                ) : (
                  <span className="v2-ov-cfg__name">{r.name}</span>
                )}
                <span className="v2-ov-cfg__count">{r.count}</span>
              </div>
              {r.segments.length > 0 ? <StackedBar segments={r.segments} /> : null}
              <span className={`v2-ov-cfg__note is-${r.tone}`}>{r.note}</span>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}

/* ---- Recent activity ---------------------------------------------------------------------------------------------- */

type ActivityFilter = 'all' | 'commands' | 'events';


const FILTERS: ReadonlyArray<{ value: ActivityFilter; label: string }> = [
  { value: 'all', label: 'All' },
  { value: 'commands', label: 'Commands' },
  { value: 'events', label: 'Device events' },
];

function RecentActivity({
  activity,
  appNames,
  unknown,
}: {
  activity: ActivityItem[] | null;
  appNames: Record<string, string>;
  unknown?: boolean;
}) {
  const intl = useIntl();
  const [filter, setFilter] = useState<ActivityFilter>('all');
  const rows = (activity ?? [])
    .filter((a) =>
      filter === 'all' ? true : filter === 'commands' ? a.ev.type === 'commandResult' : a.ev.type !== 'commandResult',
    )
    .slice(0, ACTIVITY_ROWS);

  let body: ReactNode;
  if (unknown)
    body = (
      <EmptyState bare title="Not known">
        The devices couldn’t be loaded, so their recent activity isn’t known.
      </EmptyState>
    );
  else if (activity === null) body = <SkeletonRows count={6} compact label="Loading activity" />;
  else if (rows.length === 0)
    body = (
      <EmptyState bare title={filter === 'commands' ? 'No command results' : 'No recent events'}>
        {filter === 'commands'
          ? 'Results of commands run by the most recently seen devices show up here.'
          : 'Events from the most recently seen devices show up here.'}
      </EmptyState>
    );
  else
    body = (
      <ActivityList aria-label="Recent activity">
        {rows.map((a) => {
          const v = eventView(intl, a.ev, appNames, a.commands);
          return (
            <ActivityRow
              key={a.key}
              icon={v.icon}
              tone={v.tone}
              who={a.device.number}
              whoTo={paths.device(a.device.number)}
              what={v.what}
              detail={v.detail}
              when={<RelativeTime value={a.ev.ts} />}
            />
          );
        })}
      </ActivityList>
    );

  return (
    <Card padding="list" clip aria-labelledby="v2-ov-act">
      <CardHeader
        inset
        title="Recent activity"
        titleId="v2-ov-act"
        actions={<Segmented size="sm" aria-label="Filter activity" options={FILTERS} value={filter} onChange={setFilter} />}
      />
      {body}
    </Card>
  );
}

