import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import type { Application } from '../api/applications';
import type { CommandHistoryItem, QueueCommandRequest } from '../api/commands';
import type { AppInfo } from '../api/deviceApps';
import {
  Button,
  Callout,
  Card,
  CardHeader,
  Checkbox,
  EmptyState,
  IconApps,
  IconDownload,
  IconSync,
  IconWarning,
  RelativeTime,
  SearchInput,
  SkeletonRows,
  Table,
  Tooltip,
  type Column,
} from '../ui';
import { appsCsv, byLabel, filterApps, latestScan, scanProgress } from '../data/deviceApps';
import { DASH } from './deviceDetailFormat';

/** How long Scan now waits for the device, as the kiosk picker does (api/deviceApps runForResult). */
const SCAN_TIMEOUT_MS = 75_000;

/** The page's queue: toasts the outcome, nudges the device and refreshes the polled history. */
type Queue = (
  label: string,
  request: () => QueueCommandRequest,
  onQueued?: (cmdId: number | string | undefined) => void,
) => Promise<boolean>;

export interface AppScanState {
  /** Queued and not answered yet (and not timed out). */
  scanning: boolean;
  /** Why the last Scan now gave no list. */
  error: string | null;
  start: () => void;
}

/**
 * Scan now: queues apps.scan through the page's queue and follows it in the page's polled history, so there is no
 * second poll. Kept by the page, so a scan in flight survives a tab change; a different device forgets it.
 */
export function useAppScan(number: string | undefined, history: readonly CommandHistoryItem[], queue: Queue): AppScanState {
  const [queueing, setQueueing] = useState(false);
  const [queued, setQueued] = useState<string | null>(null);
  const [timedOut, setTimedOut] = useState(false);
  const seq = useRef(0);

  useEffect(() => {
    seq.current++;
    setQueueing(false);
    setQueued(null);
    setTimedOut(false);
  }, [number]);

  const progress = queued ? scanProgress(history, queued) : null;
  const waiting = progress?.state === 'pending';
  useEffect(() => {
    if (!waiting) return;
    const t = setTimeout(() => setTimedOut(true), SCAN_TIMEOUT_MS);
    return () => clearTimeout(t);
  }, [queued, waiting]);

  async function start() {
    const mine = ++seq.current;
    setQueueing(true);
    setQueued(null);
    setTimedOut(false);
    try {
      await queue('App scan', () => ({ type: 'apps.scan' }), (cmdId) => {
        if (mine === seq.current && cmdId != null) setQueued(String(cmdId));
      });
    } finally {
      if (mine === seq.current) setQueueing(false);
    }
  }

  return {
    scanning: queueing || (waiting && !timedOut),
    error:
      progress?.state === 'failed'
        ? progress.reason
        : waiting && timedOut
          ? 'Timed out waiting for the device (is it online?)'
          : null,
    start: () => void start(),
  };
}

/** A package name that may wrap after its dots: it has no spaces, so one long name would widen the table. */
function wrapAtDots(name: string): ReactNode {
  const parts = name.split('.');
  return parts.map((part, i) => (i < parts.length - 1 ? [part, '.', <wbr key={i} />] : part));
}

const COLUMNS: ReadonlyArray<Column<AppInfo>> = [
  // An app without a name is listed by its package: that one wraps after its dots too.
  { key: 'app', header: 'App', cell: (a) => (a.label === a.pkg ? wrapAtDots(a.pkg) : a.label), className: 'v2-device-apps__name' },
  { key: 'pkg', header: 'Package', cell: (a) => wrapAtDots(a.pkg), mono: true, className: 'v2-device-apps__name' },
  {
    key: 'version',
    header: 'Version',
    cell: (a) => `${a.versionName ?? DASH}${a.versionCode != null ? ` (${a.versionCode})` : ''}`,
    mono: true,
  },
  { key: 'type', header: 'Type', cell: (a) => (a.system ? 'System' : 'User') },
];

