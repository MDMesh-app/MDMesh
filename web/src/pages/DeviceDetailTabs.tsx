import { useId, useState, type ReactNode } from 'react';
import { FormattedMessage, defineMessage, defineMessages, useIntl } from 'react-intl';
import type { CommandHistoryItem } from '../api/commands';
import { EVENTS_LIMIT, type DeviceEvent } from '../api/events';
import type { LocationFix } from '../api/deviceLocations';
import type { TelemetrySnapshot } from '../api/telemetry';
import { DO_NOT_TRACK_HINT } from '../api/locationTracking';
import { fmtDateTime } from '../ui/format';
import {
  ActivityList,
  ActivityRow,
  Callout,
  Card,
  CardHeader,
  EmptyState,
  ErrorState,
  IconAlert,
  IconBattery,
  IconControl,
  IconDownload,
  IconEnroll,
  IconEnterKiosk,
  IconExitKiosk,
  IconHistory,
  IconInfo,
  IconLock,
  IconNetwork,
  IconPin,
  IconPower,
  IconPulse,
  IconTrash,
  Grid,
  GridCell,
  KeyValueList,
  Skeleton,
  SkeletonFacts,
  SkeletonRows,
  RelativeTime,
  SearchInput,
  Segmented,
  Select,
  ShowMore,
  type KeyValueItem,
} from '../ui';
import { CommandsCard, commandByLabel } from './DeviceDetailControl';
import { LocationMap } from '../ui/LocationMap';
import { field, useSavedView } from '../data/useSavedView';
import { commandBy, commandName, eventDetail, eventLabel, parseCommandResult } from '../data/deviceActivity';
import { setupWaitMessages } from '../data/kiosk';
import {
  DASH,
  capitalise,
  eventInKind,
  eventTone,
  type EventKind,
  fixesCount,
  fmtBytes,
  fmtStorage,
  LOCATION_RANGES,
  networkLabel,
  cleanLocation,
  rangePhrase,
  providerLabel,
  teleNum,
  teleObj,
  teleStr,
} from './deviceDetailFormat';

/* ===============================================================================================================
   Telemetry: every key the agent reports, grouped and formatted; unknown keys listed raw so nothing is lost.
   =============================================================================================================== */

type Section = 'hardware' | 'dynamic' | 'security' | 'identity' | 'top';
type Snap = Record<Section, Record<string, unknown>> & { waitsForSetup?: boolean }; // the page's, as for its rail

interface RowSpec {
  label: string;
  /** Keys this row reads (consumed, so they don't reappear under Other). */
  keys: Array<[Section, string]>;
  render: (s: Snap) => ReactNode | undefined;
  mono?: boolean;
}

const yesNo = (v: unknown, yes = 'Yes', no = 'No') => (v === true ? yes : v === false ? no : undefined);
const list = (v: unknown) =>
  Array.isArray(v) ? (v.length ? v.map((x) => teleStr(x) ?? '?').join(', ') : undefined) : teleStr(v);
const str = (v: unknown) => (Array.isArray(v) ? undefined : teleStr(v));

function duration(ms: number): string {
  const min = Math.floor(ms / 60000);
  const d = Math.floor(min / 1440);
  const h = Math.floor((min % 1440) / 60);
  const m = min % 60;
  if (d) return `${d}d ${h}h`;
  if (h) return `${h}h ${m}m`;
  return `${m}m`;
}

const CHARGING: Record<string, string> = { none: 'Not charging', ac: 'Charging (AC)', usb: 'Charging (USB)', wireless: 'Charging (wireless)' };

