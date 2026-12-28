import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { Link, useLocation, useNavigate } from 'react-router';
import {
  configReachMessages,
  getConfigurationApps,
  getConfigurations,
  type ConfigApp,
  type Configuration,
} from '../api/configurations';
import { listApplications, type Application } from '../api/applications';
import { getSyncSummary, type ConfigSyncSummary } from '../api/configSync';
import { apiErrorText } from '../api/errorText';
import { searchDevices } from '../api/devices';
import { appNameForVersionId, hasDefaultPin, hasLegacyPin, hasNoPin, isLocked } from '../data/configurationRules';
import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorState,
  IconConfigurations,
  IconCopy,
  IconLockSmall,
  IconPencil,
  IconPlus,
  IconSearch,
  IconSync,
  IconTrash,
  Menu,
  PageHeader,
  SearchInput,
  Segmented,
  Skeleton,
  StackedBar,
  Grid,
  GridCell,
  MetaGrid,
  ButtonLink,
  type MenuEntry,
} from '../ui';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { usePermission } from '../ext/permissions';
import { paths } from '../routes';
import { useBulkSync } from '../data/useBulkSync';
import { getSwr, setSwr } from '../data/swrCache';
import { cx } from '../ui/cx';
import { DASH } from '../ui/format';
import { useRefocusAfterRemove } from '../ui/useRefocusAfterRemove';
import { CopyConfigModal, DeleteConfigModal, NewConfigChooser } from './configurations/modals';
import { devicesBlockingDelete, syncLine } from './configurations/sync';
import type { ConfigWatch } from './configurations/watch';
import './ConfigurationsPage.css';

/** Custom: made on this server (by any admin), as opposed to the built-in templates the server seeds. */
type Show = 'all' | 'custom' | 'builtin';

const POLL_MS = 10_000;
const byName = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
/** Concurrent /configurations/applications/{id} requests: each answer carries the whole app library. */
const APPS_IN_FLIGHT = 4;

interface ConfigsCache {
  configs: Configuration[];
  apps: Application[];
  sync: Record<number, ConfigSyncSummary>;
  assigned: Record<number, ConfigApp[] | null>;
}

const CONFIGS_CACHE_KEY = 'configs:page';

const cardMenuMessages = defineMessages<Record<'syncDevices', NoMessageValues>>({
  syncDevices: { id: 'configs.card.syncDevices', defaultMessage: 'Sync devices' },
});

