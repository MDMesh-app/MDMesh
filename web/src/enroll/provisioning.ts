// Builds the Android QR provisioning payload for the MDMesh agent. Crucially it carries the
// SERVER_URL extra, so one prebuilt APK works for any deployment (the agent reads it at enrollment).
//
// Deploy-specific values default to the shipped debug build and can be overridden at web-build time:
//   VITE_AGENT_PACKAGE     applicationId of the distributed APK (default com.mdmesh.agent.debug)
//   VITE_AGENT_CHECKSUM    PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM of the signing cert
//   VITE_AGENT_APK_URL     where the APK is hosted (default <origin>/files/agent.apk)

import { wifiProblem } from './checks';

const env = import.meta.env as Record<string, string | undefined>;

const AGENT_PACKAGE = env.VITE_AGENT_PACKAGE || 'com.mdmesh.agent.debug';
const ADMIN_COMPONENT = `${AGENT_PACKAGE}/com.mdmesh.agent.admin.AdminReceiver`;
const SIGNATURE_CHECKSUM = env.VITE_AGENT_CHECKSUM || 'YMEWhg_-ydciRFgtdOZbQ-W_aPPz7orHKuqfn13Ujaw';

/** Android applicationId of the agent build this console targets (release or debug). */
export function agentPackage(): string {
  return AGENT_PACKAGE;
}

/** Server origin — same-origin in production (Caddy serves the SPA and proxies the API). */
export function serverBaseUrl(): string {
  return window.location.origin;
}

export function agentApkUrl(): string {
  // VITE_AGENT_APK_URL may be absolute (https://…) or origin-relative (/update/agent.apk → resolved
  // against this deployment's origin). Release builds set it to the supervisor's verified APK mirror.
  const u = env.VITE_AGENT_APK_URL;
  if (u) return u.startsWith('/') ? `${serverBaseUrl()}${u}` : u;
  return `${serverBaseUrl()}/files/agent.apk`;
}

export type WifiSecurity = 'WPA' | 'WEP' | 'NONE' | 'EAP';
/** Optional Wi-Fi to bake into the QR so the device joins it DURING provisioning (before it downloads
 *  the agent). The password is embedded in the QR in plaintext — that's inherent to Android QR Wi-Fi. */
export interface WifiConfig {
  ssid: string;
  password?: string;
  security?: WifiSecurity;
}

/**
 * Entries the configuration's Extra QR parameters can never replace: they say which agent is installed, where from,
 * how it is verified, and which server and token it enrolls with.
 */
const PROTECTED_QR_KEYS: ReadonlySet<string> = new Set([
  'android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME',
  'android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM',
  'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM',
  'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION',
  'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_NAME',
  'android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE',
  // MDMesh's own defaults: system apps stay enabled (the Play Store among them) and setup doesn't stop to encrypt.
  'android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED',
  'android.app.extra.PROVISIONING_SKIP_ENCRYPTION',
]);
/** Protected by family too: every entry about the agent's package, and about a device management role holder's. */
const PROTECTED_QR_PREFIXES = ['android.app.extra.PROVISIONING_DEVICE_ADMIN_', 'android.app.extra.PROVISIONING_ROLE_HOLDER_'];
const isProtected = (key: string) => PROTECTED_QR_KEYS.has(key) || PROTECTED_QR_PREFIXES.some((p) => key.startsWith(p));

/** The configuration's Extra QR parameters, read: the entries to add, or why they can't be. */
export interface ExtraQrParameters {
  entries: Record<string, unknown>;
  /** Protected entries that were left out (see PROTECTED_QR_KEYS and PROTECTED_QR_PREFIXES). */
  ignored: string[];
  /** True when the text can't be read as one JSON object (or its members): nothing is added then. */
  error: boolean;
}

/**
 * Reads a configuration's Extra QR parameters (`qrParameters`). Two forms are accepted: a JSON object (the stored
 * form, see storedQrParameters), or its members without the braces, one or more per line, as Headwind's field took
 * them, e.g.
 *
 *     "android.app.extra.PROVISIONING_LOCALE": "fr_FR",
 *     "android.app.extra.PROVISIONING_TIME_ZONE": "Europe/Paris"
 *
 * A trailing comma is allowed. Empty or blank text adds nothing.
 */