const GROUPS: Array<{ title: string; rows: RowSpec[] }> = [
  {
    title: 'Hardware',
    rows: [
      { label: 'Manufacturer', keys: [['hardware', 'manufacturer']], render: (s) => str(s.hardware.manufacturer) && capitalise(String(s.hardware.manufacturer)) },
      { label: 'Brand', keys: [['hardware', 'brand']], render: (s) => str(s.hardware.brand) },
      { label: 'Model', keys: [['hardware', 'model']], render: (s) => str(s.hardware.model) },
      { label: 'Device code', keys: [['hardware', 'device']], render: (s) => str(s.hardware.device), mono: true },
      { label: 'Android', keys: [['hardware', 'osRelease']], render: (s) => str(s.hardware.osRelease) },
      { label: 'API level', keys: [['hardware', 'sdkInt']], render: (s) => str(s.hardware.sdkInt), mono: true },
      { label: 'Security patch', keys: [['hardware', 'securityPatch']], render: (s) => str(s.hardware.securityPatch), mono: true },
      {
        label: 'Screen',
        keys: [['hardware', 'screenWidthPx'], ['hardware', 'screenHeightPx'], ['hardware', 'densityDpi']],
        render: (s) => {
          const w = teleNum(s.hardware.screenWidthPx);
          const h = teleNum(s.hardware.screenHeightPx);
          const dpi = teleNum(s.hardware.densityDpi);
          if (!w || !h) return dpi ? `${dpi} dpi` : undefined;
          return `${w} × ${h} px${dpi ? ` · ${dpi} dpi` : ''}`;
        },
      },
      { label: 'ABIs', keys: [['hardware', 'abis']], render: (s) => list(s.hardware.abis), mono: true },
      { label: 'Build', keys: [['hardware', 'buildFingerprint']], render: (s) => str(s.hardware.buildFingerprint), mono: true },
    ],
  },
  {
    title: 'Storage and memory',
    rows: [
      {
        label: 'Storage used',
        keys: [['hardware', 'totalStorageBytes']],
        render: (s) => {
          const total = teleNum(s.hardware.totalStorageBytes);
          return total ? fmtStorage(total, teleNum(s.dynamic.freeStorageBytes)) : undefined;
        },
      },
      { label: 'Storage free', keys: [['dynamic', 'freeStorageBytes']], render: (s) => (teleNum(s.dynamic.freeStorageBytes) != null ? fmtBytes(teleNum(s.dynamic.freeStorageBytes)) : undefined) },
      { label: 'Memory', keys: [['hardware', 'totalRamBytes']], render: (s) => (teleNum(s.hardware.totalRamBytes) != null ? fmtBytes(teleNum(s.hardware.totalRamBytes)) : undefined) },
      { label: 'Memory free', keys: [['dynamic', 'freeRamBytes']], render: (s) => (teleNum(s.dynamic.freeRamBytes) != null ? fmtBytes(teleNum(s.dynamic.freeRamBytes)) : undefined) },
    ],
  },
  {
    title: 'Battery',
    rows: [
      { label: 'Level', keys: [['dynamic', 'batteryPct']], render: (s) => (teleNum(s.dynamic.batteryPct) != null && (s.dynamic.batteryPct as number) >= 0 ? `${s.dynamic.batteryPct}%` : undefined) },
      { label: 'Power', keys: [['dynamic', 'chargingSource']], render: (s) => (str(s.dynamic.chargingSource) ? CHARGING[String(s.dynamic.chargingSource)] ?? String(s.dynamic.chargingSource) : undefined) },
      {
        label: 'Health',
        keys: [['dynamic', 'batteryHealth']],
        render: (s) => (str(s.dynamic.batteryHealth) ? capitalise(String(s.dynamic.batteryHealth).replace(/([a-z])([A-Z])/g, '$1 $2').toLowerCase()) : undefined),
      },
      { label: 'Temperature', keys: [['dynamic', 'batteryTempC']], render: (s) => (teleNum(s.dynamic.batteryTempC) != null ? `${(s.dynamic.batteryTempC as number).toFixed(1)} °C` : undefined) },
      { label: 'Voltage', keys: [['dynamic', 'batteryVoltageMv']], render: (s) => (teleNum(s.dynamic.batteryVoltageMv) ? `${((s.dynamic.batteryVoltageMv as number) / 1000).toFixed(2)} V` : undefined) },
    ],
  },
  {
    title: 'Network',
    rows: [
      { label: 'Connection', keys: [['dynamic', 'networkType']], render: (s) => networkLabel(str(s.dynamic.networkType)) },
      { label: 'Wi-Fi network', keys: [['dynamic', 'wifiSsid']], render: (s) => str(s.dynamic.wifiSsid) },
      { label: 'Access point', keys: [['dynamic', 'wifiBssid']], render: (s) => str(s.dynamic.wifiBssid), mono: true },
      { label: 'Wi-Fi signal', keys: [['dynamic', 'wifiRssi']], render: (s) => (teleNum(s.dynamic.wifiRssi) != null ? `${s.dynamic.wifiRssi} dBm` : undefined) },
      { label: 'Link speed', keys: [['dynamic', 'wifiLinkSpeedMbps']], render: (s) => (teleNum(s.dynamic.wifiLinkSpeedMbps) != null ? `${s.dynamic.wifiLinkSpeedMbps} Mbps` : undefined) },
      { label: 'Local IP', keys: [['dynamic', 'ipAddress']], render: (s) => str(s.dynamic.ipAddress), mono: true },
      { label: 'Public IP', keys: [['top', 'publicIp']], render: (s) => str(s.top.publicIp), mono: true },
      { label: 'Mobile operator', keys: [['dynamic', 'cellularOperator']], render: (s) => str(s.dynamic.cellularOperator) },
      { label: 'Mobile signal', keys: [['dynamic', 'cellularSignalLevel']], render: (s) => (teleNum(s.dynamic.cellularSignalLevel) != null ? `${s.dynamic.cellularSignalLevel} of 4` : undefined) },
      { label: 'Roaming', keys: [['dynamic', 'roaming']], render: (s) => yesNo(s.dynamic.roaming) },
    ],
  },
  {
    title: 'State',
    rows: [
      { label: 'Screen', keys: [['dynamic', 'screenOn']], render: (s) => yesNo(s.dynamic.screenOn, 'On', 'Off') },
      { label: 'Kiosk', keys: [['dynamic', 'kioskActive'], ['dynamic', 'kioskWaitsFor']], render: (s) => (s.waitsForSetup ? <FormattedMessage {...setupWaitMessages.waiting} /> : yesNo(s.dynamic.kioskActive, 'Running', 'Off')) },
      { label: 'Foreground app', keys: [['dynamic', 'foregroundApp']], render: (s) => str(s.dynamic.foregroundApp), mono: true },
      { label: 'Uptime', keys: [['dynamic', 'uptimeMs']], render: (s) => (teleNum(s.dynamic.uptimeMs) != null ? duration(s.dynamic.uptimeMs as number) : undefined) },
      { label: 'Last boot', keys: [['dynamic', 'lastBootAt']], render: (s) => (teleNum(s.dynamic.lastBootAt) ? fmtDateTime(s.dynamic.lastBootAt as number) : undefined) },
    ],
  },
  {
    title: 'Location',
    rows: [
      {
        label: 'Last fix',
        keys: [['dynamic', 'location']],
        render: (s) => {
          const l = cleanLocation(s.dynamic.location);
          if (!l) return undefined;
          const bits = [`${l.lat.toFixed(5)}, ${l.lon.toFixed(5)}`];
          if (l.accuracyM != null) bits.push(`±${Math.round(l.accuracyM)} m`);
          if (l.provider) bits.push(providerLabel(l.provider) ?? l.provider);
          if (l.capturedAt) bits.push(fmtDateTime(l.capturedAt));
          return bits.join(' · ');
        },
      },
    ],
  },
  {
    title: 'Security',
    rows: [
      { label: 'Device owner', keys: [['security', 'isDeviceOwner']], render: (s) => yesNo(s.security.isDeviceOwner) },
      { label: 'Storage encrypted', keys: [['security', 'storageEncrypted']], render: (s) => yesNo(s.security.storageEncrypted) },
      { label: 'Screen lock set', keys: [['security', 'deviceSecure']], render: (s) => yesNo(s.security.deviceSecure) },
      { label: 'USB debugging', keys: [['security', 'adbEnabled']], render: (s) => yesNo(s.security.adbEnabled, 'On', 'Off') },
      { label: 'Developer options', keys: [['security', 'devOptionsEnabled']], render: (s) => yesNo(s.security.devOptionsEnabled, 'On', 'Off') },
      { label: 'Unknown sources', keys: [['security', 'unknownSourcesAllowed']], render: (s) => yesNo(s.security.unknownSourcesAllowed, 'Allowed', 'Blocked') },
      {
        label: 'Patch age',
        keys: [['security', 'patchAgeDays']],
        render: (s) => (teleNum(s.security.patchAgeDays) != null ? `${s.security.patchAgeDays} day${s.security.patchAgeDays === 1 ? '' : 's'}` : undefined),
      },
    ],
  },
  {
    title: 'Identity',
    rows: [
      { label: 'Serial', keys: [['identity', 'serial']], render: (s) => str(s.identity.serial), mono: true },
      { label: 'IMEI', keys: [['identity', 'imei']], render: (s) => list(s.identity.imei), mono: true },
      { label: 'IMSI', keys: [['identity', 'imsi']], render: (s) => list(s.identity.imsi), mono: true },
      { label: 'ICCID', keys: [['identity', 'iccid']], render: (s) => list(s.identity.iccid), mono: true },
      { label: 'Phone number', keys: [['identity', 'phoneNumber']], render: (s) => list(s.identity.phoneNumber), mono: true },
    ],
  },
];