/** Configurations list. Classic: pages/ConfigurationsPage.tsx. */
export function ConfigurationsPage() {
  const intl = useIntl();
  const navigate = useNavigate();
  const location = useLocation();
  const warm = getSwr<ConfigsCache>(CONFIGS_CACHE_KEY);
  const [configs, setConfigs] = useState<Configuration[] | null>(() => warm?.configs ?? null);
  /** Why the list didn't load ('' without a reason); null when it did. */
  const [error, setError] = useState<string | null>(null);
  const [apps, setApps] = useState<Application[]>(() => warm?.apps ?? []);
  const [libraryFailed, setLibraryFailed] = useState(false);
  const [sync, setSync] = useState<Record<number, ConfigSyncSummary>>(() => warm?.sync ?? {});
  const [syncFailed, setSyncFailed] = useState(false);
  const [syncLoaded, setSyncLoaded] = useState(() => !!warm);
  const [assigned, setAssigned] = useState<Record<number, ConfigApp[] | null>>(() => warm?.assigned ?? {});
  const [unassigned, setUnassigned] = useState<number | null>(null);
  const [q, setQ] = useState('');
  const [show, setShow] = useState<Show>('all');
  const [chooserOpen, setChooserOpen] = useState(false);
  const [copyOf, setCopyOf] = useState<Configuration | null>(null);
  const [deleting, setDeleting] = useState<Configuration | null>(null);
  // After a delete, focus goes to the next card rather than falling to the page with the deleted card's "…".
  const deleteFocus = useRefocusAfterRemove();
  // Creating needs add_config; duplicating and deleting copy_config; waking devices edit_devices (ext/core/access.ts).
  const canAdd = usePermission(CORE_ACTION_ACCESS.addConfig);
  const canCopy = usePermission(CORE_ACTION_ACCESS.copyConfig);
  const canEditDevices = usePermission(CORE_ACTION_ACCESS.editDevices);
  const { syncing: isBulkSyncing, run: runBulkSync } = useBulkSync();
  // Set by the editor after a save (location state), so the list follows that configuration's devices catching up.
  const [watch, setWatch] = useState<ConfigWatch | null>(() => {
    const w = (location.state as { watch?: ConfigWatch } | null)?.watch;
    return w && Date.now() < w.until ? w : null;
  });
  // The card just saved settles into place once as the list first shows it, and its sync bar glides as its devices
  // report, the last one too (the poll that sees them all in sync also ends the watch).
  const [savedId] = useState(watch?.id ?? null);
  const [settled, setSettled] = useState(false);

  const applySync = (rows: ConfigSyncSummary[]) => setSync(Object.fromEntries(rows.map((r) => [r.configurationId, r])));

  // The assigned apps already fetched, by configuration id (kept across a reload after a delete).
  const assignedRef = useRef<Record<number, ConfigApp[] | null>>(warm?.assigned ?? {});
  const loadGen = useRef(0);

  useEffect(() => {
    if (!configs) return;
    setSwr<ConfigsCache>(CONFIGS_CACHE_KEY, { configs, apps, sync, assigned });
  }, [configs, apps, sync, assigned]);

  /** Loads the list. `refetchApps` false keeps the assigned apps already fetched (after a delete nothing changed). */
  const load = useCallback(async (refetchApps = true) => {
    const gen = ++loadGen.current;
    setError(null);
    let list: Configuration[];
    try {
      list = await getConfigurations();
    } catch (e) {
      if (gen !== loadGen.current) return;
      setConfigs((prev) => prev ?? []);
      setError(apiErrorText(e));
      return;
    }
    if (gen !== loadGen.current) return;
    setConfigs(list);
    getSyncSummary()
      .then((rows) => {
        if (gen !== loadGen.current) return;
        applySync(rows);
        setSyncFailed(false);
      })
      .catch(() => {
        if (gen === loadGen.current) setSyncFailed(true);
      })
      .finally(() => {
        if (gen === loadGen.current) setSyncLoaded(true);
      });
    // The list endpoint omits each configuration's apps: fetch them for the Apps count and the main app's version,
    // a few at a time. A newer load (Retry, delete) stops this one's queue.
    const ids = list.map((c) => c.id).filter((id): id is number => id != null);
    const kept: Record<number, ConfigApp[] | null> = {};
    if (!refetchApps) for (const id of ids) if (assignedRef.current[id]) kept[id] = assignedRef.current[id];
    assignedRef.current = kept;
    setAssigned(kept);
    const todo = ids.filter((id) => !(id in kept));
    const put = (id: number, a: ConfigApp[] | null) => {
      if (gen !== loadGen.current) return;
      assignedRef.current = { ...assignedRef.current, [id]: a };
      setAssigned(assignedRef.current);
    };
    let next = 0;
    const worker = async () => {
      while (gen === loadGen.current && next < todo.length) {
        const id = todo[next++];
        await getConfigurationApps(id).then(
          (a) => put(id, a),
          () => put(id, null),
        );
      }
    };
    await Promise.all(Array.from({ length: Math.min(APPS_IN_FLIGHT, todo.length) }, worker));
  }, []);

  const loadLibrary = useCallback(() => {
    setLibraryFailed(false);
    listApplications()
      .then((a) => setApps(a.filter((x) => (x.type ?? 'app') !== 'web')))
      .catch(() => setLibraryFailed(true));
  }, []);

  useEffect(() => {
    void load();
    loadLibrary();
    // Same limit as the Devices page (it loads up to 1000 and pages in the browser).
    searchDevices({ pageSize: 1000 })
      .then((r) => setUnassigned((r.devices?.items ?? []).filter((d) => d.configurationId == null).length))
      .catch(() => setUnassigned(null));
    // Leaving the page stops the app-list queue and drops answers still on their way.
    const gens = loadGen;
    return () => {
      gens.current++;
    };
  }, [load, loadLibrary]);

  // A save returns before devices have applied the new desired state, so poll the saved configuration's sync
  // summary for a short window: stop once its devices catch up or after two minutes (powered-off devices stay out
  // of sync). Self-scheduling: the next tick is armed only after the current one finishes; stops on leave.
  useEffect(() => {
    if (!watch) return;
    let on = true;
    let t: ReturnType<typeof setTimeout>;
    const poll = async () => {
      const rows = await getSyncSummary().catch(() => null);
      if (!on) return;
      if (rows) applySync(rows);
      const row = rows?.find((r) => r.configurationId === watch.id);
      if ((rows && !row?.outOfSync) || Date.now() >= watch.until) {
        setWatch(null);
        return;
      }
      t = setTimeout(() => void poll(), POLL_MS);
    };
    t = setTimeout(() => void poll(), POLL_MS);
    return () => {
      on = false;
      clearTimeout(t);
    };
  }, [watch]);

  const counts = useMemo(() => {
    const all = configs ?? [];
    const builtin = all.filter(isLocked).length;
    return { all: all.length, builtin, custom: all.length - builtin };
  }, [configs]);
  // Filtering by kind only helps when there are both: with one kind empty the filter is hidden, and shows everything.
  const bothKinds = counts.builtin > 0 && counts.custom > 0;
  const kind: Show = bothKinds ? show : 'all';

  // Custom configurations first, the most used first, then the built-in templates; equal counts by name.
  const shown = useMemo(() => {
    const needle = q.trim().toLowerCase();
    const used = (c: Configuration) => (c.id != null ? (sync[c.id]?.total ?? 0) : 0);
    return (configs ?? [])
      .filter((c) => (kind === 'all' ? true : kind === 'builtin' ? isLocked(c) : !isLocked(c)))
      .filter((c) => !needle || `${c.name} ${c.description ?? ''}`.toLowerCase().includes(needle))
      .sort((a, b) => Number(isLocked(a)) - Number(isLocked(b)) || used(b) - used(a) || byName.compare(a.name, b.name));
  }, [configs, q, kind, sync]);

  const templates = useMemo(() => (configs ?? []).filter(isLocked), [configs]);
  // With no template the chooser would offer one option (Blank): create directly instead (K7).
  const chooses = templates.length > 0;
  const newConfig = () => (chooses ? setChooserOpen(true) : navigate(paths.configuration('new')));
  const newLabel = 'New configuration';
  // Whether there are templates (and so the chooser) is known once the list is in: until then New configuration
  // waits. After a failed load it opens a blank one, as nothing else can be offered.
  const listing = configs === null && error === null;

  // The cards land once, in their final order: they wait for the device counts they sort by, for 2s at most.
  const listed = configs !== null;
  const [waitedForCounts, setWaitedForCounts] = useState(false);
  useEffect(() => {
    if (!listed) return;
    const t = window.setTimeout(() => setWaitedForCounts(true), 2000);
    return () => window.clearTimeout(t);
  }, [listed]);

  let body: ReactNode = null;
  if (configs === null || (configs.length > 0 && !syncLoaded && !waitedForCounts)) {
    body = error !== null ? null : (
      <div role="status">
        <span className="v2-visually-hidden">Loading configurations</span>
        <Grid stretch aria-hidden="true" className="v2-configs__grid">
          {[0, 1, 2].map((i) => (
            <GridCell span={4} key={i}>
              <ConfigCardSkeleton />
            </GridCell>
          ))}
        </Grid>
      </div>
    );
  } else if (configs.length === 0) {
    body = error !== null ? null : (
      <Card>
        <EmptyState
          icon={<IconConfigurations />}
          title="No configurations yet"
          action={
            canAdd ? (
              <Button variant="primary" icon={<IconPlus />} onClick={newConfig}>
                {newLabel}
              </Button>
            ) : undefined
          }
        >
          {canAdd ? 'Create one to set the apps and rules your devices follow.' : undefined}
        </EmptyState>
      </Card>
    );
  } else {
    body =
      shown.length === 0 ? (
        <Card>
          <EmptyState
            bare
            icon={<IconSearch />}
            title="No configurations match"
            action={
              <Button
                size="sm"
                onClick={() => {
                  setQ('');
                  setShow('all');
                }}
              >
                Show all configurations
              </Button>
            }
          >
            Try another name or description.
          </EmptyState>
        </Card>
      ) : (
        // Cards on the page grid, three to a row on wide screens; each row's cards end level (comparable content).
        <Grid as="ul" stretch aria-label="Configurations" className="v2-configs__grid">
          {shown.map((c) => (
            <GridCell as="li" span={4} key={c.id ?? c.name}>
              <ConfigCard
                c={c}
                apps={apps}
                assigned={c.id != null ? assigned[c.id] : undefined}
                sync={c.id != null ? sync[c.id] : undefined}
                syncFailed={syncFailed}
                syncLoaded={syncLoaded}
                watched={c.id != null && c.id === savedId}
                settle={c.id != null && c.id === savedId && !settled}
                onSettled={() => setSettled(true)}
                onSync={
                  canEditDevices && c.id != null && (sync[c.id]?.total ?? 0) > 0
                    ? () => void runBulkSync(`config:${c.id}`, { configurationId: c.id })
                    : undefined
                }
                syncing={c.id != null && isBulkSyncing(`config:${c.id}`)}
                onCopy={canCopy ? () => setCopyOf(c) : undefined}
                onDelete={
                  canCopy
                    ? () => {
                        deleteFocus.remember();
                        setDeleting(c);
                      }
                    : undefined
                }
              />
            </GridCell>
          ))}
        </Grid>
      );
  }

  return (
    <>
      <PageHeader
        title="Configurations"
        subtitle={intl.formatMessage(configReachMessages.listSubtitle)}
        subtitleMaxCh={72}
        actions={
          canAdd ? (
            <Button variant="primary" size="lg" icon={<IconPlus />} onClick={newConfig} disabled={listing}>
              {newLabel}
            </Button>
          ) : undefined
        }
      />

      {/* Errors sit under the header, before the toolbar, as on Devices. */}
      {error !== null ? <ErrorState thing="configurations" detail={error || undefined} onRetry={() => void load()} /> : null}
      {libraryFailed && error === null ? (
        <ErrorState thing="the app library" detail="Some main apps show as “—”." onRetry={loadLibrary} />
      ) : null}

      <div className="v2-configs-toolbar">
        <SearchInput
          className="v2-configs-toolbar__search"
          value={q}
          onChange={setQ}
          placeholder="Search configurations"
          aria-label="Search configurations"
        />
        {/* Shown while the list loads (counts unknown), as most servers have both kinds. */}
        {bothKinds || configs === null ? (
          <Segmented<Show>
            aria-label="Show"
            value={show}
            onChange={setShow}
            options={[
              { value: 'all', label: 'All', count: configs ? counts.all : DASH },
              { value: 'custom', label: 'Custom', count: configs ? counts.custom : DASH },
              { value: 'builtin', label: 'Built-in', count: configs ? counts.builtin : DASH },
            ]}
          />
        ) : null}
        <span className="v2-configs-toolbar__spacer" />
        {unassigned ? (
          <Link className="v2-configs-toolbar__unassigned" to={`${paths.devices}?config=none`}>
            <span aria-hidden="true" className="v2-configs-toolbar__ring" />
            {unassigned === 1 ? '1 device has no configuration' : `${unassigned} devices have no configuration`} · Assign
          </Link>
        ) : null}
      </div>

      {body}

      <NewConfigChooser
        open={chooserOpen}
        templates={templates}
        onClose={() => setChooserOpen(false)}
        onPick={(base) => {
          setChooserOpen(false);
          navigate(base?.id != null ? `${paths.configuration('new')}?from=${base.id}` : paths.configuration('new'));
        }}
      />
      <CopyConfigModal
        source={copyOf}
        onClose={() => setCopyOf(null)}
        onDone={(_name, id) => {
          setCopyOf(null);
          // Open the copy ("Duplicate to edit"), or show it in the list when its id could not be found.
          if (id != null) navigate(paths.configuration(id));
          else void load(false);
        }}
      />
      <DeleteConfigModal
        target={deleting}
        deviceCount={devicesBlockingDelete(deleting?.id != null ? sync[deleting.id] : undefined)}
        wipedCount={deleting?.id != null ? sync[deleting.id]?.wiped : undefined}
        onClose={() => {
          // Cancelled: the card stays.
          deleteFocus.forget();
          setDeleting(null);
        }}
        onDeleted={() => {
          setDeleting(null);
          void load(false);
        }}
      />
    </>
  );
}

