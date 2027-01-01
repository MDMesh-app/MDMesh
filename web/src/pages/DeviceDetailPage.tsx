import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import {
  getDeviceByNumber,
  searchDevices,
  updateDeviceDescription,
  type ConfigurationLookup,
  type DeviceView,
} from '../api/devices';
import { getTelemetry, type TelemetrySnapshot } from '../api/telemetry';
import { getConfigStatus, summarizeStatus, type ConfigStatus } from '../api/configSync';
import {
  cancelCommand,
  commandErrorText,
  forceSync,
  retryConfigApply,
  getDeviceState,
  capabilityWaitText,
  listCommandHistory,
  queueCommand,
  requiresActionDialog,
  syncConfigApps,
  type CommandHistoryItem,
  type CommandTemplateExt,
  type DeviceState,
  type QueueCommandRequest,
} from '../api/commands';
import { getEvents, type DeviceEvent } from '../api/events';
import { listLocations, type LocationFix } from '../api/deviceLocations';
import { getConfiguration, getConfigurationApps, type ConfigApp, type Configuration } from '../api/configurations';
import { listApplications, type Application } from '../api/applications';
import { ApiError, isUnreachable } from '../api/client';
import { fmtCoords, fmtDateTime } from '../ui/format';
import { cx } from '../ui/cx';
import { paths } from '../routes';
import {
  Breadcrumb,
  Button,
  Callout,
  Card,
  DEVICE_KIND_LABEL,
  DeviceTile,
  Skeleton,
  SkeletonFacts,
  Tooltip,
  IconLock,
  IconPencil,
  IconCheck,
  IconSync,
  ButtonLink,
  EmptyState,
  ErrorState,
  IconButton,
  Input,
  LinkButton,
  LiveChannelBadge,
  StatusText,
  deriveDeviceKind,
  kindInputFromTelemetry,
  useStickyValue,
  useToast,
  type KeyValueItem,
} from '../ui';
import {
  ActionDialog,
  ConfigPanel,
  RemoteActions,
  RESEND_TEMPLATE_KEY,
  RESENDABLE_TYPES,
  TEMPLATE,
  type KioskReturnOffer,
} from './DeviceDetailControl';
import { DeviceKioskBackground } from './configurations/KioskBackground';
import { ActivityTab, LocationTab, TelemetryTab } from './DeviceDetailTabs';
import { AppsTab, useAppScan } from './DeviceDetailApps';
import { ConfiguredKioskDialog, DeviceKioskDialog } from './DeviceKioskDialog';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { withCoreParts } from '../ext/core/device';
import { usePermission } from '../ext/permissions';
import { commandRequest, type DeviceCommand } from '../ext/types';
import { DeviceRailGroups } from '../ext/hosts/DeviceRail';
import { DeviceTabs, DeviceTabsLoading, useDeviceTabs } from '../ext/hosts/DeviceTabs';
import { DeviceProvider } from '../ext/useDevice';
import {
  configuredKiosk,
  configuredKioskState,
  kioskWaitsForSetup,
  setupWaitMessages,
} from '../data/kiosk';
import { commandName } from '../data/deviceActivity';
import {
  ISSUE_REASON,
  effectiveQuietWindow,
  formatQuietOpeningTime,
  isCurrentlyQuiet,
  isInOpeningGrace,
  issueKind,
  presenceOf,
  scheduleDelayFor,
} from '../data/fleetHealth';
import { notConnected } from '../data/presence';
import { useNow } from '../data/useNow';
import { SYNC_STAGES, useSyncProgress } from '../data/useSyncNow';
import {
  DASH,
  cleanFixes,
  cleanLocation,
  fmtAge,
  isoTime,
  fmtStorage,
  locationSince,
  makeModel,
  networkLabel,
  powerLabel,
  providerLabel,
  teleNum,
  teleObj,
  teleStr,
  validTime,
} from './deviceDetailFormat';
import './DeviceDetailPage.css';
import { apiErrorText, asSentence } from '../api/errorText';

const POLL_MS = 5000;

const schedulePresenceMessages = defineMessages<{
  waitingCheckIn: NoMessageValues;
  opensAt: { time: string };
}>({
  waitingCheckIn: { id: 'device.presence.waitingCheckIn', defaultMessage: 'Waiting for check-in' },
  opensAt: { id: 'device.presence.opensAt', defaultMessage: 'Opens around {time}' },
});

/* ===============================================================================================================
   Name (description) editing, in the rail header
   =============================================================================================================== */

function DeviceName({
  device,
  canRename,
  onSaved,
}: {
  device: DeviceView;
  /** The role holds edit_device_desc; without it the name shows without its pencil. */
  canRename: boolean;
  onSaved: (description: string) => void;
}) {
  const toast = useToast();
  const inputId = useId();
  const [editing, setEditing] = useState(false);
  const [value, setValue] = useState(device.description ?? '');
  const [saving, setSaving] = useState(false);
  const pencilRef = useRef<HTMLButtonElement>(null);
  const wasEditing = useRef(false);

  useEffect(() => {
    if (!editing) setValue(device.description ?? '');
  }, [device.description, editing]);

  // Focus goes back to the pencil when the editor closes.
  useEffect(() => {
    if (wasEditing.current && !editing) pencilRef.current?.focus();
    wasEditing.current = editing;
  }, [editing]);

  const cancel = () => {
    setValue(device.description ?? '');
    setEditing(false);
  };

  async function save() {
    const next = value.trim();
    if (next === (device.description ?? '')) {
      setEditing(false);
      return;
    }
    setSaving(true);
    try {
      await updateDeviceDescription(device.id, next);
      onSaved(next);
      setEditing(false);
      toast.push('ok', 'Name saved', next || 'Name cleared.');
    } catch (e) {
      toast.push('err', 'Rename failed', apiErrorText(e));
    } finally {
      setSaving(false);
    }
  }

  if (editing) {
    return (
      <form
        className="v2-device-rename"
        onSubmit={(e) => {
          e.preventDefault();
          void save();
        }}
      >
        <label htmlFor={inputId} className="v2-visually-hidden">
          Device name
        </label>
        <Input
          id={inputId}
          autoFocus
          value={value}
          maxLength={200}
          placeholder="Device name"
          disabled={saving}
          className="v2-device-rename__input"
          onChange={(e) => setValue(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              e.preventDefault();
              cancel();
            }
          }}
        />
        <div className="v2-device-rename__actions">
          <Button type="submit" variant="primary" size="md" pending={saving} pendingLabel="Saving">
            Save
          </Button>
          <Button size="md" disabled={saving} onClick={cancel}>
            Cancel
          </Button>
        </div>
      </form>
    );
  }

  const named = !!device.description;
  return (
    <div className="v2-device-name">
      <h1 className="v2-device-name__h">{named ? device.description : device.number}</h1>
      {canRename ? (
        <Tooltip content={named ? 'Rename this device' : 'Add a name'}>
          <IconButton
            ref={pencilRef}
            size="xs"
            className="v2-device-name__edit"
            label={named ? 'Rename device' : 'Add a name'}
            onClick={() => setEditing(true)}
          >
            <IconPencil size={14} />
          </IconButton>
        </Tooltip>
      ) : null}
    </div>
  );
}