/** Raw value as the classic TelemetryCard showed it. */
function raw(v: unknown): string {
  if (v === null || v === undefined) return DASH;
  if (Array.isArray(v)) return v.length ? v.map((x) => (typeof x === 'object' ? JSON.stringify(x) : String(x))).join(', ') : DASH;
  if (typeof v === 'object') return JSON.stringify(v);
  return String(v);
}

function telemetryGroups(t: TelemetrySnapshot, waitsForSetup?: boolean): Array<{ title: string; items: KeyValueItem[] }> {
  const top = teleObj(t);
  const s: Snap = {
    hardware: teleObj(top.hardware),
    dynamic: teleObj(top.dynamic),
    security: teleObj(top.security),
    identity: teleObj(top.identity),
    top,
    waitsForSetup,
  };
  const used = new Set<string>();
  const out: Array<{ title: string; items: KeyValueItem[] }> = [];
  for (const g of GROUPS) {
    const items: KeyValueItem[] = [];
    for (const r of g.rows) {
      const present = r.keys.some(([sec, k]) => k in s[sec]);
      r.keys.forEach(([sec, k]) => used.add(`${sec}.${k}`));
      if (!present) continue;
      const v = r.render(s);
      items.push({ key: r.label, label: r.label, value: v ?? DASH, mono: r.mono && v != null });
    }
    if (items.length) out.push({ title: g.title, items });
  }
  // Anything else the agent sent (older or newer agents): listed raw, like the classic dump.
  const other: KeyValueItem[] = [];
  for (const sec of ['hardware', 'dynamic', 'security', 'identity'] as const) {
    for (const [k, v] of Object.entries(s[sec])) {
      if (!used.has(`${sec}.${k}`)) other.push({ key: `${sec}.${k}`, label: k, value: raw(v), mono: true });
    }
  }
  for (const [k, v] of Object.entries(top)) {
    if (['hardware', 'dynamic', 'security', 'identity'].includes(k) || used.has(`top.${k}`)) continue;
    other.push({ key: `top.${k}`, label: k, value: raw(v), mono: true });
  }
  if (other.length) out.push({ title: 'Other', items: other });
  return out;
}