/** Name (the card's link), its tags, and the description in full. */
function ConfigIdentity({ c }: { c: Configuration }) {
  const locked = isLocked(c);
  const description = c.description ? String(c.description) : '';
  return (
    <div className="v2-configs-id">
      <div className="v2-configs-id__line">
        <Link to={paths.configuration(c.id ?? '')} className="v2-configs-id__name">
          {c.name}
        </Link>
        {locked ? (
          <Badge tone="neutral" icon={<IconLockSmall />}>
            Built-in
          </Badge>
        ) : null}
        {c.kioskMode ? <Badge>Kiosk</Badge> : null}
        {/* Each warning says what to do in its own words: a tooltip never shows on a phone. */}
        {hasDefaultPin(c) ? <Badge tone="warn">Default PIN: change it</Badge> : null}
        {hasNoPin(c) ? <Badge tone="warn">No PIN: set one</Badge> : null}
        {hasLegacyPin(c) ? <Badge tone="warn">Old PIN: set a new one</Badge> : null}
      </div>
      {description ? (
        <span className="v2-configs-id__desc">{description}</span>
      ) : null}
    </div>
  );
}

/** The main app with its version; "—" when there is none (or the library failed). */
function MainApp({
  c,
  apps,
  assigned,
}: {
  c: Configuration;
  apps: Application[];
  /** undefined = loading, null = failed. */
  assigned: ConfigApp[] | null | undefined;
}) {
  const mainId = (c.mainAppId as number | null | undefined) ?? undefined;
  const main = mainId != null ? assigned?.find((a) => a.usedVersionId === mainId) : undefined;
  const label = main ? `${main.name ?? main.pkg}${main.version ? ` ${main.version}` : ''}` : appNameForVersionId(apps, mainId, assigned ?? []);
  return (
    <span className="v2-configs-main">
      {label}
    </span>
  );
}

