import { useId, useState, type KeyboardEvent, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type IntlShape, type MessageDescriptor } from 'react-intl';
import type { CommandHistoryItem } from '../api/commands';
import type { DeviceEvent } from '../api/events';
import type { LocationFix } from '../api/deviceLocations';
import type { TelemetrySnapshot } from '../api/telemetry';
import { DO_NOT_TRACK_HINT } from '../api/locationTracking';
import { fmtCoords, fmtDateTime } from '../ui/format';
import {
  ActivityList,
  ActivityRow,
  Badge,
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
  IconChevronDown,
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
  Segmented,
  Tooltip,
  type KeyValueItem,
} from '../ui';
import { CommandsCard } from './DeviceDetailControl';
import { SIM_MESSAGES, simInventoryItems } from '../ext/core/simInventory';
import { LocationMap } from '../ui/LocationMap';
import { field, useSavedView } from '../data/useSavedView';
import { eventDetail, eventLabel } from '../data/deviceActivity';
import { setupWaitMessages } from '../data/kiosk';
import {
  formatDnsServers,
  macRandomizationLabel,
  NETWORK_TELEMETRY_LABELS,
  nonBlankString,
  normalizeMac,
  wifiBandFrequency,
  wifiSecurityLabel,
  wifiStandardLabel,
} from '../data/networkTelemetry';
import {
  DASH,
  capitalise,
  eventTone,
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
  validTime,
} from './deviceDetailFormat';
import { patchStaleness, type PatchStalenessLevel } from '../data/systemUpdatePolicy';

/* ===============================================================================================================
   Telemetry: every key the agent reports, grouped and formatted; unknown keys listed raw so nothing is lost.
   =============================================================================================================== */

type Section = 'hardware' | 'dynamic' | 'security' | 'identity' | 'top';
type Snap = Record<Section, Record<string, unknown>> & { waitsForSetup?: boolean }; // the page's, as for its rail