type TeleGroup = { title: string; items: KeyValueItem[] };

/**
 * Where each telemetry group sits in the bento grid: the first (Hardware, the longest) is the tall cell, the next two
 * stack beside it, the rest pair up in halves, and an odd last one takes the full width with its rows in two
 * columns. Every row of the grid is filled edge to edge, so there are no holes at any width; below the grid's
 * breakpoints every cell takes the full width (ui/Grid.css).
 */
function telemetryLayout(groups: TeleGroup[]): Array<{ group: TeleGroup; span: 6 | 12; rows: 1 | 2; wide: boolean }> {
  if (groups.length === 1) return [{ group: groups[0], span: 12, rows: 1, wide: true }];
  const out: Array<{ group: TeleGroup; span: 6 | 12; rows: 1 | 2; wide: boolean }> = [];
  let rest = groups;
  if (groups.length >= 3) {
    out.push({ group: groups[0], span: 6, rows: 2, wide: false });
    out.push({ group: groups[1], span: 6, rows: 1, wide: false });
    out.push({ group: groups[2], span: 6, rows: 1, wide: false });
    rest = groups.slice(3);
  }
  rest.forEach((group, i) => {
    const alone = rest.length % 2 === 1 && i === rest.length - 1;
    out.push({ group, span: alone ? 12 : 6, rows: 1, wide: alone });
  });
  return out;
}