/** The sync bar and its line: how many of the configuration's devices run it. */
function SyncCell({ row, failed, loaded, grow }: { row?: ConfigSyncSummary; failed: boolean; loaded: boolean; grow?: boolean }) {
  if (!loaded) return <Skeleton width="60%" />;
  const line = syncLine(row, failed);
  return (
    <div className="v2-configs-sync">
      {/* Nothing to show while no device uses it: no empty track. */}
      {line.segments.length > 0 ? <StackedBar segments={line.segments} track grow={grow} /> : null}
      <span className={`v2-configs-sync__text is-${line.tone}`}>{line.text}</span>
    </div>
  );
}

/**
 * The card's "…" menu: actions not shown in its footer ("Sync devices" when the user can wake devices and the
 * configuration has active devices, and Delete for custom configurations when the user has copy_config).
 */
function RowMenu({
  c,
  onSync,
  syncing,
  onDelete,
}: {
  c: Configuration;
  onSync?: () => void;
  syncing?: boolean;
  onDelete?: () => void;
}) {
  const intl = useIntl();
  const canDelete = !isLocked(c) && !!onDelete;
  const menu: MenuEntry[] = [];
  if (onSync) {
    const syncLabel = intl.formatMessage(cardMenuMessages.syncDevices);
    menu.push({
      key: 'sync-devices',
      label: syncLabel,
      textValue: syncLabel,
      icon: <IconSync />,
      disabled: syncing,
      onSelect: onSync,
    });
  }
  if (canDelete) {
    if (menu.length > 0) menu.push('separator');
    menu.push({ key: 'delete', label: 'Delete', textValue: 'Delete', icon: <IconTrash />, danger: true, onSelect: onDelete });
  }
  if (menu.length === 0) return null;
  return <Menu items={menu} label={`More for ${c.name}`} iconSize="xs" align="end" />;
}