export function parseExtraQrParameters(text: unknown): ExtraQrParameters {
  const read = readQrParameters(text);
  if ('error' in read) return { entries: {}, ignored: [], error: true };
  const entries: Record<string, unknown> = Object.create(null);
  const ignored: string[] = [];
  for (const [key, value] of Object.entries(read.entries)) {
    if (isProtected(key)) ignored.push(key);
    else entries[key] = value;
  }
  return { entries, ignored, error: false };
}

/** A number JSON carries exactly: in range, and not a whole number past 2^53 (JSON.parse rounds those). */
const exactNumber = (v: number) => Number.isFinite(v) && (!Number.isInteger(v) || Number.isSafeInteger(v));

/** Every entry of a configuration's Extra QR parameters, protected ones included, or an error when it can't be read. */
function readQrParameters(text: unknown): { entries: Record<string, unknown> } | { error: true } {
  if (typeof text !== 'string' || text.trim() === '') return { entries: {} };
  let body = text.trim();
  if (body.startsWith('{')) body = body.replace(/,\s*}\s*$/, '}');
  else if (!body.startsWith('[')) body = `{${body.replace(/,\s*$/, '')}}`;
  let parsed: unknown;
  try {
    parsed = JSON.parse(body);
  } catch {
    return { error: true };
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { error: true };
  // A number JSON can't carry exactly would be stored as another value than the one typed: not read either.
  if (Object.values(parsed).some((v) => typeof v === 'number' && !exactNumber(v))) return { error: true };
  return { entries: parsed as Record<string, unknown> };
}

/** The entries of a configuration the Enroll page's summary names; the others it counts. */
export interface QrExtrasSummary {
  locale: string | null;
  timeZone: string | null;
  mobileData: boolean;
  hiddenWifi: boolean;
  /** Entries other than those above. */
  others: number;
}

export function summarizeQrExtras(entries: Record<string, unknown>): QrExtrasSummary {
  const p = QR_EXTRA_PREFIX;
  const known = ['LOCALE', 'TIME_ZONE', 'USE_MOBILE_DATA', 'WIFI_HIDDEN'].map((k) => `${p}PROVISIONING_${k}`);
  const text = (k: string) => {
    const v = entries[`${p}PROVISIONING_${k}`];
    return typeof v === 'string' && v ? v : null;
  };
  return {
    locale: text('LOCALE'),
    timeZone: text('TIME_ZONE'),
    mobileData: entries[`${p}PROVISIONING_USE_MOBILE_DATA`] === true,
    hiddenWifi: entries[`${p}PROVISIONING_WIFI_HIDDEN`] === true,
    // Every entry the summary doesn't word still goes in the code: count it (a string "true", LOCALE: true, false).
    others: Object.entries(entries).filter(([k, v]) => {
      if (k === `${p}PROVISIONING_LOCALE` || k === `${p}PROVISIONING_TIME_ZONE`) return !(typeof v === 'string' && v);
      return !known.includes(k) || v !== true;
    }).length,
  };
}

/** The `android.app.extra.` prefix every provisioning entry carries. */
export const QR_EXTRA_PREFIX = 'android.app.extra.';

/**
 * The Extra QR parameters as they are stored: one JSON object, an entry per line. The members form the legacy launcher
 * took is read too, and written back as an object. Empty when there are no entries; null while the text can't be read.
 */
export function storedQrParameters(text: unknown): string | null {
  const read = readQrParameters(text);
  if ('error' in read) return null;
  return Object.keys(read.entries).length ? JSON.stringify(read.entries, null, 2) : '';
}

/**
 * The entries that never go in the code, without their prefix, by reason (see leftOutReason), for the editor. A hidden
 * network isn't one of them: it goes in with the Enroll page's own network.
 */
export function qrParametersLeftOut(text: unknown): Record<LeftOutReason, string[]> {
  const out: Record<LeftOutReason, string[]> = { protected: [], wifi: [], unsupported: [], invalid: [] };
  const read = readQrParameters(text);
  if ('error' in read) return out;
  for (const [key, value] of Object.entries(read.entries)) {
    const why = leftOutReason(key, value, true);
    // Shown without the prefix, except a name that isn't an entry's: in full, since the name is what is wrong.
    if (why) out[why].push(why === 'unsupported' ? key : key.slice(QR_EXTRA_PREFIX.length));
  }
  return out;
}