export function TelemetryTab({ telemetry, loaded, reportedAt, waitsForSetup }: { telemetry: TelemetrySnapshot | null; loaded: boolean; reportedAt?: number; waitsForSetup?: boolean }) {
  if (!telemetry) {
    if (!loaded) {
      return (
        <Grid stretch aria-busy="true">
          {[6, 6, 6, 6].map((span, i) => (
            <GridCell key={i} span={span as 6}>
              <Card>
                <SkeletonFacts count={i === 0 ? 8 : 4} label={i === 0 ? 'Loading telemetry…' : undefined} />
              </Card>
            </GridCell>
          ))}
        </Grid>
      );
    }
    return (
      <Card>
        <EmptyState icon={<IconPulse />} title="No telemetry yet">
          The agent reports its hardware, network and battery details at check-in.
        </EmptyState>
      </Card>
    );
  }
  const layout = telemetryLayout(telemetryGroups(telemetry, waitsForSetup));
  return (
    <div className="v2-device-tele">
      {reportedAt ? (
        <p className="v2-device-meta v2-device-tele__when">
          Reported <RelativeTime value={reportedAt} style="long" seconds />
        </p>
      ) : null}
      <Grid stretch className="v2-device-tele__grid">
        {layout.map(({ group, span, rows, wide }) => (
          <GridCell key={group.title} span={span} rows={rows}>
            <Card as="section" aria-label={group.title} className="v2-device-tele__card">
              <CardHeader title={group.title} level={3} spacing={8} />
              <KeyValueList items={group.items} columns={wide ? 2 : 1} />
            </Card>
          </GridCell>
        ))}
      </Grid>
    </div>
  );
}

/* ===============================================================================================================
   Activity: device events and the full command history
   =============================================================================================================== */

export function EventIcon({ type }: { type: string }) {
  switch (type) {
    case 'boot':
      return <IconPower size={15} />;
    case 'appInstalled':
      return <IconDownload size={15} />;
    case 'appUninstalled':
      return <IconTrash size={15} />;
    case 'commandResult':
      return <IconControl size={15} />;
    case 'connectivityChange':
      return <IconNetwork size={15} />;
    case 'lowBattery':
      return <IconBattery size={15} />;
    case 'enrolled':
      return <IconEnroll size={15} />;
    case 'kioskPinLockout':
      return <IconLock size={15} />;
    case 'kioskCrashLoop':
    case 'wipeNotStarted':
    case 'storageRecovered':
    case 'configReapplyFailed':
    case 'eventsDropped':
    case 'appsNotHidden':
    case 'launchersUnhidden':
      return <IconAlert size={15} />;
    case 'kioskExit':
      return <IconExitKiosk size={15} />;
    case 'kioskReturn':
      return <IconEnterKiosk size={15} />;
    default:
      return <IconInfo size={15} />;
  }
}

/** Events show 50 at a time; Show more adds 50. */
const EVENTS_PAGE = 50;

const eventKindLabels = defineMessages({
  all: { id: 'device.events.kind.all', defaultMessage: 'All' },
  problems: { id: 'device.events.kind.problems', defaultMessage: 'Problems' },
  apps: { id: 'device.events.kind.apps', defaultMessage: 'Apps' },
  kiosk: { id: 'device.events.kind.kiosk', defaultMessage: 'Kiosk' },
  power: { id: 'device.events.kind.power', defaultMessage: 'Network & power' },
  commands: { id: 'device.events.kind.commands', defaultMessage: 'Commands' },
});

