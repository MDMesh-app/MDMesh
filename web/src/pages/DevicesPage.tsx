import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { FormattedMessage, defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import type { CommandTemplateExt } from '../api/commands';
import { listConfigurations, type ConfigurationSummary } from '../api/configurations';
import type { DeviceView } from '../api/devices';
import { LOAD_DEVICES_FAILED, useDevices } from '../data/useDevices';
import { useNow } from '../data/useNow';
import { field, readStorage, useSavedView } from '../data/useSavedView';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { withCoreDevicesParts } from '../ext/core/lists';
import { ActionDialog } from './DeviceDetailControl';
import { ORDER } from '../ext/core/order';
import {
  BulkActions,
  useBulkActions,
  useDeviceActionHelpers,
  useListColumns,
  useRowMenu,
  type PlacedColumn,
} from '../ext/hosts/lists';
import { usePermission } from '../ext/permissions';
import { DASH, orDash } from '../ui/format';
import { paths } from '../routes';
import {
  BulkSelectionBar,
  Button,
  ButtonLink,
  Callout,
  Card,
  DeviceInspectorDrawer,
  ErrorState,
  Field,
  IconClose,
  IconFilter,
  Input,
  Popover,
  Select,
  SkeletonRows,
  Tooltip,
  Checkbox,
  Chip,
  ConfigSync,
  DEVICE_KIND_LABEL,
  DeviceIdentity,
  EmptyState,
  IconButton,
  IconCards,
  IconDevices,
  IconPlus,
  IconSync,
  IconTable,
  IconWarning,
  Menu,
  Notice,
  PageHeader,
  Pagination,
  PresenceStatus,
  RelativeTime,
  SearchInput,
  Segmented,
  Table,
  cx,
  deriveDeviceKind,
  isEditableTarget,
  useMediaQuery,
  useStickyValue,
  type DeviceKind,
  type SortDir,
  type TableProps,
  isRowClick,
  noShiftSelect,
  shiftOf,
  shiftSpace,
} from '../ui';
import {
  LOW_BATTERY_THRESHOLD,
  sameViewFilter,
  useFleetBattery,
  useFleetViews,
  type FleetViewFilter,
  type SavedFleetView,
} from '../data/useFleetViews';
import { ChangeConfigurationModal, DeleteDevicesModal, RunActionModal } from '../ui/BulkModals';
import { ISSUE_ORDER, ISSUE_REASON, checkedCount, countFleet, issueKind, type IssueKind, type Presence } from '../data/fleetHealth';
import { useSyncNow } from '../data/useSyncNow';
import { useFleetSync } from '../data/useFleetSync';
import { useLanding } from '../data/useLanding';
import { ISSUE_CHIP, syncKind, syncLabel } from './devicesStatus';
import './DevicesPage.css';
import { apiErrorText, asSentence } from '../api/errorText';

type View = 'table' | 'cards';
type StatusFilter = 'all' | Presence;
type SortKey = 'attention' | 'lastSeen' | 'name' | 'config' | 'android';
interface Sort {
  /** One of core's keys, or an extension column's (table view only). */
  key: SortKey | string;
  dir: SortDir;
}

/** Written, unscoped, by consoles up to 0.6: the first user with nothing saved takes them (useSavedView). */
const OLD_VIEW_KEY = 'mdmesh-v2-devices-view';
const OLD_PAGE_SIZE_KEY = 'mdmesh-v2-devices-page-size';
const OLD_KEYS = [OLD_VIEW_KEY, OLD_PAGE_SIZE_KEY];
const TABLE_PAGE_SIZES = [10, 50, 100] as const;
/** Cards page: 12 fills 2-, 3- and 4-column grids evenly (shows 9 at 3 columns). */
const CARDS_PAGE_SIZE = 12;
/** Below this the table becomes cards and the switch hides. */
const NARROW_QUERY = '(max-width: 900px)';

const SORT_DEFAULT_DIR: Record<SortKey, SortDir> = {
  attention: 'ascending',
  lastSeen: 'descending',
  name: 'ascending',
  config: 'ascending',
  android: 'descending',
};
const SORT_LABEL: Record<SortKey, string> = {
  attention: 'Needs attention first',
  lastSeen: 'Last seen',
  name: 'Name',
  config: 'Configuration',
  android: 'Android version',
};
/** The Sort picker's value for a sort it doesn't list (a reversed column, an extension column). */
const CURRENT_SORT = '';
const messages = defineMessages<{
  reversed: { sort: string };
  otherColumn: NoMessageValues;
  filtersOn: { count: number };
  sortedBy: { sort: string };
  checking: NoMessageValues;
  checkFailed: NoMessageValues;
  noneNeedAttention: NoMessageValues;
  notAllChecked: NoMessageValues;
  nameUnknown: { name: string };
  nameAtLeast: { name: string; count: number };
  show: NoMessageValues;
  stateChecking: NoMessageValues;
  stateNotChecked: NoMessageValues;
}>({
  reversed: { id: 'devices.sort.reversed', defaultMessage: '{sort}, reversed' },
  otherColumn: { id: 'devices.sort.otherColumn', defaultMessage: 'Another column' },
  filtersOn: { id: 'devices.filter.on', defaultMessage: '{count} on' },
  sortedBy: { id: 'devices.filter.sortedBy', defaultMessage: 'sorted by {sort}' },
  checking: { id: 'devices.check.pending', defaultMessage: 'Checking which need attention' },
  checkFailed: { id: 'devices.check.failed', defaultMessage: 'Couldn’t check which need attention' },
  noneNeedAttention: { id: 'devices.check.none', defaultMessage: 'None need attention' },
  notAllChecked: { id: 'devices.check.partial', defaultMessage: 'Not all devices were checked' },
  nameUnknown: { id: 'devices.filter.notKnown', defaultMessage: '{name}, not known' },
  nameAtLeast: { id: 'devices.filter.atLeast', defaultMessage: '{name}, at least {count}' },
  show: { id: 'devices.check.show', defaultMessage: 'Show' },
  stateChecking: { id: 'devices.state.checking', defaultMessage: 'Checking' },
  stateNotChecked: { id: 'devices.state.notChecked', defaultMessage: 'Not checked' },
});
/** Table and cards: needs attention first, then the most recently seen. */
const DEFAULT_SORT: Sort = { key: 'attention', dir: SORT_DEFAULT_DIR.attention };
const PRESENCE_RANK: Record<Presence, number> = { attention: 0, online: 1, offline: 2, wiped: 3 };
const isCoreSort = (key: string): key is SortKey => Object.prototype.hasOwnProperty.call(SORT_LABEL, key);

/** What Devices saves (data/useSavedView.ts). `sort` null is the default; an extension column's key is checked at use. */
interface DevicesLook {
  sort: Sort | null;
  view: View;
  pageSize: number;
}
function parseLook(raw: unknown): DevicesLook {
  const stored = raw ?? { view: readStorage(OLD_VIEW_KEY), pageSize: Number(readStorage(OLD_PAGE_SIZE_KEY)) };
  const sort = field(stored, 'sort');
  const key = field(sort, 'key');
  const dir = field(sort, 'dir');
  const view = field(stored, 'view');
  const pageSize = field(stored, 'pageSize');
  return {
    sort: typeof key === 'string' && key !== '' && (dir === 'ascending' || dir === 'descending') ? { key, dir } : null,
    view: view === 'cards' ? 'cards' : 'table',
    pageSize: (TABLE_PAGE_SIZES as readonly unknown[]).includes(pageSize) ? (pageSize as number) : TABLE_PAGE_SIZES[0],
  };
}

const deviceName = (d: DeviceView) => d.description?.trim() || d.number;
const compareText = (a: string, b: string) => a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
const errText = apiErrorText;

/** Interactive descendants handle their own clicks; a click elsewhere on a row or card opens (or selects) it. */

/** Devices, table and cards. Classic: pages/DevicesPage.tsx. */
export function DevicesPage() {
  const intl = useIntl();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const { devices, total, configurations, loading, error, known, query: serverQuery, reload } = useDevices();
  // Sync now and Enroll write to devices (ext/core/access.ts); the row and bulk actions say so themselves
  // (ext/core/lists.tsx). A role without edit_devices gets the list to read.
  const canEdit = usePermission(CORE_ACTION_ACCESS.editDevices);
  const extensionColumns = useListColumns('devices');
  const bulkActions = useBulkActions();

  // The sort, view and page size this user left the page with.
  const [look, saveLook] = useSavedView('devices', parseLook, OLD_KEYS);

  // ---- view: URL ?view=cards wins, then the saved choice; narrow screens always get cards ----
  const narrow = useMediaQuery(NARROW_QUERY);
  const urlView = params.get('view');
  const chosenView: View = urlView === 'cards' || urlView === 'table' ? urlView : look.view;
  const view: View = narrow ? 'cards' : chosenView;
  const setView = (v: View) => {
    saveLook({ view: v });
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        if (v === 'cards') next.set('view', 'cards');
        else next.delete('view');
        return next;
      },
      { replace: true },
    );
  };

  // ---- filters ----
  const [q, setQ] = useState('');
  // ?status=online|attention|offline|wiped; the Overview legend (and its wiped count) links here with it.
  const urlStatus = params.get('status');
  const status: StatusFilter =
    urlStatus === 'online' || urlStatus === 'attention' || urlStatus === 'offline' || urlStatus === 'wiped'
      ? urlStatus
      : 'all';
  const setStatus = (v: StatusFilter) =>
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        if (v === 'all') next.delete('status');
        else next.set('status', v);
        return next;
      },
      { replace: true },
    );
  const [issue, setIssue] = useState<IssueKind | null>(null);
  const [type, setType] = useState<'all' | DeviceKind>('all');
  const [android, setAndroid] = useState('all');
  const [dupOnly, setDupOnly] = useState(false);
  const [lowBatteryOnly, setLowBatteryOnly] = useState(false);
  // Slide-over Device Inspector Drawer (#2) and keyboard triage row focus (#3).
  const [inspectedId, setInspectedId] = useState<number | null>(null);
  const [focusedId, setFocusedId] = useState<number | null>(null);
  const searchWrapRef = useRef<HTMLDivElement>(null);
  // Saved Fleet Views (#5) + quiet battery probe for "Low battery".
  const { views: fleetViews, saveView, removeView } = useFleetViews();
  const [saveViewName, setSaveViewName] = useState('');
  const [savePopoverOpen, setSavePopoverOpen] = useState(false);
  const batteryLevels = useFleetBattery(devices);
  // ?config=<id> or ?config=none (Unassigned); the Configurations page links here with it.
  const configFilter = params.get('config') ?? 'all';
  const setConfigFilter = (v: string) =>
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        if (v === 'all') next.delete('config');
        else next.set('config', v);
        return next;
      },
      { replace: true },
    );

  // An extension column's sort applies to the table; the cards then sort as they do by default, and so does the
  // table once that column is gone (a role refresh, a plugin turned off).
  const sortable = (key: string) =>
    isCoreSort(key) || (view === 'table' && extensionColumns.compare(key, 'ascending') !== undefined);
  const sort = look.sort && sortable(look.sort.key) ? look.sort : DEFAULT_SORT;
  const isDefaultSort = sort.key === DEFAULT_SORT.key && sort.dir === DEFAULT_SORT.dir;
  // The default is saved as null, so a user who never changed it follows the default if it ever changes.
  const setSort = (s: Sort) => saveLook({ sort: s.key === DEFAULT_SORT.key && s.dir === DEFAULT_SORT.dir ? null : s });

  const pageSize = view === 'cards' ? CARDS_PAGE_SIZE : look.pageSize;
  const [page, setPage] = useState(1);

  // ---- selection + dialogs ----
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [dialog, setDialog] = useState<
    | { kind: 'run'; ids: number[]; devices: DeviceView[] }
    | { kind: 'move' | 'delete'; ids: number[]; label?: string; fromSelection: boolean }
    | { kind: 'action'; device: DeviceView; template: CommandTemplateExt }
    | null
  >(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [allConfigs, setAllConfigs] = useState<ConfigurationSummary[] | null>(null);
  const [allConfigsError, setAllConfigsError] = useState<string | null>(null);

  useEffect(() => {
    listConfigurations()
      .then((l) => setAllConfigs([...l].sort((a, b) => compareText(a.name, b.name))))
      .catch((e) => {
        const detail = errText(e);
        setAllConfigsError(`Could not load the configurations${detail ? `: ${asSentence(detail)}` : '.'} Reload the page to try again.`);
      });
  }, []);

  // Online / offline decays as devices go quiet.
  const now = useNow(30_000);

  // Server-side search (debounced): the list is one request of up to 1000, so the query goes to the API too. Until
  // that answer arrives the loaded list is filtered here; after it, the server's matches are shown as they are (it
  // also matches serial, model, IMEI, group names and other fields this page does not hold).
  // useDevices applies only the latest request's answer and reports which search it answers (serverQuery).
  const firstSearch = useRef(true);
  const requested = useRef('');
  useEffect(() => {
    if (firstSearch.current) {
      firstSearch.current = false;
      return;
    }
    const value = q.trim();
    const t = setTimeout(() => {
      requested.current = value;
      void reload(value);
    }, 300);
    return () => clearTimeout(t);
  }, [q, reload]);

  const configName = useCallback(
    (d: DeviceView) =>
      d.configurationId == null
        ? 'Unassigned'
        : (configurations[String(d.configurationId)]?.name ?? `Configuration #${d.configurationId}`),
    [configurations],
  );

  // Type is derived: kiosk mode → kiosk, else hints from the name. The list API has no telemetry and no
  // admin-set type.
  const kindOf = useMemo(() => {
    const m = new Map<number, DeviceKind>();
    for (const d of devices) m.set(d.id, deriveDeviceKind({ kioskMode: d.kioskMode, name: deviceName(d) }));
    return m;
  }, [devices]);
  const kind = useCallback((d: DeviceView): DeviceKind => kindOf.get(d.id) ?? 'phone', [kindOf]);

  // A hardware id shared by more than one row = the same physical device enrolled twice.
  // A wiped row (wipedAt) is left out of All, so it neither counts as a duplicate nor makes its twin one (#137).
  const dupCount = useMemo(() => {
    const m = new Map<string, number>();
    for (const d of devices) if (d.hardwareId && d.wipedAt == null) m.set(d.hardwareId, (m.get(d.hardwareId) ?? 0) + 1);
    return m;
  }, [devices]);
  const dupOf = useCallback((d: DeviceView) => (d.hardwareId && d.wipedAt == null ? (dupCount.get(d.hardwareId) ?? 0) : 0), [dupCount]);
  const dupTotal = useMemo(() => devices.filter((d) => dupOf(d) > 1).length, [devices, dupOf]);
  useEffect(() => {
    if (dupTotal === 0 && dupOnly) setDupOnly(false);
  }, [dupTotal, dupOnly]);

  // ---- filter, sort, page ----
  const needle = q.trim().toLowerCase();
  const textFilter = needle !== '' && needle !== serverQuery.toLowerCase();
  // Everything except presence (which needs the sync state of what is on screen).
  const baseFiltered = useMemo(
    () =>
      devices.filter((d) => {
        if (configFilter === 'none') {
          if (d.configurationId != null) return false;
        } else if (configFilter !== 'all' && String(d.configurationId) !== configFilter) return false;
        if (android !== 'all' && d.androidVersion !== android) return false;
        if (type !== 'all' && kind(d) !== type) return false;
        if (dupOnly && dupOf(d) <= 1) return false;
        if (lowBatteryOnly) {
          const lvl = batteryLevels.get(d.id);
          if (lvl === undefined || lvl >= LOW_BATTERY_THRESHOLD) return false;
        }
        if (textFilter) {
          const hay = [d.number, d.description, d.serial, d.imei, d.info?.imei, ...(d.reportedImeis ?? []), d.phone, configName(d), ...(d.groups ?? []).map((g) => g.name)]
            .filter(Boolean)
            .join(' ')
            .toLowerCase();
          if (!hay.includes(needle)) return false;
        }
        return true;
      }),
    [devices, configFilter, android, type, kind, dupOnly, dupOf, lowBatteryOnly, batteryLevels, textFilter, needle, configName],
  );

  const [visible, setVisible] = useState<DeviceView[]>([]);
  const { syncOf, askFailed, presenceOf, check, asking, refresh } = useFleetSync(devices, loading, visible);
  const presence = useCallback((d: DeviceView) => presenceOf(d, now), [presenceOf, now]);

  // The first load lands in one piece: the list, its counts, the attention strip and the subtitle appear together
  // once the sync check has settled (or after a second, whichever comes first), instead of the strip popping in above
  // a table that is already showing. A failed load hasn't landed: its retry does. Later refreshes keep what is on
  // screen.
  const { landed: settled, late, release } = useLanding(known, check);
  // Landed without the answers: they fill in where they belong, but rows don't move under the reader and the strip
  // keeps its one line, until the user asks for something else. A later check that knows nothing yet (a search, all of
  // whose results are new) holds the rows only until it has answered.
  const waiting = check === 'pending';
  const held = (late || waiting) && status !== 'attention' && issue === null;
  // The last finished check left devices out: the strip says so, and still does while the next one runs.
  const [gap, setGap] = useState(false);
  const incomplete = check === 'partial' || check === 'failed';
  if (!asking && gap !== incomplete) setGap(incomplete);

  const counts = useMemo(() => countFleet(devices, presence, (d) => syncOf(d) !== undefined), [devices, presence, syncOf]);
  // What "All" shows: a wiped device erased itself and no longer reports, so it shows under Wiped only (#137).
  const active = devices.length - counts.wiped;
  // The counts are known once a load has landed, and not after a failed one, nor while its retry runs: "—", never 0.
  const countsKnown = settled && known;
  // Online (and healthy) and Needs attention also rest on the sync check: "—" until it has answered, "3+" when it
  // couldn't cover every device.
  const checkedOf = (n: number) => (countsKnown ? (checkedCount(n, check) ?? DASH) : DASH);
  const statusOption = (value: StatusFilter, label: string, n: number, checked = false) => {
    const count = checked ? checkedOf(n) : countsKnown ? n : DASH;
    // "—" and "3+" in words, for a screen reader.
    const ariaLabel =
      count === DASH
        ? intl.formatMessage(messages.nameUnknown, { name: label })
        : checked && check === 'partial'
          ? intl.formatMessage(messages.nameAtLeast, { name: label, count: n })
          : undefined;
    return { value, label, count, ariaLabel };
  };
  // No devices at all: the status and view choices have nothing to sort, so only the empty state shows.
  const noDevices = countsKnown && devices.length === 0 && !serverQuery;

  const issues = useMemo(() => {
    const m: Partial<Record<IssueKind, number>> = {};
    for (const d of devices) {
      if (presence(d) !== 'attention') continue;
      const k = issueKind(syncOf(d));
      if (k) m[k] = (m[k] ?? 0) + 1;
    }
    return m;
  }, [devices, presence, syncOf]);

  const filtered = useMemo(
    () =>
      baseFiltered.filter((d) => {
        if (status === 'all' ? presence(d) === 'wiped' : presence(d) !== status) return false;
        if (issue && issueKind(syncOf(d)) !== issue) return false;
        return true;
      }),
    [baseFiltered, status, issue, presence, syncOf],
  );

  const sorted = useMemo(() => {
    const sign = sort.dir === 'ascending' ? 1 : -1;
    const bySeen = (a: DeviceView, b: DeviceView) => (b.lastUpdate ?? 0) - (a.lastUpdate ?? 0);
    const byName = (a: DeviceView, b: DeviceView) => compareText(deviceName(a), deviceName(b));
    const byExtension = extensionColumns.compare(sort.key, sort.dir);
    const cmp = (a: DeviceView, b: DeviceView): number => {
      if (byExtension) return byExtension(a, b) || byName(a, b);
      switch (sort.key) {
        case 'attention': {
          const rank = (d: DeviceView) => PRESENCE_RANK[held && presence(d) === 'attention' ? 'online' : presence(d)];
          const diff = rank(a) - rank(b);
          if (diff !== 0) return sign * diff;
          if (held) return bySeen(a, b) || byName(a, b);
          // Failed applies before other problems, then the most recently seen.
          const fa = syncOf(a)?.tone === 'alert' ? 0 : 1;
          const fb = syncOf(b)?.tone === 'alert' ? 0 : 1;
          return fa - fb || bySeen(a, b) || byName(a, b);
        }
        case 'lastSeen':
          return -sign * bySeen(a, b) || byName(a, b);
        case 'name':
          return sign * byName(a, b);
        case 'config':
          return sign * compareText(configName(a), configName(b)) || byName(a, b);
        case 'android':
          return sign * compareText(a.androidVersion ?? '', b.androidVersion ?? '') || byName(a, b);
        default:
          return byName(a, b); // not reached: `sort` is core's or a live extension column's
      }
    };
    return [...filtered].sort(cmp);
  }, [filtered, sort, held, presence, syncOf, configName, extensionColumns]);

  const pages = Math.max(1, Math.ceil(sorted.length / pageSize));
  const current = Math.min(page, pages);
  const pageRows = useMemo(() => sorted.slice((current - 1) * pageSize, current * pageSize), [sorted, current, pageSize]);

  // The sync probe asks about the page on screen; keyed by what it asks, so a re-render alone does not refire it but a
  // row that stays and has moved to another configuration does.
  const pageKey = pageRows.map((d) => `${d.id}:${d.configurationId}`).join(',');
  useEffect(() => {
    setVisible(pageRows);
    // pageKey stands in for pageRows
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pageKey]);

  // Back to the first page when the question changes.
  // Then the list may also be laid out in full, unless the answers are still on their way.
  const answered = useRef(false);
  answered.current = check !== 'pending';
  useEffect(() => {
    setPage(1);
    if (answered.current) release();
  }, [release, q, status, issue, type, configFilter, android, dupOnly, lowBatteryOnly, sort.key, sort.dir, view, pageSize]);

  // ---- options for the selects (values present in the list) ----
  const typeOptions = useMemo(() => {
    const s = new Set<DeviceKind>();
    for (const d of devices) s.add(kind(d));
    return (Object.keys(DEVICE_KIND_LABEL) as DeviceKind[]).filter((k) => s.has(k) || k === type);
  }, [devices, kind, type]);
  const configOptions = useMemo(() => {
    const m = new Map<string, string>();
    let unassigned = false;
    for (const d of devices) {
      if (d.configurationId == null) unassigned = true;
      else m.set(String(d.configurationId), configName(d));
    }
    // A linked configuration with no devices loaded still shows as selected.
    if (configFilter !== 'all' && configFilter !== 'none' && !m.has(configFilter)) {
      const known = configurations[configFilter]?.name ?? allConfigs?.find((c) => String(c.id) === configFilter)?.name;
      m.set(configFilter, known ?? `Configuration #${configFilter}`);
    }
    return {
      list: [...m.entries()].sort((a, b) => compareText(a[1], b[1])),
      unassigned: unassigned || configFilter === 'none',
    };
  }, [devices, configName, configFilter, configurations, allConfigs]);
  const androidOptions = useMemo(() => {
    const s = new Set<string>();
    for (const d of devices) if (d.androidVersion) s.add(d.androidVersion);
    if (android !== 'all') s.add(android);
    return [...s].sort((a, b) => compareText(b, a));
  }, [devices, android]);

  // ---- selection ----
  // Only rows that match the filters stay selected: a reload, search or filter change drops the rest, so the bar's
  // count, "Select all" and every bulk dialog act on devices the user can see (classic: filtered.every(...)).
  // While the list reloads, or the sync picture a filter depends on (Attention, an issue chip) is still being
  // rebuilt, rows drop out of `filtered` only for a moment: the selection waits rather than being wiped (counts and
  // bulk actions use `selectedIds`, which only ever holds visible rows).
  const syncFiltered = status === 'attention' || issue !== null;
  const settling = loading || (syncFiltered && (check === 'pending' || check === 'partial'));
  useEffect(() => {
    if (settling) return;
    setSelected((prev) => {
      if (prev.size === 0) return prev;
      const shown = new Set(filtered.map((d) => d.id));
      const next = new Set([...prev].filter((id) => shown.has(id)));
      return next.size === prev.size ? prev : next;
    });
  }, [filtered, settling]);
  const selectedIds = useMemo(() => filtered.filter((d) => selected.has(d.id)).map((d) => d.id), [filtered, selected]);
  // What a bulk action gets: the same devices, in the order the list shows them.
  const selectedRows = useMemo(() => sorted.filter((d) => selected.has(d.id)), [sorted, selected]);
  const toggle = (id: number) =>
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  const clearSel = () => setSelected(new Set());
  // Selecting is for the bulk actions, so a role without any gets no checkboxes, and a role refresh that takes the
  // last one away drops the selection, so a row click opens the device again. Wiped devices take no bulk action
  // (#137), and they show under Wiped only, so that view has no checkboxes either and no other view holds one.
  const canSelect = bulkActions.length > 0 && status !== 'wiped';
  useEffect(() => {
    if (!canSelect) setSelected((prev) => (prev.size === 0 ? prev : new Set()));
  }, [canSelect]);
  const selectionActive = canSelect && selectedIds.length > 0;

  // The device last toggled: Shift with the next one selects, or clears, every device between them on this page, in
  // the list's order, to match it.
  const anchor = useRef<number | null>(null);
  // An emptied selection (Clear, a bulk action done, the last box unticked) leaves no range to extend: the next
  // Shift+click starts afresh.
  useEffect(() => {
    if (selected.size === 0) anchor.current = null;
  }, [selected]);
  const pick = (d: DeviceView, shiftKey = false) => {
    const from = anchor.current;
    anchor.current = d.id;
    const ids = pageRows.map((r) => r.id);
    const a = from === null ? -1 : ids.indexOf(from);
    const b = ids.indexOf(d.id);
    if (!shiftKey || a < 0 || b < 0 || a === b) {
      toggle(d.id);
      return;
    }
    const on = selected.has(from as number);
    setSelected((prev) => {
      const next = new Set(prev);
      for (const id of ids.slice(Math.min(a, b), Math.max(a, b) + 1)) {
        if (on) next.add(id);
        else next.delete(id);
      }
      return next;
    });
  };

  // Once a selection is in progress, a click on a row or card toggles it (Shift+click for a range);
  // Cmd/Ctrl-click opens the full device page; a normal click opens the Slide-Over Device Inspector Drawer (#2)
  // while keeping list scroll, filters, and triage rhythm intact.
  const activate = (d: DeviceView, e?: { shiftKey: boolean; metaKey?: boolean; ctrlKey?: boolean }) => {
    if (selectionActive) {
      pick(d, !!e?.shiftKey);
      return;
    }
    if (e?.metaKey || e?.ctrlKey) {
      navigate(paths.device(d.number));
      return;
    }
    setFocusedId(d.id);
    setInspectedId(d.id);
  };

  // Tactile keyboard-first list triage (#3): J/K move smoothly through rows (and step live inside the Inspector),
  // Enter inspects, X toggles selection, / focuses search, Esc closes drawer or clears highlight.
  const inspectedIndex = useMemo(
    () => (inspectedId == null ? -1 : pageRows.findIndex((r) => r.id === inspectedId)),
    [inspectedId, pageRows],
  );
  const inspectedDevice = useMemo(
    () => (inspectedId == null ? null : devices.find((d) => d.id === inspectedId) ?? null),
    [inspectedId, devices],
  );

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (dialog || e.metaKey || e.ctrlKey || e.altKey) return;
      if (isEditableTarget(e.target)) return;
      if (document.querySelector('.v2-cmd-backdrop')) return;

      if (e.key === '/') {
        const input = searchWrapRef.current?.querySelector<HTMLInputElement>('input');
        if (input) {
          e.preventDefault();
          input.focus();
          input.select();
        }
        return;
      }
      if (pageRows.length === 0) return;

      const step = (delta: 1 | -1) => {
        e.preventDefault();
        const curId = inspectedId ?? focusedId;
        const curIdx = curId == null ? -1 : pageRows.findIndex((r) => r.id === curId);
        const nextIdx =
          curIdx < 0
            ? delta > 0
              ? 0
              : pageRows.length - 1
            : Math.max(0, Math.min(pageRows.length - 1, curIdx + delta));
        const nextDev = pageRows[nextIdx];
        if (!nextDev) return;
        setFocusedId(nextDev.id);
        if (inspectedId != null) setInspectedId(nextDev.id);
        requestAnimationFrame(() => {
          document.querySelector<HTMLElement>('[data-active-row="true"]')?.scrollIntoView({ block: 'nearest' });
        });
      };

      if (e.key === 'j' || e.key === 'J' || e.key === 'ArrowDown') {
        step(1);
      } else if (e.key === 'k' || e.key === 'K' || e.key === 'ArrowUp') {
        step(-1);
      } else if (e.key === 'Enter' && inspectedId == null) {
        const target = pageRows.find((r) => r.id === focusedId) ?? pageRows[0];
        if (target) {
          e.preventDefault();
          setFocusedId(target.id);
          setInspectedId(target.id);
        }
      } else if ((e.key === 'x' || e.key === 'X') && canSelect) {
        const target = pageRows.find((r) => r.id === (focusedId ?? inspectedId));
        if (target) {
          e.preventDefault();
          toggle(target.id);
        }
      } else if (e.key === 'Escape' && inspectedId == null && focusedId != null) {
        setFocusedId(null);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [dialog, pageRows, focusedId, inspectedId, canSelect]);

  // The latest search asked for (its answer may still be on the way), so a refresh never brings back an older one.
  const refreshList = useCallback(() => reload(requested.current), [reload]);
  const listHelpers = useDeviceActionHelpers(refreshList);

  // ---- per-device actions ----
  const { sending, sync } = useSyncNow();
  async function syncNow(d: DeviceView) {
    if (await sync(d.number)) refresh(d);
  }
  async function runConfirmedAction(device: DeviceView, template: CommandTemplateExt, values: Record<string, string>) {
    setActionBusy(true);
    try {
      const command = template.build
        ? { label: template.label, build: template.build }
        : { label: template.label, request: template.request };
      if (await listHelpers.sendCommand([device], command, values)) setDialog(null);
    } finally {
      setActionBusy(false);
    }
  }

  // The row menu and the bulk bar come from the registry: core's actions (ext/core/lists.tsx) pick the page's dialogs
  // out of these helpers, and extensions' get the same helpers' public part.
  const helpers = withCoreDevicesParts(listHelpers, {
    row: {
      move: (d) => ({
        key: 'move',
        label: 'Change configuration',
        onSelect: () => setDialog({ kind: 'move', ids: [d.id], label: d.number, fromSelection: false }),
      }),
      delete: (d) => ({
        key: 'delete',
        label: 'Delete',
        danger: true,
        onSelect: () => setDialog({ kind: 'delete', ids: [d.id], label: d.number, fromSelection: false }),
      }),
    },
    action: (device, template) => setDialog({ kind: 'action', device, template }),
    bulk: {
      run: () => setDialog({ kind: 'run', ids: selectedIds, devices: devices.filter((d) => selected.has(d.id)) }),
      move: () => setDialog({ kind: 'move', ids: selectedIds, fromSelection: true }),
      delete: () => setDialog({ kind: 'delete', ids: selectedIds, fromSelection: true }),
    },
  });
  const rowMenu = useRowMenu('devices', helpers);
  const hasRowActions = canEdit || rowMenu.available;

  const rowActions = (d: DeviceView, size: 'sm' | 'md') => {
    const items = rowMenu.items(d);
    // A wiped device erased itself: there is nothing to wake (core's Lock and Ring are greyed out too).
    const wiped = presence(d) === 'wiped';
    return (
      <div className={cx('v2-rowactions', size === 'sm' && 'v2-devices-actions--card')}>
        {canEdit ? (
          <Tooltip content="Sync now">
            <IconButton
              label={`Sync now: ${d.number}`}
              size={size === 'sm' ? 'sm' : 'xs'}
              disabled={sending(d.number) || wiped}
              onClick={() => void syncNow(d)}
            >
              <IconSync size={14} />
            </IconButton>
          </Tooltip>
        ) : null}
        {items.length ? <Menu label={`More actions for ${d.number}`} iconSize={size === 'sm' ? 'sm' : 'xs'} items={items} /> : null}
      </div>
    );
  };

  // ---- cells ----
  const statusOf = (d: DeviceView) => {
    const p = presence(d);
    const k = issueKind(syncOf(d));
    let reason: ReactNode;
    if (p === 'attention' && k) reason = ISSUE_REASON[k];
    else if (p === 'offline' && !d.lastUpdate) reason = 'Never checked in';
    else if (p === 'wiped') reason = <RelativeTime value={d.wipedAt} prefix="Wiped " />;
    return { status: p, unchecked: syncOf(d) === undefined, reason };
  };

  const configCell = (d: DeviceView, layout: 'stack' | 'row') => {
    const s = syncOf(d);
    const name = configName(d);
    if (s) return <ConfigSync layout={layout} name={name} sync={syncKind(s)} syncLabel={syncLabel(s)} />;
    // Not known: still being asked, or the question failed.
    const why = intl.formatMessage(askFailed(d) ? messages.stateNotChecked : messages.stateChecking);
    return <ConfigSync layout={layout} name={name} sync="notReported" syncLabel={why} />;
  };

  const identity = (d: DeviceView, variant: 'row' | 'card') => (
    <DeviceIdentity
      variant={variant}
      to={paths.device(d.number)}
      name={deviceName(d)}
      number={d.number}
      kind={kind(d)}
      dupCount={dupOf(d)}
    />
  );

  // Core's columns stay the page's own: their cells and sorting read the page's sync and presence state, and the
  // cards view and its sort menu share them. Extension columns take their places among them (ORDER.devicesColumn).
  const C = ORDER.devicesColumn;
  const coreColumns: PlacedColumn<DeviceView>[] = [
    { key: 'name', order: C.device, header: 'Device', sortable: true, cell: (d) => identity(d, 'row') },
    {
      key: 'attention',
      order: C.status,
      header: 'Status',
      sortable: true,
      className: 'v2-devices-status',
      cell: (d) => <PresenceStatus {...statusOf(d)} />,
    },
    { key: 'config', order: C.configuration, header: 'Configuration', sortable: true, cell: (d) => configCell(d, 'stack') },
    { key: 'android', order: C.android, header: 'Android', sortable: true, mono: true, cell: (d) => orDash(d.androidVersion) },
    {
      key: 'lastSeen',
      order: C.lastSeen,
      header: 'Last seen',
      sortable: true,
      className: 'v2-devices-seen',
      cell: (d) => <RelativeTime value={d.lastUpdate} />,
    },
  ];
  const columns = extensionColumns.place(
    coreColumns,
    hasRowActions ? [{ key: 'actions', header: 'Actions', headerHidden: true, shrink: true, cell: (d) => rowActions(d, 'md') }] : [],
  );

  const onSort = (key: string) => {
    setSort(
      sort.key === key
        ? { key, dir: sort.dir === 'ascending' ? 'descending' : 'ascending' }
        : { key, dir: isCoreSort(key) ? SORT_DEFAULT_DIR[key] : 'ascending' },
    );
  };

  // ---- header text ----
  const attentionText = checkedCount(counts.attention, check);
  // "1 needs attention", "2 need attention", and "1+ need attention": there may be more.
  const needAttention = (shown: ReactNode) => (
    <FormattedMessage
      id="devices.check.found"
      defaultMessage="{count, plural, one {{shown} needs attention} other {{shown} need attention}}"
      values={{ count: check === 'partial' ? 2 : counts.attention, shown }}
    />
  );
  const mono = (v: number | string) => <span className="v2-num">{v}</span>;
  // Written once the page lands (its line is reserved meanwhile); how many are online and healthy only once the sync
  // check has answered.
  let subtitle: ReactNode = null;
  if (settled && !error && active > 0) {
    subtitle = (
      <>
        {/* A capped list (over 1000) counts only the loaded devices: say so next to the server total. */}
        {total > devices.length ? <>{mono(total)} devices; </> : null}
        {attentionText === null ? (
          <FormattedMessage
            id="devices.subtitle.offline"
            defaultMessage="{offline} of {active} offline."
            values={{ offline: mono(counts.offline), active: mono(active) }}
          />
        ) : (
          <>
            {mono(checkedOf(counts.online))} of {total > devices.length ? 'the first ' : ''}
            {mono(active)} online now
            {counts.attention > 0 ? <>, {needAttention(mono(attentionText))}</> : null}
            {counts.offline > 0 ? <>, {mono(counts.offline)} offline</> : null}.
          </>
        )}
      </>
    );
  }

  const filtersActive =
    q.trim() !== '' ||
    status !== 'all' ||
    issue !== null ||
    type !== 'all' ||
    configFilter !== 'all' ||
    android !== 'all' ||
    dupOnly ||
    lowBatteryOnly;
  const clearFilters = () => {
    setQ('');
    setIssue(null);
    setType('all');
    // One URL update for both (separate setParams calls would each start from this render's params).
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        next.delete('status');
        next.delete('config');
        return next;
      },
      { replace: true },
    );
    setAndroid('all');
    setDupOnly(false);
    setLowBatteryOnly(false);
  };

  const currentViewFilter: FleetViewFilter = useMemo(
    () => ({ q, status, type, configFilter, android, lowBatteryOnly }),
    [q, status, type, configFilter, android, lowBatteryOnly],
  );
  const activeViewId = useMemo(
    () => fleetViews.find((v) => sameViewFilter(v.filter, currentViewFilter))?.id ?? null,
    [fleetViews, currentViewFilter],
  );
  const applyFleetView = (v: SavedFleetView) => {
    setQ(v.filter.q);
    setIssue(null);
    setType(v.filter.type);
    setAndroid(v.filter.android);
    setDupOnly(false);
    setLowBatteryOnly(v.filter.lowBatteryOnly);
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        if (v.filter.status === 'all') next.delete('status');
        else next.set('status', v.filter.status);
        if (v.filter.configFilter === 'all') next.delete('config');
        else next.set('config', v.filter.configFilter);
        return next;
      },
      { replace: true },
    );
  };
  const viewCount = (v: SavedFleetView): number | null => {
    if (!countsKnown) return null;
    if (v.id === 'builtin:all') return active;
    if (v.id === 'builtin:kiosks') return devices.filter((d) => d.wipedAt == null && kind(d) === 'kiosk').length;
    if (v.id === 'builtin:attention') return counts.attention;
    if (v.id === 'builtin:offline') return counts.offline;
    if (v.id === 'builtin:lowBattery') {
      let n = 0;
      for (const d of devices) {
        if (d.wipedAt != null) continue;
        const lvl = batteryLevels.get(d.id);
        if (lvl !== undefined && lvl < LOW_BATTERY_THRESHOLD) n += 1;
      }
      return n;
    }
    return null;
  };

  // The filters behind the Filter button: how many are on, and clearing just them.
  const filterCount = [type !== 'all', configFilter !== 'all', android !== 'all', dupOnly].filter(Boolean).length;
  // The Sort picker offers each core sort in its usual direction. A column header can also reverse one, or sort by an
  // extension column: the picker then names that too, as its current choice.
  const sortPicked = isCoreSort(sort.key) && sort.dir === SORT_DEFAULT_DIR[sort.key];
  const sortName = isCoreSort(sort.key)
    ? intl.formatMessage(messages.reversed, { sort: SORT_LABEL[sort.key] })
    : (extensionColumns.headerText(sort.key) ?? intl.formatMessage(messages.otherColumn));
  // The Filter button counts a sort other than the default as one more choice on, so the way back is findable.
  const menuCount = filterCount + (isDefaultSort ? 0 : 1);
  const menuLabel = [
    filterCount ? intl.formatMessage(messages.filtersOn, { count: filterCount }) : null,
    isDefaultSort ? null : intl.formatMessage(messages.sortedBy, { sort: sortPicked ? SORT_LABEL[sort.key as SortKey] : sortName }),
  ].filter(Boolean);
  const clearMenuFilters = () => {
    setType('all');
    setConfigFilter('all');
    setAndroid('all');
    setDupOnly(false);
  };

  const pickIssue = (k: IssueKind) => {
    if (issue === k) {
      setIssue(null);
      return;
    }
    setStatus('attention');
    setIssue(k);
  };

  const bulkBar = canSelect ? (
    <BulkSelectionBar
      open={selectionActive}
      count={selectedIds.length}
      total={filtered.length}
      onSelectAll={() => setSelected(new Set(filtered.map((d) => d.id)))}
      onClear={clearSel}
      hint="Shift-click for a range"
    >
      <BulkActions actions={bulkActions} rows={selectedRows} helpers={helpers} />
    </BulkSelectionBar>
  ) : null;

  const pager =
    sorted.length > 0 ? (
      <Pagination
        variant={view === 'table' ? 'inset' : 'plain'}
        noun="devices"
        page={current}
        pageSize={pageSize}
        total={sorted.length}
        onPageChange={setPage}
        pageSizeOptions={view === 'table' ? TABLE_PAGE_SIZES : undefined}
        onPageSizeChange={
          view === 'table'
            ? (s) => saveLook({ pageSize: s })
            : undefined
        }
        suffix={view === 'cards' && isCoreSort(sort.key) ? `· ${SORT_LABEL[sort.key].toLowerCase()}` : undefined}
      />
    ) : null;

  const empty =
    devices.length === 0 ? (
      <EmptyState
        icon={<IconDevices />}
        title={serverQuery ? 'No devices match this search' : 'No devices yet'}
        action={
          serverQuery ? (
            <Button onClick={clearFilters}>Clear search</Button>
          ) : canEdit ? (
            <ButtonLink to={paths.enroll} variant="primary" size="lg" icon={<IconPlus />}>
              Enroll device
            </ButtonLink>
          ) : undefined
        }
      >
        {serverQuery ? undefined : 'Enroll one to see it, and manage it, here.'}
      </EmptyState>
    ) : (
      <EmptyState
        icon={<IconDevices />}
        title="No devices match these filters"
        action={filtersActive ? <Button onClick={clearFilters}>Clear filters</Button> : undefined}
      >
        {status === 'attention' && check === 'failed'
          ? 'The configuration sync state could not be loaded, so devices that need attention can’t be found.'
          : status === 'attention' && check === 'pending'
            ? 'Still checking which devices need attention'
            : status === 'all' && baseFiltered.some((d) => presence(d) === 'wiped')
              ? 'Wiped devices show under Wiped.'
              : undefined}
      </EmptyState>
    );

  const selection: TableProps<DeviceView>['selection'] = canSelect
    ? {
        selected,
        onToggle: (_k, d, how) => pick(d, how?.shiftKey),
        onToggleAll: (select) =>
          setSelected((prev) => {
            const next = new Set(prev);
            for (const d of pageRows) {
              if (select) next.add(d.id);
              else next.delete(d.id);
            }
            return next;
          }),
        rowLabel: (d) => `Select ${d.number}`,
        allLabel: 'Select all on this page',
      }
    : undefined;

  // Needs attention: under the toolbar, at the top of the list, so the toolbar stays put when the first load lands.
  const issueEntries = ISSUE_ORDER.filter((k) => (issues[k] ?? 0) > 0);
  const found = counts.attention > 0 && attentionText !== null;
  const lateText = () => {
    if (waiting || (check === 'partial' && asking)) return messages.checking;
    if (check === 'failed') return messages.checkFailed;
    return check === 'partial' ? messages.notAllChecked : messages.noneNeedAttention;
  };
  // One line, about the check: kept from a late landing, where it says what was found; when devices went unchecked; and
  // while Online lists devices that aren't known to be healthy yet.
  const line = active > 0 && ((late && held) || (gap && !found) || (waiting && status === 'online'));
  const strip = !settled ? null : line ? (
      <Notice
        className="v2-devices-attn"
        tone={found || check === 'failed' ? 'warn' : 'idle'}
        aria-label="Needs attention"
        icon={found || check === 'failed' ? <IconWarning /> : <IconDevices />}
      >
        <div className="v2-notice__row">
          {/* Read out as it changes; not a second role=status beside the selection's count. */}
          <span className="v2-devices-attn__title" aria-live="polite">
            {found ? needAttention(attentionText) : intl.formatMessage(lateText())}
          </span>
          {found ? (
            <Button size="sm" onClick={() => setStatus('attention')}>
              {intl.formatMessage(messages.show)}
            </Button>
          ) : null}
        </div>
      </Notice>
    ) : found ? (
      <Notice
        className="v2-devices-attn"
        aria-label="Needs attention"
        icon={<IconWarning />}
        action={
          (issues.agentTooOld ?? 0) > 0 ? (
            <ButtonLink to={`${paths.settings}#agent-rollout`} size="sm">
              Roll out an agent update
            </ButtonLink>
          ) : undefined
        }
      >
        <div className="v2-notice__row">
          <span className="v2-devices-attn__title">{needAttention(attentionText)}</span>
          {issueEntries.length > 0 ? (
            <span className="v2-devices-attn__chips">
              {issueEntries.map((k) => (
                <Chip key={k} tone={ISSUE_CHIP[k].tone} pressed={issue === k} onClick={() => pickIssue(k)}>
                  {ISSUE_CHIP[k].text(issues[k] ?? 0)}
                </Chip>
              ))}
            </span>
          ) : null}
        </div>
      </Notice>
    ) : null;

  let body: ReactNode;
  if (!settled && !(error && devices.length === 0)) {
    body = (
      <Card padding="none" clip aria-busy="true">
        <SkeletonRows count={view === 'table' ? Math.min(pageSize, 10) : 6} label="Loading devices" />
      </Card>
    );
  } else if (error && devices.length === 0) {
    body = null;
  } else if (view === 'table') {
    body = (
      <Card as="section" padding="none" clip aria-label="Device list" aria-busy={loading || undefined}>
        {strip}
        {bulkBar}
        {pageRows.length === 0 ? (
          <div className="v2-devices-empty">{empty}</div>
        ) : (
          <Table<DeviceView>
            aria-label="Devices"
            columns={columns}
            rows={pageRows}
            rowKey={(d) => d.id}
            minWidth={860}
            selection={selection}
            sort={{ key: sort.key, dir: sort.dir, onSort }}
            activeRowKey={inspectedId ?? focusedId}
            onRowClick={activate}
          />
        )}
        {pager}
        {pageRows.length > 0 ? (
          <div className="v2-devices-kbdbar" aria-hidden="true">
            <span className="v2-devices-kbdbar__item">
              <kbd className="v2-kbd">J</kbd>
              <kbd className="v2-kbd">K</kbd>
              move
            </span>
            <span className="v2-devices-kbdbar__item">
              <kbd className="v2-kbd">↵</kbd>
              inspect
            </span>
            {canSelect ? (
              <span className="v2-devices-kbdbar__item">
                <kbd className="v2-kbd">X</kbd>
                select
              </span>
            ) : null}
            <span className="v2-devices-kbdbar__item">
              <kbd className="v2-kbd">/</kbd>
              search
            </span>
          </div>
        ) : null}
      </Card>
    );
  } else {
    body = (
      <>
        {strip}
        {bulkBar}
        {pageRows.length === 0 ? (
          <Card>{empty}</Card>
        ) : (
          <ul className="v2-devices-cards" aria-label="Devices" aria-busy={loading || undefined}>
            {pageRows.map((d) => {
              const on = selected.has(d.id);
              const activeCard = (inspectedId ?? focusedId) === d.id;
              return (
                <li
                  key={d.id}
                  data-active-row={activeCard ? 'true' : undefined}
                  className={cx('v2-devices-card', on && 'is-selected', activeCard && 'is-active')}
                  onMouseDown={canSelect ? noShiftSelect : undefined}
                  onClick={(e) => {
                    if (isRowClick(e)) activate(d, e);
                  }}
                >
                  <div className="v2-devices-card__top">
                    {identity(d, 'card')}
                    {canSelect ? (
                      <Checkbox
                        className="v2-devices-card__check"
                        aria-label={`Select ${d.number}`}
                        checked={on}
                        onChange={(e) => pick(d, shiftOf(e.nativeEvent))}
                        onKeyDown={(e) => shiftSpace(e, () => pick(d, true))}
                        onKeyUp={(e) => shiftSpace(e)}
                      />
                    ) : null}
                    <PresenceStatus layout="inline" {...statusOf(d)} />
                    {hasRowActions ? rowActions(d, 'sm') : null}
                  </div>
                  <div className="v2-devices-card__config">{configCell(d, 'row')}</div>
                  <dl className="v2-devices-card__facts">
                    <div>
                      <dt>Android</dt>
                      <dd className="v2-num">{orDash(d.androidVersion)}</dd>
                    </div>
                    <div>
                      <dt>Last seen</dt>
                      <dd>
                        <RelativeTime value={d.lastUpdate} />
                      </dd>
                    </div>
                  </dl>
                </li>
              );
            })}
          </ul>
        )}
        {pager}
      </>
    );
  }

  const shown = useStickyValue(dialog);
  // Counts openings (a dialog after none): each opening's dialog is a fresh one. State updated while rendering, from
  // `dialog`: React renders again at once.
  const [opening, setOpening] = useState(0);
  const [wasOpen, setWasOpen] = useState(false);
  if (!!dialog !== wasOpen) {
    setWasOpen(!!dialog);
    if (dialog) setOpening((n) => n + 1);
  }

  return (
    <>
      <PageHeader
        title="Devices"
        subtitle={subtitle}
        actions={
          canEdit ? (
            <ButtonLink to={paths.enroll} variant="primary" size="lg" icon={<IconPlus />}>
              Enroll device
            </ButtonLink>
          ) : undefined
        }
      />

      {error ? <ErrorState thing="devices" detail={error === LOAD_DEVICES_FAILED ? undefined : error} onRetry={() => void refreshList()} /> : null}

      {total > devices.length && !loading ? (
        <Callout tone="info">
          Showing the first {devices.length} of {total} devices. Search to find the others.
        </Callout>
      ) : null}

      {/* Saved Fleet Views / Smart Segments (#5) */}
      {!noDevices ? (
        <div className="v2-viewsbar" role="region" aria-label="Fleet views">
          <div className="v2-viewsbar__list">
            {fleetViews.map((v) => {
              const isOn = activeViewId === v.id;
              const n = viewCount(v);
              return (
                <span key={v.id} className={cx('v2-viewpill', isOn && 'is-active')}>
                  <button
                    type="button"
                    className="v2-viewpill__btn"
                    aria-pressed={isOn}
                    onClick={() => applyFleetView(v)}
                  >
                    <span>{v.name}</span>
                    {n !== null ? <span className="v2-viewpill__count v2-num">{n}</span> : null}
                  </button>
                  {!v.builtin ? (
                    <button
                      type="button"
                      className="v2-viewpill__del"
                      aria-label={`Remove view ${v.name}`}
                      onClick={() => removeView(v.id)}
                    >
                      <IconClose size={11} />
                    </button>
                  ) : null}
                </span>
              );
            })}
          </div>
          {filtersActive && activeViewId === null ? (
            <Popover
              label="Save current view"
              align="end"
              open={savePopoverOpen}
              onOpenChange={setSavePopoverOpen}
              trigger={
                <Button size="sm" variant="ghost" icon={<IconPlus size={13} />}>
                  Save view
                </Button>
              }
            >
              <form
                className="v2-saveview-form"
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!saveViewName.trim()) return;
                  saveView(saveViewName, currentViewFilter);
                  setSaveViewName('');
                  setSavePopoverOpen(false);
                }}
              >
                <Field label="View name">
                  <Input
                    size="sm"
                    value={saveViewName}
                    onChange={(e) => setSaveViewName(e.target.value)}
                    placeholder="e.g. Warehouse Android 14"
                    autoFocus
                  />
                </Field>
                <Button size="sm" variant="primary" type="submit" disabled={!saveViewName.trim()}>
                  Save segment
                </Button>
              </form>
            </Popover>
          ) : null}
        </div>
      ) : null}

      <div className="v2-devices-toolbar">
        <div ref={searchWrapRef} className="v2-devices-search">
          <SearchInput
            aria-label="Search devices"
            placeholder="Name, number, IMEI or configuration"
            value={q}
            onChange={setQ}
          />
        </div>
        {noDevices ? null : (
          <Segmented<StatusFilter>
            aria-label="Status"
            value={status}
            onChange={(v) => {
              setStatus(v);
              setIssue(null);
            }}
            options={[
              statusOption('all', 'All', active),
              statusOption('online', 'Online', counts.online, true),
              statusOption('attention', 'Needs attention', counts.attention, true),
              statusOption('offline', 'Offline', counts.offline),
              // Only once there is one (or a link asks for it), like Duplicates.
              ...(counts.wiped > 0 || status === 'wiped' ? [statusOption('wiped', 'Wiped', counts.wiped)] : []),
            ]}
          />
        )}
        <Popover
          label="Filters"
          align="start"
          trigger={
            <Button icon={<IconFilter />} aria-label={['Filter', ...menuLabel].join(', ')}>
              Filter
              {menuCount ? <span className="v2-devices-filtercount">{menuCount}</span> : null}
            </Button>
          }
        >
          <div className="v2-devices-filters">
            <Field label="Type">
              <Select value={type} onChange={(e) => setType(e.target.value as 'all' | DeviceKind)}>
                <option value="all">All types</option>
                {typeOptions.map((k) => (
                  <option key={k} value={k}>
                    {DEVICE_KIND_LABEL[k]}
                  </option>
                ))}
              </Select>
            </Field>
            <Field label="Configuration">
              <Select value={configFilter} onChange={(e) => setConfigFilter(e.target.value)}>
                <option value="all">All configurations</option>
                {configOptions.list.map(([id, name]) => (
                  <option key={id} value={id}>
                    {name}
                  </option>
                ))}
                {configOptions.unassigned ? <option value="none">Unassigned</option> : null}
              </Select>
            </Field>
            <Field label="Android">
              <Select value={android} onChange={(e) => setAndroid(e.target.value)}>
                <option value="all">All versions</option>
                {androidOptions.map((a) => (
                  <option key={a} value={a}>
                    {a}
                  </option>
                ))}
              </Select>
            </Field>
            <Field label="Sort">
              <Select
                value={sortPicked ? sort.key : CURRENT_SORT}
                onChange={(e) => {
                  const k = e.target.value;
                  if (isCoreSort(k)) setSort({ key: k, dir: SORT_DEFAULT_DIR[k] });
                }}
              >
                {(Object.keys(SORT_LABEL) as SortKey[]).map((k) => (
                  <option key={k} value={k}>
                    {SORT_LABEL[k]}
                  </option>
                ))}
                {sortPicked ? null : <option value={CURRENT_SORT}>{sortName}</option>}
              </Select>
            </Field>
            {dupTotal > 0 ? (
              <Checkbox
                label={
                  <span className="v2-devices-filters__dup">
                    <span>
                      Only duplicates <span className="v2-num v2-secondary">{dupTotal}</span>
                    </span>
                    <span className="v2-devices-filters__help">
                      Devices that share a hardware ID with another row: likely one device enrolled more than once.
                    </span>
                  </span>
                }
                checked={dupOnly}
                onChange={() => setDupOnly((v) => !v)}
              />
            ) : null}
            {filterCount ? (
              <Button variant="ghost" size="sm" className="v2-devices-filters__clear" onClick={clearMenuFilters}>
                Clear filters
              </Button>
            ) : null}
          </div>
        </Popover>
        <span className="v2-devices-toolbar__spacer" />
        {!narrow && !noDevices ? (
          <Segmented<View>
            aria-label="View"
            value={view}
            onChange={setView}
            options={[
              { value: 'table', label: 'Table', icon: <IconTable /> },
              { value: 'cards', label: 'Cards', icon: <IconCards /> },
            ]}
          />
        ) : null}
      </div>

      {body}

      {/* The dialogs stay mounted while they close (their exit motion), showing the last subject; a new opening is a
          fresh dialog (its key), so nothing typed in an earlier one carries over. */}
      {shown?.kind === 'action' ? (
        <ActionDialog
          key={opening}
          open={dialog?.kind === 'action'}
          template={shown.template}
          device={shown.device}
          busy={actionBusy}
          onCancel={() => setDialog(null)}
          onSend={(values) => {
            if (dialog?.kind === 'action') void runConfirmedAction(dialog.device, dialog.template, values);
          }}
        />
      ) : null}
      {shown?.kind === 'run' ? (
        <RunActionModal
          key={opening}
          open={dialog?.kind === 'run'}
          deviceIds={shown.ids}
          devices={shown.devices}
          onClose={() => setDialog(null)}
          onDone={clearSel}
        />
      ) : null}
      {shown?.kind === 'move' ? (
        <ChangeConfigurationModal
          key={opening}
          open={dialog?.kind === 'move'}
          ids={shown.ids}
          label={shown.label}
          configurations={allConfigs ?? []}
          configurationsError={allConfigsError}
          onClose={() => setDialog(null)}
          onDone={async () => {
            if (shown.fromSelection) clearSel();
            await refreshList();
          }}
        />
      ) : null}
      {shown?.kind === 'delete' ? (
        <DeleteDevicesModal
          key={opening}
          open={dialog?.kind === 'delete'}
          ids={shown.ids}
          label={shown.label}
          onClose={() => setDialog(null)}
          onDone={async (remaining = []) => {
            // The devices deleted leave the selection; any not deleted stay selected, to delete again.
            const keep = new Set(remaining);
            setSelected((prev) => {
              const next = shown.fromSelection ? new Set<number>() : new Set(prev);
              for (const id of shown.ids) {
                if (keep.has(id)) next.add(id);
                else next.delete(id);
              }
              return next;
            });
            await refreshList();
          }}
        />
      ) : null}

      <DeviceInspectorDrawer
        device={inspectedDevice}
        configurations={allConfigs ?? []}
        configName={inspectedDevice ? configName(inspectedDevice) : undefined}
        presence={inspectedDevice ? presence(inspectedDevice) : undefined}
        syncReason={
          inspectedDevice
            ? (() => {
                const k = issueKind(syncOf(inspectedDevice));
                return presence(inspectedDevice) === 'attention' && k ? ISSUE_REASON[k] : undefined;
              })()
            : undefined
        }
        canEdit={canEdit}
        position={
          inspectedIndex >= 0
            ? {
                index: inspectedIndex,
                total: pageRows.length,
                onPrev: () => {
                  const prev = pageRows[Math.max(0, inspectedIndex - 1)];
                  if (prev) {
                    setFocusedId(prev.id);
                    setInspectedId(prev.id);
                  }
                },
                onNext: () => {
                  const next = pageRows[Math.min(pageRows.length - 1, inspectedIndex + 1)];
                  if (next) {
                    setFocusedId(next.id);
                    setInspectedId(next.id);
                  }
                },
              }
            : undefined
        }
        onClose={() => setInspectedId(null)}
        onMutated={refreshList}
      />
    </>
  );
}