const WIFI_PREFIX = 'android.app.extra.PROVISIONING_WIFI_';
/**
 * The one Wi-Fi entry a configuration adds, to the page's own network: a hidden network. Wi-Fi is set in the
 * configuration's Enrollment section and on the Enroll page; any other Wi-Fi entry (a network, a password, EAP keys,
 * a proxy) is left out.
 */
const EXTRA_WIFI_KEYS: ReadonlySet<string> = new Set([`${WIFI_PREFIX}HIDDEN`]);

const isBool = (v: unknown) => typeof v === 'boolean';
/** The value of an entry MDMesh doesn't know: text, true/false or a number, the values a QR entry takes. */
const isPlain = (v: unknown) => typeof v === 'string' || typeof v === 'boolean' || (typeof v === 'number' && exactNumber(v));

/**
 * A time zone name of the tz database, as Android takes it, aliases included (UTC, Etc/GMT+1, US/Eastern). Not
 * "Europe/Pariss", and not what the browser alone takes: a bare offset ("+01"), or a name written without its
 * capitals ("europe/paris", "us/eastern"). The browser doesn't give an alias's own spelling, so a slip of case
 * further inside an alias ("US/eastern" is caught, "US/EASTERN" isn't) still passes.
 */
function knownTimeZone(zone: string): boolean {
  // Every part of a tz database name starts with a capital: Europe/Paris, America/Port-au-Prince, Etc/GMT+1, UTC.
  if (!/^[A-Z][^/]*(\/[A-Z][^/]*)*$/.test(zone)) return false;
  try {
    const resolved = new Intl.DateTimeFormat('en-US', { timeZone: zone }).resolvedOptions().timeZone;
    // The browser matches names whatever their case: the same name written differently is a slip, an alias is not.
    return resolved === zone || resolved.toLowerCase() !== zone.toLowerCase();
  } catch {
    return false;
  }
}
const shortText = (max: number, pattern?: RegExp) => (v: unknown) =>
  typeof v === 'string' && v.length > 0 && v.length <= max && (!pattern || pattern.test(v));

/**
 * The provisioning entries MDMesh knows, with the value each takes: a value an entry doesn't take is left out.
 * Any other `android.app.extra.` entry goes in the code as typed when its value is text, a number or true/false
 * (extrasUnchecked): MDMesh can't check it, and the editor and the Enroll page say so.
 */
// A Map, not an object: a typed key such as "constructor" or "__proto__" must not find an inherited member.
const QR_EXTRA_TYPES: ReadonlyMap<string, (v: unknown) => boolean> = new Map<string, (v: unknown) => boolean>([
  // language, language_COUNTRY, with a script (zh_Hans_CN) or a numeric region (es_419).
  ['PROVISIONING_LOCALE', shortText(16, /^[a-z]{2,3}(_[A-Z][a-z]{3})?(_([A-Z]{2}|\d{3}))?$/)],
  ['PROVISIONING_TIME_ZONE', (v) => shortText(64, /^[A-Za-z0-9_+\-/]+$/)(v) && knownTimeZone(v as string)],
  ['PROVISIONING_SKIP_EDUCATION_SCREENS', isBool],
  ['PROVISIONING_USE_MOBILE_DATA', isBool],
  ['PROVISIONING_WIFI_HIDDEN', isBool],
  ['PROVISIONING_ALLOW_OFFLINE', isBool],
  ['PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT', isBool],
  ['PROVISIONING_LOCAL_TIME', (v) => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0],
  ['PROVISIONING_ORGANIZATION_NAME', shortText(100)],
  ['PROVISIONING_SUPPORT_URL', shortText(200, /^https:\/\/\S+$/)],
]);

/** Why an entry stays out of the code (see extrasInCode). */
export type LeftOutReason = 'protected' | 'wifi' | 'unsupported' | 'invalid';