const eventMessages = defineMessages({
  search: { id: 'device.events.search', defaultMessage: 'Search events' },
  searchHint: { id: 'device.events.searchHint', defaultMessage: 'Search label, detail or type' },
  kind: { id: 'device.events.kind', defaultMessage: 'Kind' },
  noMatch: { id: 'device.events.noMatch', defaultMessage: 'No events match.' },
  time: { id: 'device.events.time', defaultMessage: 'Time' },
  deviceClock: {
    id: 'device.events.deviceClock',
    defaultMessage: 'device clock',
    description: 'After an event time: the agent stamps events with the device’s own clock, which may be off',
  },
  type: { id: 'device.events.type', defaultMessage: 'Type' },
  detail: { id: 'device.events.detail', defaultMessage: 'Detail' },
  command: { id: 'device.events.command', defaultMessage: 'Command' },
  queued: { id: 'device.events.queued', defaultMessage: 'Queued' },
  delivered: { id: 'device.events.delivered', defaultMessage: 'Delivered' },
  finished: { id: 'device.events.finished', defaultMessage: 'Finished' },
  result: { id: 'device.events.result', defaultMessage: 'Result' },
});
const eventsNewest = defineMessage<{ count: number }>({
  id: 'device.events.newest',
  defaultMessage: 'Showing the newest {count} events. Older ones aren’t loaded.',
});
const eventsMatching = defineMessage<{ shown: number; total: number }>({
  id: 'device.events.matching',
  defaultMessage: '{shown} of {total, plural, one {# event} other {# events}}',
});

const EXACT: Intl.DateTimeFormatOptions = {
  year: 'numeric',
  month: 'short',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  timeZoneName: 'short',
};

/** What an event row opens to: its exact time, raw type and detail, and the command a result is about. */
function EventMore({ event, commands }: { event: DeviceEvent; commands: readonly CommandHistoryItem[] }) {
  const intl = useIntl();
  const m = eventMessages;
  const exact = (ms: number) => intl.formatDate(ms, EXACT);
  const items: KeyValueItem[] = [
    {
      key: 'time',
      label: intl.formatMessage(m.time),
      value: `${exact(event.ts)} · ${intl.formatMessage(m.deviceClock)}`,
    },
    { key: 'type', label: intl.formatMessage(m.type), value: event.type, mono: true },
  ];
  if (event.detail) items.push({ key: 'detail', label: intl.formatMessage(m.detail), value: event.detail });
  const r = event.type === 'commandResult' ? parseCommandResult(event.detail) : null;
  const c = r ? commands.find((x) => String(x.id) === r.id) : undefined;
  if (c) {
    const name = `${commandName(c.type)} #${c.id} · ${commandByLabel(intl, commandBy(c))}`;
    items.push({ key: 'command', label: intl.formatMessage(m.command), value: name });
    const times = [
      ['queued', c.createdAt],
      ['delivered', c.deliveredAt],
      ['finished', c.completedAt],
    ] as const;
    for (const [key, at] of times) {
      if (at) items.push({ key, label: intl.formatMessage(m[key]), value: exact(at) });
    }
    if (c.detail) items.push({ key: 'result', label: intl.formatMessage(m.result), value: c.detail });
  }
  return <KeyValueList variant="facts" className="v2-device-evmore" items={items} />;
}