/** A card's facts, named the same while it loads. */
const FACTS = { main: 'Main app', apps: 'Apps', devices: 'Devices' };

/** A configuration card's shape (name, description, facts, sync bar, buttons) while the list loads. */
function ConfigCardSkeleton() {
  const fact = (key: string, label: string, width: string) => ({ key, label, value: <Skeleton width={width} /> });
  return (
    <Card className="v2-configs-card">
      <div className="v2-configs-id">
        <Skeleton width="50%" />
        <Skeleton width="85%" />
      </div>
      <MetaGrid
        boxed
        className="v2-configs-card__meta"
        columns="minmax(0, 1.6fr) repeat(2, minmax(0, 1fr))"
        cells={[fact('main', FACTS.main, '70%'), fact('apps', FACTS.apps, '2ch'), fact('devices', FACTS.devices, '2ch')]}
      />
      <div className="v2-configs-sync">
        <Skeleton height="6px" radius="full" />
        <Skeleton width="45%" />
      </div>
      <div className="v2-configs-card__foot">
        <Skeleton width="4em" height="control" />
        <Skeleton width="6em" height="control" />
      </div>
    </Card>
  );
}

/**
 * One configuration as a card: name, tags and description with its "…" menu (Delete); main app, apps and devices;
 * the sync bar; and its actions (Edit or View, Duplicate).
 */