/** Why this entry stays out of the code, or null when it goes in. */
function leftOutReason(key: string, value: unknown, joinsWifi: boolean): LeftOutReason | null {
  if (isProtected(key)) return 'protected';
  if (key.startsWith(WIFI_PREFIX) && (!joinsWifi || !EXTRA_WIFI_KEYS.has(key))) return 'wifi';
  // Android reads only entries named `android.app.extra.NAME`, in capitals: any other name is a slip (the prefix left
  // off, a space, another case), and would only take room in the code.
  const name = key.startsWith(QR_EXTRA_PREFIX) ? key.slice(QR_EXTRA_PREFIX.length) : '';
  if (!/^[A-Z][A-Z0-9_]*$/.test(name)) return 'unsupported';
  const check = QR_EXTRA_TYPES.get(name) ?? isPlain;
  return check(value) ? null : 'invalid';
}

/** The entries that go in the code without a check, because MDMesh doesn't know them (see QR_EXTRA_TYPES). */
export function extrasUnchecked(extras: Record<string, unknown>, joinsWifi: boolean): string[] {
  return Object.keys(extrasInCode(extras, joinsWifi)).filter((k) => !QR_EXTRA_TYPES.has(k.slice(QR_EXTRA_PREFIX.length)));
}

/**
 * The configuration's entries that go in the code: the ones QR_EXTRA_TYPES lists with a value they take, and any
 * other `android.app.extra.` entry with a plain value. Protected entries never do, and Wi-Fi is set in the
 * configuration's Enrollment section and on the Enroll page, so the one Wi-Fi entry that goes in, a hidden network,
 * goes only with the page's own network (`joinsWifi`).
 */
export function extrasInCode(extras: Record<string, unknown>, joinsWifi: boolean): Record<string, unknown> {
  const out: Record<string, unknown> = Object.create(null);
  for (const [key, value] of Object.entries(extras)) if (!leftOutReason(key, value, joinsWifi)) out[key] = value;
  return out;
}

/** The configuration's entries extrasInCode leaves out (protected ones aside), by reason, for the Enroll page. */
export function extrasLeftOut(extras: Record<string, unknown>, joinsWifi: boolean): Record<'wifi' | 'unsupported' | 'invalid', string[]> {
  const out = { wifi: [] as string[], unsupported: [] as string[], invalid: [] as string[] };
  for (const [key, value] of Object.entries(extras)) {
    const why = leftOutReason(key, value, joinsWifi);
    if (why && why !== 'protected') out[why].push(key);
  }
  return out;
}

/**
 * The provisioning JSON a fresh device scans (6-tap → QR scanner). Pass `wifi` to pre-connect it, and `extras` (from
 * {@link parseExtraQrParameters}) for the configuration's own entries: only the ones {@link extrasInCode} keeps are
 * added. None replaces an entry set here, and the only Wi-Fi comes from `wifi`.
 */
export function buildProvisioningPayload(token: string, wifi?: WifiConfig, extras?: Record<string, unknown>): string {
  const payload: Record<string, unknown> = {
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME': ADMIN_COMPONENT,
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM': SIGNATURE_CHECKSUM,
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION': agentApkUrl(),
    'android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE': {
      'com.mdmesh.ENROLL_TOKEN': token,
      'com.mdmesh.SERVER_URL': serverBaseUrl(),
    },
    'android.app.extra.PROVISIONING_SKIP_ENCRYPTION': true,
    'android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED': true,
  };
  const ssid = wifi?.ssid?.trim();
  // A network the device can't join (no password, EAP) would stop setup at the Wi-Fi step: left out instead, the
  // device asks for Wi-Fi on its screen. The Enroll page says why (enroll/checks.ts).
  const joinsWifi = !!ssid && !wifiProblem(wifi);
  Object.assign(payload, extrasInCode(extras ?? {}, joinsWifi));
  if (joinsWifi) {
    const security: WifiSecurity = wifi?.security ?? (wifi?.password ? 'WPA' : 'NONE');
    payload['android.app.extra.PROVISIONING_WIFI_SSID'] = ssid;
    payload['android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE'] = security;
    if (security !== 'NONE' && wifi?.password) {
      payload['android.app.extra.PROVISIONING_WIFI_PASSWORD'] = wifi.password;
    }
  }
  return JSON.stringify(payload);
}