export function ActivityTab({
  events,
  eventsLoaded,
  commands,
  commandsLoaded,
  now,
}: {
  events: DeviceEvent[];
  eventsLoaded: boolean;
  commands: CommandHistoryItem[];
  commandsLoaded: boolean;
  now: number;
}) {
  const intl = useIntl();
  const titleId = useId();
  const [query, setQuery] = useState('');
  const [kind, setKind] = useState<EventKind | ''>('');
  const [shown, setShown] = useState(EVENTS_PAGE);
  // Search and filter work on what is loaded: the label and detail as shown, and the raw type.
  const q = query.trim().toLowerCase();
  const rows = events
    .map((e) => ({ e, label: eventLabel(intl, e.type), detail: eventDetail(e, { commands }) }))
    .filter(({ e }) => !kind || eventInKind(e, kind))
    .filter(({ e, label, detail }) => !q || [label, detail, e.type].some((t) => t?.toLowerCase().includes(q)));
  const filtered = !!(q || kind);
  return (
    <>
      <Card padding="list" clip aria-labelledby={titleId}>
        <CardHeader
          inset
          title="Events"
          titleId={titleId}
          actions={
            !events.length ? null : filtered ? (
              <span className="v2-device-meta">
                {intl.formatMessage(eventsMatching, { shown: rows.length, total: events.length })}
              </span>
            ) : (
              <span className="v2-device-meta">{events.length} event{events.length === 1 ? '' : 's'}</span>
            )
          }
        />
        {events.length ? (
          <div className="v2-device-apps__body">
            <div className="v2-device-apps__tools">
              <SearchInput
                className="v2-device-apps__search"
                aria-label={intl.formatMessage(eventMessages.search)}
                placeholder={intl.formatMessage(eventMessages.searchHint)}
                value={query}
                onChange={(v) => {
                  setQuery(v);
                  setShown(EVENTS_PAGE);
                }}
              />
              <Select
                size="sm"
                aria-label={intl.formatMessage(eventMessages.kind)}
                value={kind}
                onChange={(e) => {
                  setKind(e.target.value as EventKind | '');
                  setShown(EVENTS_PAGE);
                }}
              >
                {(['', 'problems', 'apps', 'kiosk', 'power', 'commands'] as const).map((k) => (
                  <option key={k} value={k}>
                    {intl.formatMessage(eventKindLabels[k || 'all'])}
                  </option>
                ))}
              </Select>
            </div>
          </div>
        ) : null}
        {!eventsLoaded && !events.length ? (
          <SkeletonRows compact count={4} label="Loading events" />
        ) : rows.length ? (
          <>
            <ActivityList aria-label="Device events">
              {rows.slice(0, shown).map(({ e, label, detail }) => (
                <ActivityRow
                  key={e.id}
                  icon={<EventIcon type={e.type} />}
                  tone={eventTone(e.type)}
                  who={label}
                  what={detail ? <span className="v2-device-evdetail">{detail}</span> : ''}
                  when={<RelativeTime value={e.ts} />}
                  more={<EventMore event={e} commands={commands} />}
                />
              ))}
            </ActivityList>
            {rows.length > shown ? <ShowMore onClick={() => setShown((n) => n + EVENTS_PAGE)} /> : null}
            {events.length >= EVENTS_LIMIT && rows.length <= shown ? (
              <p className="v2-device-meta v2-device-evnewest">
                {intl.formatMessage(eventsNewest, { count: events.length })}
              </p>
            ) : null}
          </>
        ) : events.length ? (
          <p className="v2-device-meta v2-device-evnewest" role="status">
            {intl.formatMessage(eventMessages.noMatch)}
          </p>
        ) : (
          <div className="v2-device-cmds__empty">
            <EmptyState bare icon={<IconHistory />} title="No events yet">
              Boots, app installs, network changes and low battery show up here.
            </EmptyState>
          </div>
        )}
      </Card>
      <CommandsCard title="Commands" items={commands} now={now} loaded={commandsLoaded} />
    </>
  );
}

/* ===============================================================================================================
   Location history (classic LocationPanel)
   =============================================================================================================== */

/** The Location tab's saved look: the map's tiles greyed (the default) or in OpenStreetMap's colours. */
type MapBase = 'muted' | 'standard';
const locationMessages = defineMessages({
  muted: { id: 'device.location.tilesMuted', defaultMessage: 'Muted' },
  standard: { id: 'device.location.tilesStandard', defaultMessage: 'Standard' },
  tiles: { id: 'device.location.tiles', defaultMessage: 'Map tiles' },
});
const listMessages = defineMessages<{ title: { count: number } }>({
  title: { id: 'device.location.list', defaultMessage: 'Locations ({count})' },
});
const parseLocationView = (raw: unknown): { base: MapBase } => ({
  base: field(raw, 'base') === 'standard' ? 'standard' : 'muted',
});