/* ===============================================================================================================
   Page
   =============================================================================================================== */

const retryMessages = defineMessages({
  notSent: { id: 'device.retryApply.notSent', defaultMessage: 'Not sent' },
  buildFailed: {
    id: 'device.retryApply.buildFailed',
    defaultMessage: 'The configuration can’t be built. See the server log.',
    description: 'Retry apply: the server could not build the configuration, a server plugin failing on it for example',
  },
  appPermissionsUnsupported: {
    id: 'device.retryApply.appPermissionsUnsupported',
    defaultMessage: 'The device applied all but the app permission rules, which its agent can’t apply. Sending it again changes nothing.',
  },
  sectionsUnsupported: {
    id: 'device.retryApply.sectionsUnsupported',
    defaultMessage: 'The device applied all it supports, except sections its agent can’t apply. Sending it again changes nothing.',
  },
});

const configAppsMessages = defineMessages<{
  someNotQueued: NoMessageValues;
  notQueued: { failed: number };
  queuedQuiet: { time: string };
  queuedGrace: NoMessageValues;
}>({
  someNotQueued: { id: 'device.configApps.someNotQueued', defaultMessage: 'Some configuration apps weren’t queued' },
  notQueued: {
    id: 'device.configApps.notQueued',
    defaultMessage:
      '{failed, plural, one {# app wasn’t queued} other {# apps weren’t queued}}: the device’s Activity tab or the server log says why.',
    description: 'Install configuration apps: apps that got no install command (no SHA-256, or a server error)',
  },
  queuedQuiet: {
    id: 'device.configApps.queuedQuiet',
    defaultMessage:
      'Outside connectivity schedule: app installs wait until the window opens around {time} (quiet-hours safety check-ins skip app installs).',
  },
  queuedGrace: {
    id: 'device.configApps.queuedGrace',
    defaultMessage:
      'Waiting for check-in: the connectivity window just opened and app installs will start once the device connects.',
  },
});

const commandCancelMessages = defineMessages<{ cancelled: { name: string }; cancelFailed: NoMessageValues }>({
  cancelled: { id: 'device.commands.cancelled', defaultMessage: '{name} cancelled' },
  cancelFailed: { id: 'device.commands.cancelFailed', defaultMessage: 'Couldn’t cancel command' },
});

/**
 * Device detail, left-rail layout with a tabbed panel. Classic: pages/DeviceDetailPage.tsx. The
 * page loads and polls the device; its tabs and rail groups are the registry's `device.tab` and `device.railGroup`
 * contributions, core's (ext/core/device.tsx) and extensions' alike, which read it through `useDevice()`.
 */
