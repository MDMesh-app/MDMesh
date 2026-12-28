// Pure client-side CSV formatter for the fleet device list (zero React or DOM imports).
import type { DeviceView } from '../api/devices';
import { toCsv } from '../ui/csv';

/** DeviceView plus forward-compatible optional fields populated by newer server releases. */
export type DeviceCsvRow = DeviceView & {
  /** When Lost Mode was enabled, ms since epoch; absent when not lost. */
  lostAt?: number | null;
};

export interface DevicesCsvOptions {
  configurations: Readonly<Record<string, { name: string }>>;
  statusOf: (device: DeviceView) => string;
}

export const DEVICES_CSV_HEADERS = [
  'number',
  'description',
  'status',
  'configuration',
  'androidVersion',
  'agentVersion',
  'serial',
  'imei',
  'phone',
  'publicIp',
  'kioskMode',
  'mdmMode',
  'enrolledAt',
  'lastSeenAt',
  'wipedAt',
  'lostAt',
  'hardwareId',
  'custom1',
  'custom2',
  'custom3',
] as const;

function isoTimestamp(ts: number | null | undefined): string {
  if (typeof ts !== 'number' || !Number.isFinite(ts) || ts <= 0) return '';
  const date = new Date(ts);
  return Number.isNaN(date.getTime()) ? '' : date.toISOString();
}

function deviceImei(d: DeviceCsvRow): string {
  const reported = d.reportedImeis?.map((v) => v.trim()).filter(Boolean);
  if (reported && reported.length > 0) return reported.join('; ');
  return d.imei?.trim() || d.info?.imei?.trim() || '';
}

function configurationName(d: DeviceCsvRow, configurations: Readonly<Record<string, { name: string }>>): string {
  if (d.configurationId == null) return '';
  return configurations[String(d.configurationId)]?.name ?? '';
}

/** Formats the given devices into an RFC 4180 CSV string with formula-injection neutralization. */
export function devicesCsv(devices: readonly DeviceCsvRow[], { configurations, statusOf }: DevicesCsvOptions): string {
  return toCsv(
    DEVICES_CSV_HEADERS,
    devices.map((d) => [
      d.number,
      d.description ?? '',
      statusOf(d),
      configurationName(d, configurations),
      d.androidVersion ?? '',
      d.agentVersion ?? '',
      d.serial ?? '',
      deviceImei(d),
      d.phone ?? '',
      d.publicIp ?? '',
      d.kioskMode,
      d.mdmMode,
      isoTimestamp(d.enrollTime),
      isoTimestamp(d.lastUpdate),
      isoTimestamp(d.wipedAt),
      isoTimestamp(d.lostAt),
      d.hardwareId ?? '',
      d.custom1 ?? '',
      d.custom2 ?? '',
      d.custom3 ?? '',
    ]),
  );
}