interface RowSpec {
  key?: string;
  label: string | MessageDescriptor;
  /** Keys this row reads (consumed, so they don't reappear under Other). */
  keys: Array<[Section, string]>;
  render: (s: Snap, intl: IntlShape) => ReactNode | undefined;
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

const securityUpdateMessages = defineMessages({
  patchCurrent: { id: 'device.telemetry.patchStaleness.current', defaultMessage: 'Current' },
  patchStale: { id: 'device.telemetry.patchStaleness.stale', defaultMessage: 'Stale' },
  patchOverdue: { id: 'device.telemetry.patchStaleness.overdue', defaultMessage: 'Overdue' },
  systemUpdateLabel: { id: 'device.telemetry.systemUpdate.label', defaultMessage: 'System update' },
  systemUpdateNone: { id: 'device.telemetry.systemUpdate.none', defaultMessage: 'None reported' },
  passwordComplianceLabel: { id: 'device.telemetry.passwordCompliance.label', defaultMessage: 'Passcode compliance' },
  passwordCompliant: { id: 'device.telemetry.passwordCompliance.compliant', defaultMessage: 'Meets policy' },
  passwordCompliantTip: {
    id: 'device.telemetry.passwordCompliance.compliantTip',
    defaultMessage: 'Device meets the active passcode policy.',
  },
  passwordNonCompliant: {
    id: 'device.telemetry.passwordCompliance.nonCompliant',
    defaultMessage: 'Does not meet policy',
  },
  passwordNonCompliantTip: {
    id: 'device.telemetry.passwordCompliance.nonCompliantTip',
    defaultMessage: 'Device does not meet the active passcode policy.',
  },
});

const PATCH_STALENESS_LABEL: Record<PatchStalenessLevel, MessageDescriptor> = {
  current: securityUpdateMessages.patchCurrent,
  stale: securityUpdateMessages.patchStale,
  overdue: securityUpdateMessages.patchOverdue,
};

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
      {
        key: 'vpnActive',
        label: NETWORK_TELEMETRY_LABELS.vpn,
        keys: [['dynamic', 'vpnActive']],
        render: (s, intl) =>
          s.dynamic.vpnActive === true
            ? intl.formatMessage(NETWORK_TELEMETRY_LABELS.vpnActive)
            : s.dynamic.vpnActive === false
              ? intl.formatMessage(NETWORK_TELEMETRY_LABELS.vpnOff)
              : undefined,
      },
      { label: 'Wi-Fi network', keys: [['dynamic', 'wifiSsid']], render: (s) => str(s.dynamic.wifiSsid) },
      { label: 'Access point', keys: [['dynamic', 'wifiBssid']], render: (s) => normalizeMac(s.dynamic.wifiBssid), mono: true },
      {
        key: 'wifiMac',
        label: NETWORK_TELEMETRY_LABELS.wifiMac,
        keys: [['identity', 'wifiMac']],
        render: (s) => normalizeMac(s.identity.wifiMac),
        mono: true,
      },
      {
        key: 'wifiRandomizedMac',
        label: NETWORK_TELEMETRY_LABELS.wifiRandomizedMac,
        keys: [['dynamic', 'wifiRandomizedMac']],
        render: (s) => normalizeMac(s.dynamic.wifiRandomizedMac),
        mono: true,
      },
      {
        key: 'wifiMacRandomization',
        label: NETWORK_TELEMETRY_LABELS.wifiMacRandomization,
        keys: [['dynamic', 'wifiMacRandomization']],
        render: (s, intl) => macRandomizationLabel(nonBlankString(s.dynamic.wifiMacRandomization), intl),
      },
      {
        key: 'wifiBand',
        label: NETWORK_TELEMETRY_LABELS.wifiBand,
        keys: [['dynamic', 'wifiFrequencyMhz']],
        render: (s) => wifiBandFrequency(teleNum(s.dynamic.wifiFrequencyMhz)),
      },
      {
        key: 'wifiStandard',
        label: NETWORK_TELEMETRY_LABELS.wifiStandard,
        keys: [['dynamic', 'wifiStandard']],
        render: (s, intl) => wifiStandardLabel(nonBlankString(s.dynamic.wifiStandard), intl),
      },
      {
        key: 'wifiSecurity',
        label: NETWORK_TELEMETRY_LABELS.wifiSecurity,
        keys: [['dynamic', 'wifiSecurityType']],
        render: (s, intl) => wifiSecurityLabel(nonBlankString(s.dynamic.wifiSecurityType), intl),
      },
      { label: 'Wi-Fi signal', keys: [['dynamic', 'wifiRssi']], render: (s) => (teleNum(s.dynamic.wifiRssi) != null ? `${s.dynamic.wifiRssi} dBm` : undefined) },
      { label: 'Link speed', keys: [['dynamic', 'wifiLinkSpeedMbps']], render: (s) => (teleNum(s.dynamic.wifiLinkSpeedMbps) != null ? `${s.dynamic.wifiLinkSpeedMbps} Mbps` : undefined) },
      { label: 'Local IP', keys: [['dynamic', 'ipAddress']], render: (s) => str(s.dynamic.ipAddress), mono: true },
      {
        key: 'ipv6Address',
        label: NETWORK_TELEMETRY_LABELS.ipv6,
        keys: [['dynamic', 'ipv6Address']],
        render: (s) => nonBlankString(s.dynamic.ipv6Address),
        mono: true,
      },
      {
        key: 'gateway',
        label: NETWORK_TELEMETRY_LABELS.gateway,
        keys: [['dynamic', 'gateway']],
        render: (s) => nonBlankString(s.dynamic.gateway),
        mono: true,
      },
      {
        key: 'dnsServers',
        label: NETWORK_TELEMETRY_LABELS.dns,
        keys: [['dynamic', 'dnsServers']],
        render: (s) => formatDnsServers(s.dynamic.dnsServers),
        mono: true,
      },
      { label: 'Public IP', keys: [['top', 'publicIp']], render: (s) => str(s.top.publicIp), mono: true },
      { label: 'Mobile operator', keys: [['dynamic', 'cellularOperator']], render: (s) => str(s.dynamic.cellularOperator) },
      {
        key: 'cellularNetworkType',
        label: NETWORK_TELEMETRY_LABELS.cellularNetwork,
        keys: [['dynamic', 'cellularNetworkType']],
        render: (s) => nonBlankString(s.dynamic.cellularNetworkType),
      },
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
          const bits = [fmtCoords(l)];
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
      {
        key: 'passwordCompliant',
        label: securityUpdateMessages.passwordComplianceLabel,
        keys: [['security', 'passwordCompliant']],
        render: (s, intl) => {
          const compliant = s.security.passwordCompliant;
          if (compliant === true) {
            return (
              <Tooltip content={intl.formatMessage(securityUpdateMessages.passwordCompliantTip)}>
                <span>
                  <Badge size="xs" tone="ok">
                    {intl.formatMessage(securityUpdateMessages.passwordCompliant)}
                  </Badge>
                </span>
              </Tooltip>
            );
          }
          if (compliant === false) {
            return (
              <Tooltip content={intl.formatMessage(securityUpdateMessages.passwordNonCompliantTip)}>
                <span>
                  <Badge size="xs" tone="warn">
                    {intl.formatMessage(securityUpdateMessages.passwordNonCompliant)}
                  </Badge>
                </span>
              </Tooltip>
            );
          }
          return undefined;
        },
      },
      { label: 'USB debugging', keys: [['security', 'adbEnabled']], render: (s) => yesNo(s.security.adbEnabled, 'On', 'Off') },
      { label: 'Developer options', keys: [['security', 'devOptionsEnabled']], render: (s) => yesNo(s.security.devOptionsEnabled, 'On', 'Off') },
      { label: 'Unknown sources', keys: [['security', 'unknownSourcesAllowed']], render: (s) => yesNo(s.security.unknownSourcesAllowed, 'Allowed', 'Blocked') },
      {
        label: 'Patch age',
        keys: [['security', 'patchAgeDays']],
        render: (s, intl) => {
          const days = teleNum(s.security.patchAgeDays);
          if (days == null) return undefined;
          const staleness = patchStaleness(days);
          return (
            <span className="v2-device-tele__patch">
              <span>
                <FormattedMessage
                  id="device.telemetry.patchAgeDays"
                  defaultMessage="{days, plural, one {# day} other {# days}}"
                  values={{ days }}
                />
              </span>
              {staleness ? (
                <Badge size="xs" tone={staleness.tone}>
                  {intl.formatMessage(PATCH_STALENESS_LABEL[staleness.level])}
                </Badge>
              ) : null}
            </span>
          );
        },
      },
      {
        key: 'pendingSystemUpdate',
        label: securityUpdateMessages.systemUpdateLabel,
        keys: [
          ['security', 'pendingSystemUpdateAt'],
          ['security', 'pendingSystemUpdateSecurityPatch'],
        ],
        render: (s, intl) => {
          const ts = validTime(s.security.pendingSystemUpdateAt);
          if (ts == null) return intl.formatMessage(securityUpdateMessages.systemUpdateNone);
          const isSecurityPatch = s.security.pendingSystemUpdateSecurityPatch === true;
          const when = <RelativeTime value={ts} style="short" />;
          return isSecurityPatch ? (
            <FormattedMessage
              id="device.telemetry.systemUpdate.waitingSecurityPatch"
              defaultMessage="Pending, received {when} (security patch)"
              values={{ when }}
            />
          ) : (
            <FormattedMessage
              id="device.telemetry.systemUpdate.waiting"
              defaultMessage="Pending, received {when}"
              values={{ when }}
            />
          );
        },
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

function telemetryGroups(
  t: TelemetrySnapshot,
  intl: IntlShape,
  waitsForSetup: boolean | undefined,
  simTitle: string,
): Array<{ title: string; items: KeyValueItem[] }> {
  const top = teleObj(t);
  const s: Snap = {
    hardware: teleObj(top.hardware),
    dynamic: teleObj(top.dynamic),
    security: teleObj(top.security),
    identity: teleObj(top.identity),
    top,
    waitsForSetup,
  };
  const used = new Set<string>(['identity.simSubscriptions']);
  const out: Array<{ title: string; items: KeyValueItem[] }> = [];
  for (const g of GROUPS) {
    const items: KeyValueItem[] = [];
    for (const r of g.rows) {
      const present = r.keys.some(([sec, k]) => k in s[sec]);
      r.keys.forEach(([sec, k]) => used.add(`${sec}.${k}`));
      if (!present) continue;
      const v = r.render(s, intl);
      const label = typeof r.label === 'string' ? r.label : intl.formatMessage(r.label);
      items.push({ key: r.key ?? label, label, value: v ?? DASH, mono: r.mono && v != null });
    }
    if (items.length) out.push({ title: g.title, items });
  }
  const simItems = simInventoryItems(s.identity.simSubscriptions);
  if (simItems.length) out.push({ title: simTitle, items: simItems });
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
  const intl = useIntl();
  if (!telemetry) {
    if (!loaded) {
      return (
        <Grid stretch aria-busy="true">
          {[6, 6, 6, 6].map((span, i) => (
            <GridCell key={i} span={span as 6}>
              <Card>
                <SkeletonFacts count={i === 0 ? 8 : 4} label={i === 0 ? 'Loading telemetry' : undefined} />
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
  const layout = telemetryLayout(telemetryGroups(telemetry, intl, waitsForSetup, intl.formatMessage(SIM_MESSAGES.title)));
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
    case 'privateDnsFallback':
      return <IconAlert size={15} />;
    case 'kioskExit':
      return <IconExitKiosk size={15} />;
    case 'kioskReturn':
      return <IconEnterKiosk size={15} />;
    default:
      return <IconInfo size={15} />;
  }
}

export function ActivityTab({
  events,
  eventsLoaded,
  commands,
  commandsLoaded,
  now,
  busy,
  scanning,
  onCancel,
  onResend,
  onRetry,
}: {
  events: DeviceEvent[];
  eventsLoaded: boolean;
  commands: CommandHistoryItem[];
  commandsLoaded: boolean;
  now: number;
  busy?: boolean;
  scanning?: boolean;
  onCancel?: (cmd: CommandHistoryItem) => Promise<void>;
  onResend?: (cmd: CommandHistoryItem) => void;
  onRetry?: () => void;
}) {
  const intl = useIntl();
  const titleId = useId();
  return (
    <>
      <Card padding="list" clip aria-labelledby={titleId}>
        <CardHeader
          inset
          title="Events"
          titleId={titleId}
          actions={events.length ? <span className="v2-device-meta">{events.length} event{events.length === 1 ? '' : 's'}</span> : null}
        />
        {!eventsLoaded && !events.length ? (
          <SkeletonRows compact count={4} label="Loading events" />
        ) : events.length ? (
          <ActivityList aria-label="Device events">
            {events.map((e) => {
              const detail = eventDetail(intl, e, { commands });
              return (
                <ActivityRow
                  key={e.id}
                  icon={<EventIcon type={e.type} />}
                  tone={eventTone(e.type)}
                  who={eventLabel(intl, e.type)}
                  what={detail ? <span className="v2-device-evdetail">{detail}</span> : ''}
                  when={<RelativeTime value={e.ts} />}
                />
              );
            })}
          </ActivityList>
        ) : (
          <div className="v2-device-cmds__empty">
            <EmptyState bare icon={<IconHistory />} title="No events yet">
              Boots, app installs, network changes and low battery show up here.
            </EmptyState>
          </div>
        )}
      </Card>
      <CommandsCard
        title="Commands"
        items={commands}
        now={now}
        loaded={commandsLoaded}
        busy={busy}
        scanning={scanning}
        onCancel={onCancel}
        onResend={onResend}
        onRetry={onRetry}
      />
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
const coordsMessage = defineMessages({
  label: { id: 'device.location.coordinates', defaultMessage: 'Coordinates' },
});
const parseLocationView = (raw: unknown): { base: MapBase } => ({
  base: field(raw, 'base') === 'standard' ? 'standard' : 'muted',
});

const fixKey = (f: LocationFix) => f.id ?? f.capturedAt;

/**
 * Every fix, newest first; picking a row shows its coordinates under it. Up to 500 rows, so they share one tab stop:
 * the arrow keys, Home and End move between them.
 */
function LocationList({ fixes, labelledBy }: { fixes: LocationFix[]; labelledBy: string }) {
  const [picked, setPicked] = useState<number | null>(null);
  const [focused, setFocused] = useState<number | null>(null);
  const stop = fixes.some((f) => fixKey(f) === focused) ? focused : fixKey(fixes[0]);
  const onKeyDown = (e: KeyboardEvent<HTMLOListElement>) => {
    const rows = [...e.currentTarget.querySelectorAll('button')];
    const at = rows.findIndex((r) => r === document.activeElement);
    const to = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: rows.length - 1 }[e.key];
    if (to === undefined) return;
    e.preventDefault();
    rows[Math.min(Math.max(to, 0), rows.length - 1)].focus();
  };
  return (
    // Focusable: it scrolls, and a keyboard must reach every fix (2.1.1).
    <ol tabIndex={0} aria-labelledby={labelledBy} onKeyDown={onKeyDown}>
      {fixes.map((f, i) => {
        const key = fixKey(f);
        const open = key === picked;
        return (
          <li key={key} className={i === 0 ? 'is-latest' : undefined}>
            <span className="v2-device-loclist__mark" aria-hidden="true" />
            <button
              type="button"
              className="v2-device-loclist__row"
              aria-expanded={open}
              tabIndex={key === stop ? 0 : -1}
              onFocus={() => setFocused(key)}
              onClick={() => setPicked(open ? null : key)}
            >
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
              <IconChevronDown />
            </button>
            {open ? (
              <span className="v2-device-loclist__coords">
                <span className="v2-visually-hidden">
                  <FormattedMessage {...coordsMessage.label} />{' '}
                </span>
                {fmtCoords(f)}
              </span>
            ) : null}
          </li>
        );
      })}
    </ol>
  );
}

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
            <Segmented
              size="sm"
              aria-label="Time range"
              options={LOCATION_RANGES.map((r) => ({ value: r.value, label: intl.formatMessage(r.label) }))}
              value={range}
              onChange={onRangeChange}
            />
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
            <LocationList fixes={fixes} labelledBy={listId} />
          </section>
        </div>
      ) : null}
    </Card>
  );
}