function ConfigCard({
  c,
  apps,
  assigned,
  sync,
  syncFailed,
  syncLoaded,
  onSync,
  syncing,
  onCopy,
  onDelete,
  watched,
  settle,
  onSettled,
}: {
  c: Configuration;
  apps: Application[];
  /** undefined = loading, null = failed. */
  assigned: ConfigApp[] | null | undefined;
  sync?: ConfigSyncSummary;
  syncFailed: boolean;
  syncLoaded: boolean;
  /** Wake devices on this configuration; left out without edit_devices or when zero active devices use it. */
  onSync?: () => void;
  syncing?: boolean;
  /** Duplicate and Delete, left out for a role without copy_config. */
  onCopy?: () => void;
  onDelete?: () => void;
  /** Just saved: its sync bar glides as its devices report. */
  watched?: boolean;
  /** Just saved and back on the list: the card settles into place once. */
  settle?: boolean;
  onSettled?: () => void;
}) {
  const locked = isLocked(c);
  const to = paths.configuration(c.id ?? '');
  const devices = sync?.total ?? (syncFailed ? '—' : syncLoaded ? 0 : undefined);
  return (
    <Card
      as="article"
      aria-label={c.name}
      className={cx('v2-configs-card', settle && 'v2-configs-card--settle')}
      onAnimationEnd={settle ? (e) => e.target === e.currentTarget && onSettled?.() : undefined}
    >
      <div className="v2-configs-card__top">
        <ConfigIdentity c={c} />
        <RowMenu c={c} onSync={onSync} syncing={syncing} onDelete={onDelete} />
      </div>
      <MetaGrid
        boxed
        className="v2-configs-card__meta"
        columns="minmax(0, 1.6fr) repeat(2, minmax(0, 1fr))"
        cells={[
          { key: 'main', label: FACTS.main, value: <MainApp c={c} apps={apps} assigned={assigned} /> },
          {
            key: 'apps',
            label: FACTS.apps,
            value: assigned === undefined ? <Skeleton width="2ch" /> : assigned === null ? '—' : assigned.length,
          },
          { key: 'devices', label: FACTS.devices, value: devices === undefined ? <Skeleton width="2ch" /> : devices },
        ]}
      />
      <SyncCell row={sync} failed={syncFailed} loaded={syncLoaded} grow={watched} />
      <div className="v2-configs-card__foot">
        <ButtonLink to={to} size="sm" icon={locked ? undefined : <IconPencil />}>
          {locked ? 'View' : 'Edit'}
        </ButtonLink>
        {onCopy ? (
          <Button size="sm" icon={<IconCopy />} onClick={onCopy}>
            {locked ? 'Duplicate to edit' : 'Duplicate'}
          </Button>
        ) : null}
      </div>
    </Card>
  );
}