export function LocationTab({
  fixes,
  error,
  doNotTrack,
  onRefresh,
  refreshing,
  range,
  onRangeChange,
}: {
  fixes: LocationFix[] | null;
  error: string | null;
  doNotTrack: boolean | null;
  /** Loads the fixes again: the error's Retry (a check-in reloads them on its own). */
  onRefresh: () => void;
  refreshing: boolean;
  /** Hours back from now; 0 is All. */
  range: number;
  onRangeChange: (hours: number) => void;
}) {
  const intl = useIntl();
  const titleId = useId();
  const listId = useId();
  const inRange = rangePhrase(range);
  const [view, setView] = useSavedView('device-location', parseLocationView);
  const map = fixes && fixes.length > 0;
  return (
    <Card aria-labelledby={titleId} gap={16} className="v2-device-loc">
      {/* No Refresh: the fixes reload on every check-in. The title and the range share a line, the count runs under the
          title, and the map's tiles switch under the range. */}
      <CardHeader
        className="v2-device-loc__head"
        title="Location history"
        titleId={titleId}
        subtitle={
          fixes ? (
            <>
              {fixesCount(fixes.length, range)}
              {fixes[0] ? (
                <>
                  {' · latest '}
                  <RelativeTime value={fixes[0].capturedAt} />
                </>
              ) : null}
            </>
          ) : undefined
        }
        actions={
          <>
            <Segmented size="sm" aria-label="Time range" options={LOCATION_RANGES} value={range} onChange={onRangeChange} />
            {map ? (
              <Segmented
                size="sm"
                aria-label={intl.formatMessage(locationMessages.tiles)}
                options={[
                  { value: 'muted', label: intl.formatMessage(locationMessages.muted) },
                  { value: 'standard', label: intl.formatMessage(locationMessages.standard) },
                ]}
                value={view.base}
                onChange={(v) => setView({ base: v as MapBase })}
              />
            ) : null}
          </>
        }
      />
      {error ? <ErrorState thing="the location history" detail={error} onRetry={onRefresh} retrying={refreshing} /> : null}
      {doNotTrack ? (
        <Callout tone="info" icon={<IconInfo />}>
          {DO_NOT_TRACK_HINT}
          {fixes && fixes.length > 0 ? ' The fixes below were reported before tracking was turned off.' : ''}
        </Callout>
      ) : null}
      {!fixes && !error ? (
        <div role="status">
          <span className="v2-visually-hidden">Loading the location history</span>
          <Skeleton className="v2-device-loc__skel" />
        </div>
      ) : null}
      {fixes && fixes.length === 0 && inRange ? (
        <EmptyState bare icon={<IconPin />} title={`No location in ${inRange}`}>
          Pick a longer range, or All.
        </EmptyState>
      ) : null}
      {fixes && fixes.length === 0 && !inRange && !doNotTrack ? (
        <EmptyState bare icon={<IconPin />} title="No location reported yet">
          Wake the device, or switch it to Accurate location mode.
        </EmptyState>
      ) : null}
      {map ? (
        // The map's marks open their details on a pointer only; the same fixes as text beside it, for keyboards and
        // screen readers (2.1.1, 1.1.1). From 1100 px the list sits beside the map, as tall as it, and scrolls.
        <div className="v2-device-loc__body">
          <LocationMap
            fixes={fixes}
            fitKey={range}
            muted={view.base === 'muted'}
            label={`Map of the device’s ${inRange ? `locations in ${inRange}` : 'recent locations'}`}
          />
          <section className="v2-device-loclist" aria-labelledby={listId}>
            <h3 id={listId} className="v2-eyebrow">
              <FormattedMessage {...listMessages.title} values={{ count: fixes.length }} />
            </h3>
            {/* Focusable: it scrolls, and a keyboard must reach every fix (2.1.1). */}
            <ol tabIndex={0} aria-labelledby={listId}>
              {fixes.map((f, i) => (
                <li key={f.id ?? f.capturedAt} className={i === 0 ? 'is-latest' : undefined}>
                  <span className="v2-device-loclist__mark" aria-hidden="true" />
                  <span className="v2-device-loclist__when">{fmtDateTime(f.capturedAt)}</span>
                  <span className="v2-device-loclist__meta">
                    {[
                      f.accuracy != null ? `±${Math.round(f.accuracy)} m` : null,
                      f.provider || null,
                      i === 0 ? 'Latest' : i === fixes.length - 1 ? 'Oldest' : null,
                    ]
                      .filter(Boolean)
                      .join(' · ') || DASH}
                  </span>
                </li>
              ))}
            </ol>
          </section>
        </div>
      ) : null}
    </Card>
  );
}