export function DeviceDetailPage() {
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const location = useLocation();
  const toast = useToast();
  const intl = useIntl();
  const now = useNow(30_000);
  const tabsId = useId();
  // What the role may change (ext/core/access.ts); the reads stay for everyone.
  const canEdit = usePermission(CORE_ACTION_ACCESS.editDevices);
  const canRename = usePermission(CORE_ACTION_ACCESS.renameDevice);

  const [device, setDevice] = useState<DeviceView | null>(null);
  const [configs, setConfigs] = useState<Record<string, ConfigurationLookup>>({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [tele, setTele] = useState<TelemetrySnapshot | null>(null);
  const [teleLoaded, setTeleLoaded] = useState(false);
  const [ds, setDs] = useState<DeviceState | null>(null);
  const [dsLoaded, setDsLoaded] = useState(false);
  const [cfgStatus, setCfgStatus] = useState<ConfigStatus | null>(null);
  const [cfgLoaded, setCfgLoaded] = useState(false);
  // Until the first polling round has settled (answered or failed), "none" can't be told from "not loaded yet": the
  // status, location, PIN and power facts show placeholders rather than a "none" answer that flips a moment later.
  const [firstRound, setFirstRound] = useState(true);
  const [history, setHistory] = useState<CommandHistoryItem[]>([]);
  const [historyLoaded, setHistoryLoaded] = useState(false);
  const [events, setEvents] = useState<DeviceEvent[]>([]);
  const [eventsLoaded, setEventsLoaded] = useState(false);
  const [fixes, setFixes] = useState<LocationFix[] | null>(null);
  const [fixesError, setFixesError] = useState<string | null>(null);
  const [fixesLoading, setFixesLoading] = useState(false);
  // The Location tab's time range, in hours (0: All). The rail shows the newest fix any load found, so a range with
  // no fix in it doesn't blank the device's location there.
  const [fixesRange, setFixesRange] = useState(0);
  const [latestFix, setLatestFix] = useState<LocationFix | null>(null);
  const [configuration, setConfiguration] = useState<Configuration | null>(null);
  const [configurationError, setConfigurationError] = useState<string | null>(null);
  // The configuration's assigned apps, loaded when its kiosk mode is on (the configured kiosk is built from them).
  const [cfgApps, setCfgApps] = useState<ConfigApp[] | null>(null);
  const [cfgAppsError, setCfgAppsError] = useState<string | null>(null);
  const [cfgAppsAttempt, setCfgAppsAttempt] = useState(0);
  const [library, setLibrary] = useState<Application[] | null>(null);

  const deviceTabs = useDeviceTabs();
  const [busy, setBusy] = useState(false);
  const [dialog, setDialog] = useState<CommandTemplateExt | null>(null);
  const [kioskOpen, setKioskOpen] = useState(false);
  const [returnOpen, setReturnOpen] = useState(false);
  // Each opening of a dialog gets a fresh one (its own inputs); a closed one stays mounted until the next, so it can
  // animate out. The sticky values keep its content while it does.
  const [dialogSeq, setDialogSeq] = useState(0);
  // The custom kiosk dialog loads the library and the theme when it mounts: it mounts on its own openings only.
  const [kioskSeq, setKioskSeq] = useState(0);
  const shownDialog = useStickyValue(dialog);
  const [powerRequested, setPowerRequested] = useState<string | null>(null);
  const [locationRequested, setLocationRequested] = useState<string | null>(null);

  /* ---- device lookup ---- */
  // The route param is the device number (every link in the console uses it) or, from old links, the database id.
  // An exact number match always wins; the id is tried only when no device has that number, and a substring match
  // is never taken (a device numbered "12" must not open the one whose id is 12, or "WH-12" for "12").
  // An old link moves to the number route with its query and hash kept. They are read through a ref, so opening a
  // tab (`?tab=`) does not load the device again.
  const queryRef = useRef('');
  useEffect(() => {
    queryRef.current = location.search + location.hash;
  }, [location.search, location.hash]);
  const loadSeq = useRef(0);
  const load = useCallback(async () => {
    const seq = ++loadSeq.current;
    const current = () => seq === loadSeq.current;
    let redirected = false;
    /** Found by database id (an old link), not by number. */
    let byId = false;
    setLoading(true);
    setError(null);
    setDevice(null);
    try {
      // The exact lookup decides; the narrow search supplies the configuration names and the list's richer row.
      const [lookupResult, res] = await Promise.all([
        getDeviceByNumber(id).then(
          (d) => ({ ok: true as const, d }),
          (e: unknown) => ({ ok: false as const, e }),
        ),
        searchDevices({ value: id, pageSize: 100 }),
      ]);
      if (!lookupResult.ok && isUnreachable(lookupResult.e)) throw lookupResult.e;
      const exact = lookupResult.ok ? lookupResult.d : null;
      const row = (res.devices?.items ?? []).find((d) => d.number === id);
      let found: DeviceView | null = row && (!exact || exact.id === row.id) ? row : exact ?? row ?? null;
      let lookup = res.configurations ?? {};
      // The lookup failed and the search has no exact row: whether a device has this number is unknown, so the id
      // is never tried (it could open, and act on, a different device).
      if (!found && !lookupResult.ok) throw lookupResult.e;
      if (!found && /^[1-9]\d{0,9}$/.test(id)) {
        const all = await searchDevices({ pageSize: 1000 });
        const items = all.devices?.items ?? [];
        found = items.find((d) => d.number === id) ?? null;
        if (!found) {
          found = items.find((d) => d.id === Number(id)) ?? null;
          byId = found != null;
        }
        lookup = { ...lookup, ...(all.configurations ?? {}) };
      }
      if (!current()) return;
      if (found && byId) {
        // An old id-style link: show the device under its number, so the URL names what is open (and a bookmark
        // made now keeps working). Stay on the spinner until the number route loads.
        redirected = true;
        navigate(paths.device(found.number) + queryRef.current, { replace: true });
        return;
      }
      setConfigs(lookup);
      setDevice(found);
      if (!found) setError('Device not found.');
    } catch (err) {
      if (!current()) return;
      setDevice(null);
      if (isUnreachable(err)) setError(apiErrorText(err));
      else setError('Failed to load device.');
    } finally {
      if (current() && !redirected) setLoading(false);
    }
  }, [id, navigate]);

  useEffect(() => {
    void load();
  }, [load]);

  const number = device?.number;

  const fixesSeq = useRef(0);
  // A different device: forget the previous one's data (and drop its answers still in flight). In the commit that shows
  // the device: a plain effect can run after a first click on it, and would close the dialog that click opened.
  useLayoutEffect(() => {
    fixesSeq.current++;
    setTele(null);
    setTeleLoaded(false);
    setDs(null);
    setDsLoaded(false);
    setCfgStatus(null);
    setCfgLoaded(false);
    setFirstRound(true);
    setHistory([]);
    setHistoryLoaded(false);
    setEvents([]);
    setEventsLoaded(false);
    setFixes(null);
    setFixesError(null);
    setFixesLoading(false);
    setFixesRange(0);
    setLatestFix(null);
    setPowerRequested(null);
    setLocationRequested(null);
    setDialog(null);
    setKioskOpen(false);
    setReturnOpen(false);
  }, [number]);

  /* ---- polling: state, telemetry, config status, command history, events ----
     Self-scheduling and never overlapping; every answer is dropped once the page shows another device. A refresh
     (after an action) runs the next round now, or right after the one in flight. Paused while the tab is hidden. */
  const kickRef = useRef<() => void>(() => undefined);
  useEffect(() => {
    if (!number) return;
    let on = true;
    let running = false;
    let again = false;
    let t: ReturnType<typeof setTimeout> | undefined;
    const run = async () => {
      running = true;
      clearTimeout(t);
      await Promise.all([
        getTelemetry(number)
          .then((v) => {
            if (!on) return;
            // A snapshot that isn't an object counts as none (nothing below may read fields off a string).
            setTele(v && typeof v === 'object' && !Array.isArray(v) ? v : null);
            setTeleLoaded(true);
          })
          .catch(() => undefined),
        getDeviceState(number)
          .then((v) => {
            if (!on) return;
            setDs(v);
            setDsLoaded(true);
          })
          .catch(() => undefined),
        getConfigStatus(number)
          .then((v) => {
            if (!on) return;
            setCfgStatus(v);
            setCfgLoaded(true);
          })
          .catch(() => undefined),
        listCommandHistory(number)
          .then((v) => {
            if (!on) return;
            setHistory(Array.isArray(v) ? v : []);
            setHistoryLoaded(true);
          })
          .catch(() => undefined),
        getEvents(number)
          .then((v) => {
            if (!on) return;
            setEvents(Array.isArray(v) ? v : []);
            setEventsLoaded(true);
          })
          .catch(() => undefined),
      ]);
      running = false;
      if (!on) return;
      setFirstRound(false);
      if (again) {
        again = false;
        void run();
      } else if (!document.hidden) {
        t = setTimeout(() => void run(), POLL_MS);
      }
    };
    const kick = () => {
      if (!on) return;
      if (running) again = true;
      else void run();
    };
    const onVisibility = () => {
      if (!document.hidden && !running) {
        clearTimeout(t);
        void run();
      }
    };
    kickRef.current = kick;
    document.addEventListener('visibilitychange', onVisibility);
    void run();
    return () => {
      on = false;
      clearTimeout(t);
      document.removeEventListener('visibilitychange', onVisibility);
      kickRef.current = () => undefined;
    };
  }, [number]);
  const refresh = useCallback(() => kickRef.current(), []);

  /* ---- location history: reloaded on every new state report, and on demand ---- */
  const loadFixes = useCallback(async () => {
    if (!number) return;
    const seq = ++fixesSeq.current;
    const current = () => seq === fixesSeq.current;
    setFixesLoading(true);
    setFixesError(null);
    try {
      const list = cleanFixes(await listLocations(number, locationSince(fixesRange, Date.now())));
      if (!current()) return;
      setFixes(list);
      // A range runs up to now, so a non-empty answer starts with the device's newest fix.
      if (list[0]) setLatestFix(list[0]);
    } catch (e) {
      if (current()) setFixesError(apiErrorText(e) || 'Failed to load locations');
    } finally {
      if (current()) setFixesLoading(false);
    }
  }, [number, fixesRange]);

  useEffect(() => {
    void loadFixes();
  }, [loadFixes]);
  // A new state report may bring new fixes. The first state answer is covered by the load above, which starts with
  // it, so only a later report loads them again: a newer one, or the first one from a device that had none.
  const seenReport = useRef<{ number?: string; at?: number | null }>({});
  const reportAt = ds?.updatedAt ?? null;
  useEffect(() => {
    if (!dsLoaded) return;
    const seen = seenReport.current;
    seenReport.current = { number, at: reportAt };
    if (seen.number === number && reportAt != null && seen.at !== reportAt) void loadFixes();
  }, [dsLoaded, reportAt, number, loadFixes]);

  // Another range: say it is loading rather than show the last range's fixes under the new one's name.
  const changeFixesRange = (hours: number) => {
    if (hours === fixesRange) return;
    setFixesRange(hours);
    setFixes(null);
  };

  /* ---- the configuration (location tracking mode) ---- */
  const configurationId = device?.configurationId;
  useEffect(() => {
    setConfiguration(null);
    setConfigurationError(null);
    if (configurationId == null) return;
    let active = true;
    let t: ReturnType<typeof setTimeout> | undefined;
    // Retried until it loads: the Do-not-track lock and the configured kiosk below depend on it.
    const fetchConfiguration = () =>
      getConfiguration(configurationId)
        .then((c) => {
          if (!active) return;
          setConfiguration(c);
          setConfigurationError(null);
        })
        .catch((e: unknown) => {
          if (!active) return;
          setConfigurationError(apiErrorText(e) || 'request failed');
          t = setTimeout(fetchConfiguration, 15_000);
        });
    void fetchConfiguration();
    return () => {
      active = false;
      clearTimeout(t);
    };
  }, [configurationId]);

  const kioskConfigured = configuration?.kioskMode === true;
  useEffect(() => {
    setCfgApps(null);
    setCfgAppsError(null);
    if (configurationId == null || !kioskConfigured) return;
    let active = true;
    getConfigurationApps(configurationId)
      .then((apps) => {
        if (active) setCfgApps(Array.isArray(apps) ? apps : []);
      })
      .catch((e: unknown) => {
        if (active) setCfgAppsError(apiErrorText(e) || 'request failed');
      });
    return () => {
      active = false;
    };
  }, [configurationId, kioskConfigured, cfgAppsAttempt]);

  // Same rule as useDoNotTrack: unset counts as Do not track; null while unknown.
  const doNotTrack: boolean | null =
    configurationId == null || !configuration
      ? null
      : ((configuration.requestUpdates as string | undefined) ?? 'DONOTTRACK') === 'DONOTTRACK';

  /* ---- the library: the kiosk app's name while kiosk runs, and the Apps tab's app names ---- */
  const dyn = teleObj(tele?.dynamic);
  const foreground = teleStr(dyn.foregroundApp);
  const kioskRunning = ds?.kioskActive === true;
  const waitsForSetup = kioskWaitsForSetup(dyn, ds?.kioskActive, cfgStatus?.lastCommand?.detail, ds?.agentVersion);
  const appsOpen = deviceTabs.active === 'apps';
  useEffect(() => {
    if (!((kioskRunning && foreground) || appsOpen) || library) return;
    let active = true;
    listApplications()
      .then((l) => {
        if (active) setLibrary(l);
      })
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, [kioskRunning, foreground, appsOpen, library]);

  // A requested connection mode stops being "pending" once the device reports it.
  useEffect(() => {
    if (powerRequested && ds?.powerMode === powerRequested) setPowerRequested(null);
  }, [ds?.powerMode, powerRequested]);

  /* ---- document title ---- */
  // A device still loading, or one that can't be shown, still names the page (2.4.2).
  const docName = device ? device.description || device.number : `Device ${id}`;
  useEffect(() => {
    const prev = document.title;
    document.title = `${docName} · MDMesh`;
    return () => {
      document.title = prev;
    };
  }, [docName]);

  /* ---- actions ---- */
  // Sync now walks what really happens: the request, the device's check-in, then the configuration it was sent.
  const sync = useSyncProgress(number, { updatedAt: ds?.updatedAt, config: cfgStatus }, refresh);
  const busyRef = useRef(false);
  async function syncNow() {
    if (busyRef.current || sync.spinning) return;
    // Commands wait while the request is out (it wakes the device for them too); the wait after it is Sync now's own.
    busyRef.current = true;
    setBusy(true);
    try {
      await sync.start();
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }

  /**
   * Retry apply: the server queues the configuration now (an automatic retry after a failure waits an hour) and wakes
   * the device. Says what happened when nothing was sent: already on its way, already applied, no live connection, or
   * a configuration the server can't build.
   */
  async function retryApply() {
    if (!number) return;
    setBusy(true);
    try {
      const { result, connected, powerMode, quietFrom, quietUntil } = await retryConfigApply(number);
      refresh();
      if (result === 'inSync') toast.push('ok', 'Already applied', 'The device has the current configuration.');
      else if (result === 'unsupported' || result === 'noConfiguration')
        toast.push('warn', 'Not sent', result === 'unsupported' ? 'The device’s agent is too old for configurations.' : 'The device has no configuration.');
      else if (result === 'appPermissionsUnsupported')
        toast.push('warn', intl.formatMessage(retryMessages.notSent), intl.formatMessage(retryMessages.appPermissionsUnsupported));
      else if (result === 'sectionsUnsupported')
        toast.push('warn', intl.formatMessage(retryMessages.notSent), intl.formatMessage(retryMessages.sectionsUnsupported));
      else if (result === 'buildFailed')
        toast.push('err', intl.formatMessage(retryMessages.notSent), intl.formatMessage(retryMessages.buildFailed));
      else if (connected === false)
        toast.push('warn', ...notConnected(intl, number, 'command', powerMode, { quietFrom, quietUntil }));
      else toast.push('ok', 'Configuration sent again', result === 'alreadyQueued' ? 'It was already on its way; the device was woken.' : '');
    } catch (e) {
      toast.push('err', 'Retry failed', commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function installConfigApps() {
    if (!number) return;
    setBusy(true);
    try {
      const res = await syncConfigApps(number);
      const queued = `${res.queued} install command${res.queued === 1 ? '' : 's'} queued.`;
      const freshNow = Date.now();
      const effectiveQuietNow = effectiveQuietWindow(device, ds, dsLoaded);
      const delay =
        res.queued > 0 && device
          ? scheduleDelayFor(
              {
                lastUpdate: Math.max(validTime(device.lastUpdate) ?? 0, validTime(ds?.updatedAt) ?? 0) || undefined,
                quietFrom: effectiveQuietNow?.quietFrom,
                quietUntil: effectiveQuietNow?.quietUntil,
              },
              'app.install',
              freshNow,
            )
          : null;
      const scheduleNote =
        delay?.kind === 'quiet'
          ? intl.formatMessage(configAppsMessages.queuedQuiet, {
              time: formatQuietOpeningTime(intl, delay.quietUntil, freshNow),
            })
          : delay?.kind === 'openingGrace'
            ? intl.formatMessage(configAppsMessages.queuedGrace)
            : '';
      if (res.failed) {
        const failedText = intl.formatMessage(configAppsMessages.notQueued, { failed: res.failed });
        toast.push(
          'warn',
          intl.formatMessage(configAppsMessages.someNotQueued),
          scheduleNote ? `${queued} ${failedText} ${scheduleNote}` : `${queued} ${failedText}`,
        );
      } else {
        toast.push(
          scheduleNote ? 'warn' : 'ok',
          'Install configuration apps queued',
          scheduleNote ? `${queued} ${scheduleNote}` : queued,
        );
      }
      refresh();
    } catch (e) {
      toast.push('err', 'Install configuration apps failed', commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  /**
   * Queue a command, toast the outcome, nudge the device and refresh. Resolves to whether it was queued. `onQueued`
   * runs as soon as the server has the command, before the nudge, which can take a while.
   */
  const queue = useCallback(
    async (
      label: string,
      request: () => QueueCommandRequest,
      onQueued?: (cmdId: number | string | undefined) => void,
    ): Promise<boolean> => {
      if (!number) return false;
      try {
        const req = request();
        const res = await queueCommand(number, req);
        const cmdId = (res?.id as number | string | undefined) ?? '';
        if (res?.missingCapability) toast.push('warn', `${label} queued`, capabilityWaitText(intl, undefined, res.expiresAt));
        else toast.push('ok', `${label} queued`, cmdId ? `Command ${cmdId}` : '');
        onQueued?.(res?.id);
        const nudge = await forceSync(number).catch(() => undefined); // nudge the device
        if (nudge?.connected === false) {
          toast.push(
            'warn',
            ...notConnected(intl, number, 'command', nudge.powerMode, nudge, Date.now(), {
              type: req.type,
              expiresAt: res?.expiresAt,
            }),
          );
        }
        refresh();
        return true;
      } catch (e) {
        toast.push('err', `${label} failed`, commandErrorText(e));
        return false;
      }
    },
    [number, toast, refresh, intl],
  );

  /**
   * One of the page's own commands: its actions are greyed out until the nudge is done; its dialog closes, and a mode
   * it requests shows pending, as soon as it is queued.
   */
  async function send(t: CommandTemplateExt, values: Record<string, string> = {}) {
    setBusy(true);
    try {
      await queue(
        t.label,
        () => (t.build ? t.build(values) : t.request),
        () => {
          if (t.key === 'power-always' || t.key === 'power-adaptive') {
            setPowerRequested(t.key === 'power-always' ? 'alwaysOn' : 'adaptive');
          }
          if (t.key === 'location-active' || t.key === 'location-passive') {
            setLocationRequested(t.key === 'location-active' ? 'active' : 'passive');
          }
          setDialog(null);
        },
      );
    } finally {
      setBusy(false);
    }
  }

  // An extension's command goes through `queue` alone: it never greys out the page's actions (the tab shows its own
  // progress), and whatever else the object carries (a `key`) cannot make it pass for one of the page's commands.
  const sendCommand = useCallback(
    (c: DeviceCommand, values: Record<string, string> = {}) => queue(c.label, () => commandRequest(c, values)),
    [queue],
  );

  const appScan = useAppScan(number, history, queue);

  function openKiosk() {
    setKioskSeq((n) => n + 1);
    setKioskOpen(true);
  }

  function runAction(t: CommandTemplateExt) {
    if (t.key === 'kiosk-enter') {
      openKiosk();
      return;
    }
    const effectiveQuietNow = effectiveQuietWindow(device, ds, dsLoaded);
    const delay = scheduleDelayFor(
      device
        ? {
            lastUpdate: Math.max(validTime(device.lastUpdate) ?? 0, validTime(ds?.updatedAt) ?? 0) || undefined,
            quietFrom: effectiveQuietNow?.quietFrom,
            quietUntil: effectiveQuietNow?.quietUntil,
          }
        : null,
      t.request.type,
      Date.now(),
    );
    if (requiresActionDialog(t) || delay !== null) {
      setDialogSeq((n) => n + 1);
      setDialog(t);
      return;
    }
    void send(t, {});
  }

  const cancellingIdsRef = useRef(new Set<string | number>());
  const [cancellingIds, setCancellingIds] = useState<ReadonlySet<string | number>>(() => new Set());

  async function cancelPending(cmd: CommandHistoryItem) {
    if (!number || cancellingIdsRef.current.has(cmd.id)) return;
    cancellingIdsRef.current.add(cmd.id);
    setCancellingIds((s) => new Set(s).add(cmd.id));
    try {
      await cancelCommand(number, cmd.id);
      toast.push('ok', intl.formatMessage(commandCancelMessages.cancelled, { name: commandName(cmd.type) }), '');
      refresh();
    } catch (e) {
      const tone = e instanceof ApiError && e.message === 'error.agent.command.notPending' ? 'warn' : 'err';
      toast.push(tone, intl.formatMessage(commandCancelMessages.cancelFailed), commandErrorText(e));
      refresh();
    } finally {
      cancellingIdsRef.current.delete(cmd.id);
      setCancellingIds((s) => {
        if (!s.has(cmd.id)) return s;
        const next = new Set(s);
        next.delete(cmd.id);
        return next;
      });
    }
  }

  function resendCommand(cmd: CommandHistoryItem) {
    if (!RESENDABLE_TYPES.has(cmd.type)) return;
    if (cmd.type === 'apps.scan') {
      appScan.start();
      return;
    }
    const key = RESEND_TEMPLATE_KEY[cmd.type];
    const template = key ? TEMPLATE[key] : undefined;
    if (template) runAction(template);
  }

  /* ---- derived ---- */
  const hw = teleObj(tele?.hardware);
  const idn = teleObj(tele?.identity);
  const sec = teleObj(tele?.security);
  const topTele = teleObj(tele);

  const verdict = summarizeStatus(cfgStatus);
  const issue = cfgLoaded ? issueKind(verdict) : null;
  // Last contact: the device row's lastUpdate (loaded once) or the polled state report, whichever is newer, so a
  // device that keeps reporting doesn't turn Offline while the page stays open.
  const lastSeen = Math.max(validTime(device?.lastUpdate) ?? 0, validTime(ds?.updatedAt) ?? 0) || undefined;
  // Once polled DeviceState has answered, its explicit quietFrom/quietUntil (including null/absent clears when a
  // window opens or a schedule is removed) supersede stale bounds from the initial list row.
  const effectiveQuiet = effectiveQuietWindow(device, ds, dsLoaded);
  const presence = device ? presenceOf(lastSeen, issue !== null, now, device.wipedAt, effectiveQuiet) : 'offline';
  const currentlyQuiet = isCurrentlyQuiet(effectiveQuiet, now);
  // It erased itself, so no command reaches it: the page's own ones are greyed out (extensions' tabs decide theirs).
  const wiped = presence === 'wiped';
  // Its configuration check has never answered (a skeleton covers the first try), so nothing says it is healthy.
  const unchecked = presence === 'online' && !cfgLoaded;

  const kind = deriveDeviceKind({
    ...kindInputFromTelemetry(tele),
    kioskMode: device?.kioskMode,
    kioskActive: ds?.kioskActive,
    name: device?.description,
  });
  const configName =
    device?.configurationId != null
      ? configs[String(device.configurationId)]?.name ??
        (configuration?.id === device.configurationId ? configuration.name : undefined)
      : undefined;

  // Location mode: the agent doesn't report it. The configuration sets it on config.apply, so it is known
  // only while no device-level change was ever sent; a change sent from this page is shown as requested.
  const hasLocationCommand = history.some((c) => c.type === 'device.locationMode');
  const requestUpdates = configuration?.requestUpdates as string | undefined;
  const configLocationMode = requestUpdates === 'GPS' ? 'active' : requestUpdates === 'WIFI' ? 'passive' : undefined;
  const locationMode = locationRequested ?? (hasLocationCommand ? undefined : configLocationMode);
  const powerShown = powerRequested ?? ds?.powerMode ?? undefined;
  // The configuration's Connectivity is applied again at every config.apply, restart and agent update.
  const connectivityMode = configuration?.connectivityMode as string | undefined;
  const configPowerMode = connectivityMode === 'alwaysOn' || connectivityMode === 'adaptive' ? connectivityMode : undefined;

  /* ---- the configured kiosk ("Return to configured kiosk") ---- */
  const kiosk = useMemo(
    () => (configuration && cfgApps ? configuredKiosk(configuration, cfgApps) : null),
    [configuration, cfgApps],
  );
  const kioskState = configuredKioskState({
    history,
    kioskActive: ds?.kioskActive,
    inSync: cfgStatus?.inSync,
    kioskGeneration: ds?.kioskGeneration,
    kioskReturnGeneration: ds?.kioskReturnGeneration,
  });
  const cfgStart = configName ?? 'Its configuration';
  const cfgMid = configName ?? 'its configuration';
  const openReturn = () => {
    setDialogSeq((n) => n + 1);
    setReturnOpen(true);
  };
  const shownKiosk = useStickyValue(returnOpen ? kiosk : null);
  let kioskReturn: KioskReturnOffer;
  if (configurationId == null) {
    kioskReturn = { offered: false, onReturn: openReturn, hint: 'This device has no configuration, so there is no configured kiosk to return to.' };
  } else if (!configuration) {
    kioskReturn = {
      offered: false,
      onReturn: openReturn,
      hint: configurationError
        ? `Couldn’t load ${cfgMid}, so its kiosk isn’t available here: ${asSentence(configurationError)} Trying again in 15 seconds.`
        : undefined,
    };
  } else if (configuration.kioskMode !== true) {
    kioskReturn = { offered: false, onReturn: openReturn, hint: `${cfgStart} doesn’t use kiosk mode, so there is no configured kiosk to return to.` };
  } else if (cfgAppsError) {
    kioskReturn = {
      offered: true,
      disabled: true,
      onReturn: openReturn,
      hint: (
        <>
          Couldn’t load the apps of {cfgMid}, so its kiosk can’t be built: {asSentence(cfgAppsError)}{' '}
          <LinkButton onClick={() => setCfgAppsAttempt((n) => n + 1)}>Retry</LinkButton>
        </>
      ),
    };
  } else if (!kiosk) {
    kioskReturn = { offered: true, disabled: true, onReturn: openReturn, hint: `Loading the kiosk that ${cfgMid} defines` };
  } else if (kiosk.apps.length === 0) {
    kioskReturn = {
      offered: true,
      disabled: true,
      onReturn: openReturn,
      hint: `${cfgStart} has kiosk mode on, but no app is set to Install and shown in kiosk, so its kiosk has nothing to show. Add one in the configuration.`,
    };
  } else if (kioskState === 'sending') {
    kioskReturn = { offered: true, disabled: true, onReturn: openReturn, hint: `Waiting for the device to enter the kiosk that ${cfgMid} defines.` };
  } else if (kioskState === 'active') {
    kioskReturn = { offered: true, disabled: true, onReturn: openReturn, hint: `The device is already in the kiosk that ${cfgMid} defines.` };
  } else {
    kioskReturn = { offered: true, onReturn: openReturn, hint: waitsForSetup ? intl.formatMessage(setupWaitMessages.enterCovers) : undefined };
  }

  function onReturnQueued() {
    if (!number) return;
    void forceSync(number) // nudge the device
      .catch(() => undefined)
      .then((nudge) => {
        if (nudge?.connected === false) toast.push('warn', ...notConnected(intl, number, 'command', nudge.powerMode, nudge));
        refresh();
      });
  }

  /* ---- states without a device ---- */
  // The page has its h1 while it loads and when the device can’t be shown, as once it has loaded.
  const placeholderHead = (
    <>
      <Breadcrumb items={[{ label: 'Devices', to: paths.devices }, { label: id, mono: true }]} />
      <h1 className="v2-visually-hidden">Device {id}</h1>
    </>
  );
  if (loading) {
    return (
      <>
        {placeholderHead}
        {/* The page's own shape at its own size, so nothing moves when the device arrives. */}
        <div className="v2-device-cols" role="status" aria-busy="true">
          <span className="v2-visually-hidden">Loading device</span>
          <Card className="v2-device-id">
            <Skeleton width="60%" />
            <Skeleton width="80%" height="var(--lh-page)" />
            <Skeleton width="50%" />
            <Skeleton height="control" />
          </Card>
          <div className="v2-device-main">
            <DeviceTabsLoading {...deviceTabs} idBase={tabsId} />
            <Card className="v2-device-panel">
              <SkeletonFacts count={8} />
            </Card>
          </div>
          <Card className="v2-device-rail">
            <SkeletonFacts count={6} />
          </Card>
        </div>
      </>
    );
  }

  if (!device) {
    return (
      <>
        {placeholderHead}
        {error && error !== 'Device not found.' ? (
          <ErrorState
            thing="this device"
            detail={error === 'Failed to load device.' ? undefined : error}
            onRetry={() => void load()}
          />
        ) : (
          <Card role="alert">
            <EmptyState
              title="Device not found"
              action={
                <ButtonLink to={paths.devices} variant="primary">
                  Go to Devices
                </ButtonLink>
              }
            >
              No device has the number or id <span className="v2-mono">{id}</span>. It may have been deleted.
            </EmptyState>
          </Card>
        )}
      </>
    );
  }

  /* ---- rail groups ---- */
  const batteryText =
    ds && typeof ds.battery === 'number' && Number.isFinite(ds.battery) && ds.battery >= 0
      ? `${Math.round(ds.battery)}% · ${ds.charging ? 'charging' : 'not charging'}`
      : DASH;
  const kioskApp = foreground ? library?.find((a) => a.pkg === foreground)?.name ?? foreground : undefined;
  const kioskOff = waitsForSetup ? intl.formatMessage(setupWaitMessages.waiting) : 'Off';
  const kioskText = ds ? (ds.kioskActive ? (kioskApp ? `Running · ${kioskApp}` : 'Running') : kioskOff) : DASH;
  const net = networkLabel(teleStr(dyn.networkType));
  const power = powerLabel(ds?.powerMode);
  const connection = net && power ? `${net} · ${power.toLowerCase()}` : net ?? power ?? DASH;

  const statusItems: KeyValueItem[] = [
    { key: 'battery', label: 'Battery', value: batteryText },
    // The telemetry's screenOn, as of the last check-in: the compact state's `locked` is always false (#373).
    { key: 'screen', label: 'Screen', value: dyn.screenOn === true ? 'On' : dyn.screenOn === false ? 'Off' : DASH },
    { key: 'kiosk', label: 'Kiosk', value: kioskText },
    {
      key: 'conn',
      label: 'Connection',
      value:
        !wiped && typeof ds?.wsConnected === 'boolean' ? (
          <span className="v2-device-conn">
            <LiveChannelBadge
              wsConnected={ds.wsConnected}
              powerMode={ds.powerMode}
              outsideSchedule={currentlyQuiet}
              variant="inline"
            />
            {connection !== DASH ? <span className="v2-device-conn__meta">{connection}</span> : null}
          </span>
        ) : (
          connection
        ),
    },
  ];

  const loc = latestFix
    ? { lat: latestFix.lat, lon: latestFix.lon, accuracyM: latestFix.accuracy, provider: latestFix.provider, capturedAt: latestFix.capturedAt }
    : cleanLocation(dyn.location);
  const fixIso = isoTime(loc?.capturedAt);
  const locationItems: KeyValueItem[] = loc
    ? [
        { key: 'coords', label: 'Coordinates', value: fmtCoords(loc), mono: true },
        { key: 'acc', label: 'Accuracy', value: loc.accuracyM != null ? `±${Math.round(loc.accuracyM)} m` : DASH },
        {
          key: 'src',
          label: 'Source',
          value: loc.provider ? (
            <Tooltip content={loc.provider}>
              <span>{providerLabel(loc.provider)}</span>
            </Tooltip>
          ) : (
            DASH
          ),
        },
        {
          key: 'age',
          label: 'Fix age',
          value:
            loc.capturedAt && fixIso ? (
              <Tooltip content={fmtDateTime(loc.capturedAt)}>
                <time dateTime={fixIso}>{fmtAge(loc.capturedAt, now)}</time>
              </Tooltip>
            ) : (
              DASH
            ),
        },
      ]
    : [
        {
          key: 'none',
          label: 'Location',
          // No fix yet is an answer only once the first round and the saved locations are both in.
          value: doNotTrack ? (
            'Not tracked'
          ) : firstRound || (fixes === null && !fixesError) ? (
            <Skeleton width="9em" />
          ) : (
            'No fix reported yet'
          ),
        },
      ];

  const model = teleStr(hw.model);
  const hardwareItems: KeyValueItem[] = [
    { key: 'model', label: 'Model', value: model ?? DASH },
    {
      key: 'android',
      label: 'Android',
      value: teleStr(hw.osRelease) ?? (ds?.androidRelease || undefined) ?? device.androidVersion ?? DASH,
    },
    // The Telemetry tab owns the full hardware and network facts; the rail keeps the identity ones, and the rest
    // only while there is no telemetry to show them.
    ...(tele || firstRound
      ? []
      : [{ key: 'storage', label: 'Storage', value: fmtStorage(teleNum(hw.totalStorageBytes), teleNum(dyn.freeStorageBytes)) }]),
    { key: 'serial', label: 'Serial', value: teleStr(idn.serial) ?? device.serial ?? DASH, mono: true },
    { key: 'imei', label: 'IMEI', value: teleStr(idn.imei) ?? device.imei ?? DASH, mono: true },
  ];
  // With telemetry, the Telemetry tab shows the IPs; a public IP only the server knows (none in the report) stays here.
  // Until the first report has come (or failed), whether there is telemetry isn't known: no row yet.
  const networkItems: KeyValueItem[] = firstRound
    ? []
    : tele
      ? !teleStr(topTele.publicIp) && device.publicIp
        ? [{ key: 'public', label: 'Public IP', value: device.publicIp, mono: true }]
        : []
      : [
          { key: 'local', label: 'Local IP', value: teleStr(dyn.ipAddress) ?? DASH, mono: true },
          { key: 'public', label: 'Public IP', value: teleStr(topTele.publicIp) ?? device.publicIp ?? DASH, mono: true },
        ];
  const deviceOwner = typeof sec.isDeviceOwner === 'boolean' ? sec.isDeviceOwner : undefined;
  const ownerSource = deviceOwner ?? device.mdmMode;
  const managementItems: KeyValueItem[] = [
    { key: 'cfg', label: 'Configuration', value: configName ?? DASH },
    // The agent's own report only: device.launcherVersion is the configuration's main-app version.
    { key: 'agent', label: 'Agent', value: ds?.agentVersion || DASH, mono: !!ds?.agentVersion },
    { key: 'mdm', label: 'MDM mode', value: ownerSource == null ? DASH : ownerSource ? 'Device owner' : 'Not device owner' },
    { key: 'enrolled', label: 'Enrolled', value: device.enrollTime ? fmtDateTime(device.enrollTime) : DASH },
  ];

  const subline = [DEVICE_KIND_LABEL[kind], makeModel(teleStr(hw.manufacturer), model)].filter(Boolean).join(' · ');
  const reasonText = presence === 'attention' && issue ? ISSUE_REASON[issue] : undefined;
  const scheduleText =
    presence === 'outsideSchedule'
      ? isInOpeningGrace(lastSeen, effectiveQuiet, now)
        ? intl.formatMessage(schedulePresenceMessages.waitingCheckIn)
        : currentlyQuiet && typeof effectiveQuiet?.quietUntil === 'number'
          ? intl.formatMessage(schedulePresenceMessages.opensAt, {
              time: formatQuietOpeningTime(intl, effectiveQuiet.quietUntil, now),
            })
          : undefined
      : undefined;
  const dialogDevice = {
    ...device,
    lastUpdate: lastSeen,
    quietFrom: effectiveQuiet?.quietFrom ?? undefined,
    quietUntil: effectiveQuiet?.quietUntil ?? undefined,
  };
  const lastAge = lastSeen ? fmtAge(lastSeen, now) : null;
  const lastIso = isoTime(lastSeen);

  // The device as its tabs and rail groups read it, with core's own tab bodies and rail rows (ext/core/device.tsx).
  const deviceValue = withCoreParts(
    {
      device,
      telemetry: tele,
      telemetryLoaded: teleLoaded,
      state: ds,
      configuration,
      configStatus: cfgStatus,
      now,
      refresh,
      sendCommand,
    },
    {
      tabs: {
        control: (
          <>
            {cfgLoaded ? (
              <ConfigPanel
                status={cfgStatus}
                configName={configName}
                isDeviceOwner={deviceOwner}
                androidSdkInt={teleNum(hw.sdkInt)}
                busy={busy}
                onRetry={canEdit && !wiped ? () => void retryApply() : undefined}
                now={now}
                events={events}
              />
            ) : null}
            {cfgLoaded && cfgStatus?.kioskBackgroundImage ? (
              <DeviceKioskBackground
                image={cfgStatus.kioskBackgroundImage}
                configurationId={cfgStatus.configurationId}
                configName={configName}
              />
            ) : null}
            {canEdit ? (() => {
              const pendingRing = history.find(
                (c) => c.type === 'device.ring' && (c.status === 'pending' || c.status === 'queued'),
              );
              return (
              <RemoteActions
                busy={busy || wiped}
                onAction={runAction}
                pendingRing={pendingRing}
                ringCancelling={pendingRing ? cancellingIds.has(pendingRing.id) : false}
                onCancelRing={(cmd) => void cancelPending(cmd)}
                onEnterKiosk={openKiosk}
                kioskReturn={kioskReturn}
                onInstallConfigApps={() => void installConfigApps()}
                outsideSchedule={currentlyQuiet}
                powerMode={powerShown}
                powerPending={!!powerRequested && ds?.powerMode !== powerRequested}
                configPowerMode={configPowerMode}
                locationMode={locationMode}
                locationPending={!!locationRequested}
                locationUnknown={!locationRequested && hasLocationCommand}
                doNotTrack={doNotTrack}
                agentVersion={ds?.agentVersion}
                settling={firstRound}
              />
              );
            })() : null}
          </>
        ),
        telemetry: <TelemetryTab telemetry={tele} loaded={teleLoaded} reportedAt={ds?.telemetryAt ?? ds?.updatedAt} waitsForSetup={waitsForSetup} />,
        apps: (
          <AppsTab
            number={device.number}
            history={history}
            loaded={historyLoaded}
            scan={canEdit && !wiped ? appScan : undefined}
            library={library}
          />
        ),
        activity: (
          <ActivityTab
            events={events}
            eventsLoaded={eventsLoaded}
            commands={history}
            commandsLoaded={historyLoaded}
            now={now}
            busy={busy}
            scanning={appScan.scanning}
            onCancel={canEdit && !wiped ? cancelPending : undefined}
            onResend={canEdit && !wiped ? resendCommand : undefined}
            onRetry={canEdit && !wiped ? () => void retryApply() : undefined}
          />
        ),
        location: (
          <LocationTab
            fixes={fixes}
            error={fixesError}
            doNotTrack={doNotTrack}
            refreshing={fixesLoading}
            onRefresh={() => void loadFixes()}
            range={fixesRange}
            onRangeChange={changeFixesRange}
          />
        ),
      },
      rail: {
        status: statusItems,
        location: locationItems,
        hardware: hardwareItems,
        network: networkItems,
        management: managementItems,
      },
      // What the tab lists: its events and commands.
      activityCount: events.length + history.length > 0 ? String(events.length + history.length) : undefined,
    },
  );

  return (
    <DeviceProvider value={deviceValue}>
      <Breadcrumb items={[{ label: 'Devices', to: paths.devices }, { label: device.number, mono: true }]} />

      {device.wipedAt != null ? (
        <Callout tone="info">
          Wiped <time dateTime={isoTime(device.wipedAt)}>{fmtDateTime(device.wipedAt)}</time>. The device erased itself, so
          it no longer reports. Delete it from <Link to={`${paths.devices}?status=wiped`}>Devices</Link>, or keep it for its
          history.
        </Callout>
      ) : null}

      {/* Left: the identity card (status, name, quick actions) over the facts rail; right: the tabs. In the document
          (and on phones) the order is identity, tabs, facts. */}
      <div className="v2-device-cols">
        <div className="v2-card v2-card--pad-default v2-device-id">
          <div className="v2-device-id__top">
            <span className="v2-device-presence">
              <Tooltip content={reasonText}>
                <span>
                  {firstRound && !wiped ? <Skeleton width="6em" /> : <StatusText variant="meta" status={unchecked ? 'onlineUnchecked' : presence} />}
                </span>
              </Tooltip>
              {reasonText ? <span className="v2-visually-hidden">: {reasonText}</span> : null}
              {unchecked && !firstRound ? (
                <span>
                  <FormattedMessage id="device.presence.syncUnchecked" defaultMessage="configuration sync could not be checked" />
                </span>
              ) : null}
              {scheduleText && !firstRound ? (
                <>
                  <span aria-hidden="true">·</span>
                  <span>{scheduleText}</span>
                </>
              ) : null}
              <span aria-hidden="true">·</span>
              <span>
                checked in{' '}
                {lastSeen && lastAge && lastIso ? (
                  <Tooltip content={fmtDateTime(lastSeen)}>
                    <time dateTime={lastIso}>{lastAge === 'just now' ? lastAge : `${lastAge} ago`}</time>
                  </Tooltip>
                ) : (
                  'never'
                )}
              </span>
            </span>
            <DeviceTile kind={kind} tile={40} title={DEVICE_KIND_LABEL[kind]} className="v2-device-id__tile" />
          </div>
          <div className="v2-device-id__name">
            <DeviceName
              device={device}
              canRename={canRename}
              onSaved={(desc) => setDevice((d) => (d ? { ...d, description: desc } : d))}
            />
            <span className="v2-device-id__sub">
              {/* The number is always here: the name above replaces it once the device has one. */}
              {device.description ? (
                <>
                  <span className="v2-device-id__num">{device.number}</span>
                  {subline ? <span aria-hidden="true"> · </span> : null}
                </>
              ) : null}
              {subline}
            </span>
          </div>
          {canEdit ? (
            <div role="toolbar" aria-label="Quick actions" className="v2-device-id__actions">
              <Button
                variant="primary"
                icon={sync.stage === 'checkedIn' ? <IconCheck /> : <IconSync />}
                className="v2-device-id__sync"
                data-stage={sync.stage ?? undefined}
                data-spinning={sync.spinning ? 'true' : 'false'}
                disabled={wiped}
                pending={busy || !!sync.stage || sync.spinning}
                pendingLabel={
                  // Every stage in one cell, so the button keeps one width as the words change.
                  <span className="v2-btn__swap">
                    {/* null: held by another action, it is still Sync now. */}
                    {[null, ...SYNC_STAGES].map((s) => (
                      <span key={s} className={cx(s !== sync.stage && 'is-off')} aria-hidden={s !== sync.stage || undefined}>
                        {sync.label(s)}
                      </span>
                    ))}
                  </span>
                }
                onClick={() => void syncNow()}
              >
                {sync.label(null)}
              </Button>
              <span className="v2-visually-hidden" aria-live="polite">
                {sync.stage ? sync.label(sync.stage) : ''}
              </span>
              <div className="v2-device-id__more">
                <Tooltip content={TEMPLATE.lock.description}>
                  <Button icon={<IconLock />} disabled={wiped} pending={busy} onClick={() => runAction(TEMPLATE.lock)}>
                    Lock
                  </Button>
                </Tooltip>
              </div>
            </div>
          ) : null}
        </div>
        <div className="v2-device-main">
          <DeviceTabs {...deviceTabs} idBase={tabsId} />
        </div>
        <aside aria-label="Device" className="v2-card v2-card--pad-default v2-device-rail">
          <DeviceRailGroups />
          {loc ? (
            <a
              className="v2-device-maps"
              href={`https://www.google.com/maps?q=${loc.lat},${loc.lon}`}
              target="_blank"
              rel="noopener noreferrer"
            >
              Open location in Maps ↗<span className="v2-visually-hidden"> (opens in a new tab)</span>
            </a>
          ) : null}
        </aside>
      </div>

      {shownDialog ? (
        <ActionDialog
          key={`${shownDialog.key}-${dialogSeq}`}
          open={dialog != null}
          template={shownDialog}
          device={dialogDevice}
          busy={busy}
          onCancel={() => setDialog(null)}
          onSend={(values) => {
            if (dialog) void send(dialog, values);
          }}
        />
      ) : null}
      {kioskSeq > 0 ? (
        <DeviceKioskDialog
          key={kioskSeq}
          open={kioskOpen}
          device={device}
          configName={configName}
          waitsForSetup={waitsForSetup}
          onClose={() => setKioskOpen(false)}
          onQueued={refresh}
        />
      ) : null}
      {shownKiosk ? (
        <ConfiguredKioskDialog
          key={`return-${dialogSeq}`}
          open={returnOpen && kiosk != null}
          device={device}
          configName={cfgMid}
          kiosk={shownKiosk}
          history={history}
          agentVersion={ds?.agentVersion}
          agentReported={!dsLoaded || ds != null}
          waitsForSetup={waitsForSetup}
          onClose={() => setReturnOpen(false)}
          onQueued={onReturnQueued}
        />
      ) : null}
    </DeviceProvider>
  );
}