function downloadCsv(name: string, text: string) {
  const url = URL.createObjectURL(new Blob(['\uFEFF' + text], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

/** The library's names for its uploaded apps, by package; empty while it loads, or when it can't be read. */
function libraryNames(library: readonly Application[] | null | undefined): ReadonlyMap<string, string> {
  if (!Array.isArray(library)) return new Map();
  const named = library.filter((a) => !a.system && typeof a.pkg === 'string' && typeof a.name === 'string' && a.name.trim());
  return new Map(named.map((a) => [a.pkg, a.name.trim()]));
}

/**
 * The device's installed apps from its latest apps.scan in the polled history: the apps with a launcher icon, as the
 * agent reports them. Scan now (`scan`, only for a role with edit_devices) asks the device again; Export CSV writes
 * every app, system ones included, for app audits.
 */
export function AppsTab({
  number,
  history,
  loaded,
  scan,
  library,
}: {
  number: string;
  history: readonly CommandHistoryItem[];
  loaded: boolean;
  scan?: AppScanState;
  /** The library, as the device page loads it; null while it loads, or when this role can't read it. */
  library?: readonly Application[] | null;
}) {
  const titleId = useId();
  const [query, setQuery] = useState('');
  const [showSystem, setShowSystem] = useState(false);
  const latest = useMemo(() => latestScan(history), [history]);
  const names = useMemo(() => libraryNames(library), [library]);
  // An app in the library goes by the name the admin set there, as the library shows it, not the name the app gives
  // itself on the device. The library's system records (Settings, …) and unknown apps keep the device's label.
  const all = useMemo(
    () => (latest?.apps ?? []).map((a) => (names.has(a.pkg) ? { ...a, label: names.get(a.pkg) as string } : a)).sort(byLabel),
    [latest, names],
  );
  const shown = filterApps(all, query, showSystem);
  const systemHidden = !showSystem && all.some((a) => a.system);
  const counted = showSystem ? all.length : all.filter((a) => !a.system).length;

  let empty: { title: string; text?: string } | null = null;
  if (!latest) {
    empty = {
      title: 'No recent scan',
      text: `The device’s recent commands hold no finished app scan.${scan ? ' Scan now asks it for its apps.' : ''}`,
    };
  } else if (all.length === 0) {
    empty = { title: 'The last scan listed no apps', text: scan ? 'Give the device a moment after an update, then scan again.' : undefined };
  }

  // When a scan lists apps, Scan now moves from the empty state to the header as a new button, and focus would drop to
  // the page. The header's takes focus if the empty state's had it as it went.
  const scanHadFocus = useRef(false);
  const leavesEmpty = useCallback((el: HTMLButtonElement | null) => {
    if (!el) return;
    return () => {
      scanHadFocus.current = document.activeElement === el;
    };
  }, []);
  const entersHeader = useCallback((el: HTMLButtonElement | null) => {
    if (el && scanHadFocus.current) {
      scanHadFocus.current = false;
      el.focus();
    }
  }, []);

  const scanButton = (ref: (el: HTMLButtonElement | null) => void) =>
    scan ? (
      <Button
        ref={ref}
        size="sm"
        className="v2-device-apps__scan"
        icon={<IconSync />}
        pending={scan.scanning}
        pendingLabel="Scanning…"
        onClick={scan.start}
      >
        Scan now
      </Button>
    ) : null;

  return (
    <Card padding="list" clip aria-labelledby={titleId} className="v2-device-apps">
      <CardHeader
        inset
        spacing={8}
        title="Installed apps"
        titleId={titleId}
        subtitle="The apps with a launcher icon, from the device’s latest scan."
        actions={
          <>
            {latest ? (
              <span className="v2-device-meta">
                {counted} app{counted === 1 ? '' : 's'}
                {latest.scannedAt ? (
                  <>
                    {' · scanned '}
                    <RelativeTime value={latest.scannedAt} />
                  </>
                ) : null}
              </span>
            ) : null}
            {/* X7: nothing to export until a scan lists apps. */}
            {all.length ? (
              <Tooltip content="All apps, system ones included">
                <Button size="sm" icon={<IconDownload size={16} />} onClick={() => downloadCsv(`apps-${number}.csv`, appsCsv(all))}>
                  Export CSV
                </Button>
              </Tooltip>
            ) : null}
            {/* With nothing listed, Scan now sits in the empty state that points to it. */}
            {empty ? null : scanButton(entersHeader)}
          </>
        }
      />
      {scan?.error || scan?.scanning || all.length ? (
        <div className="v2-device-apps__body">
          {scan?.error ? (
            <Callout tone="alert" role="alert" icon={<IconWarning size={16} />}>
              {scan.error}
            </Callout>
          ) : null}
          {scan?.scanning ? (
            <p className="v2-device-meta" role="status">
              Asking the device for its apps…
            </p>
          ) : null}
          {all.length ? (
            <div className="v2-device-apps__tools">
              <SearchInput
                className="v2-device-apps__search"
                aria-label="Search apps"
                placeholder="Search name or package"
                value={query}
                onChange={setQuery}
              />
              <Checkbox label="Show system apps" checked={showSystem} onChange={(e) => setShowSystem(e.target.checked)} />
            </div>
          ) : null}
        </div>
      ) : null}
      {!loaded && !all.length ? (
        <SkeletonRows compact count={5} label="Loading the last scan" />
      ) : empty ? (
        <div className="v2-device-cmds__empty">
          <EmptyState bare icon={<IconApps />} title={empty.title} action={scanButton(leavesEmpty)}>
            {empty.text ?? null}
          </EmptyState>
        </div>
      ) : (
        <Table
          aria-label="Installed apps"
          columns={COLUMNS}
          rows={shown}
          rowKey={(a) => a.pkg}
          minWidth={560}
          empty={`No apps match.${systemHidden ? ' System apps are hidden.' : ''}`}
        />
      )}
    </Card>
  );
}
