import { ApiError, apiClient } from './client';
import { defineMessages, type NoMessageValues } from 'react-intl';

// Configurations list — see com.hmdm.rest.resource.ConfigurationResource#getAllConfigurations
//   GET /rest/private/configurations/search  ->  ConfigurationView[]
// The `qrCodeKey` identifies a configuration for the Headwind launcher's legacy public QR endpoints, which answer
// 404 unless the server runs with LEGACY_DEVICE_API=1 (the console draws the agent's enrollment QR itself):
//   GET /rest/public/qr/{qrCodeKey}        (provisioning QR as PNG)
//   GET /rest/public/qr/json/{qrCodeKey}   (inner admin-extras bundle as JSON)

export interface ConfigurationSummary {
  id: number;
  name: string;
  /** Opaque key used to reference this configuration from the public QR routes. */
  qrCodeKey?: string;
  description?: string;
  kioskMode?: boolean;
}

/**
 * When a configuration change reaches its devices, said where the console makes one. A save, or an app added to the
 * configuration, wakes each device with a live connection 1.5 s later (AgentConfigUpdatedListener.WAKE_DELAY_MS);
 * the others pick it up at their next check-in, the agent's 10-minute heartbeat (WakeKeepAlive.INTERVAL_MS).
 */
export const configReachMessages = defineMessages<{
  saved: { name: string };
  appAdded: { name: string };
  appWillReach: NoMessageValues;
  editorReach: NoMessageValues;
  editorReachExcept: { count: number };
  listSubtitle: NoMessageValues;
}>({
  saved: {
    id: 'configuration.saved.reach',
    defaultMessage:
      '{name}: devices with a live connection get the changes within seconds; others apply them at their next check-in (usually within 10 minutes, or at the next open window or safety check-in if in quiet hours).',
  },
  appAdded: {
    id: 'apps.deploy.added',
    defaultMessage:
      '{name}: devices with a live connection get it within seconds; others install it at their next check-in (usually within 10 minutes, or when their connectivity window opens if in quiet hours).',
  },
  appWillReach: {
    id: 'apps.deploy.configuration.help',
    defaultMessage:
      'Devices on it with a live connection install the app within seconds; others install it at their next check-in (usually within 10 minutes, or when their connectivity window opens if in quiet hours).',
  },
  editorReach: {
    id: 'configuration.editor.reach',
    defaultMessage:
      'Devices using this configuration with a live connection get the changes within seconds; others apply them at their next check-in (usually within 10 minutes, or at the next open window or safety check-in if in quiet hours).',
  },
  editorReachExcept: {
    id: 'configuration.editor.reachExcept',
    defaultMessage:
      'Devices using this configuration with a live connection get the changes within seconds; others apply them at their next check-in (usually within 10 minutes, or at the next open window or safety check-in if in quiet hours), except {count, plural, one {# device that has an agent} other {# devices that have agents}} too old for configuration sync.',
  },
  listSubtitle: {
    id: 'configurations.subtitle',
    defaultMessage:
      'The apps, kiosk rules and restrictions a device follows. Devices with a live connection pick up a change within seconds; others at their next check-in (usually within 10 minutes, or when their connectivity window opens if in quiet hours).',
  },
});

export async function listConfigurations(): Promise<ConfigurationSummary[]> {
  return apiClient.get<ConfigurationSummary[]>('/private/configurations/search');
}

/**
 * Each configuration's id and name: ConfigurationResource GET /list, which checks no permission. It lists what
 * /search lists (the same DAO call: the customer's configurations the user may access), so a role without
 * `configurations` can still pick one.
 */
export async function listConfigurationNames(): Promise<Pick<ConfigurationSummary, 'id' | 'name'>[]> {
  return apiClient.get<Pick<ConfigurationSummary, 'id' | 'name'>[]>('/private/configurations/list');
}

// An app assigned to a configuration (Configuration.applications entry). action:
// 0 = hide, 1 = install, 2 = remove.
export interface ConfigApp {
  id: number;
  applicationId?: number;
  name?: string;
  pkg?: string;
  version?: string;
  action?: number;
  showIcon?: boolean;
  remove?: boolean;
  system?: boolean;
  /** The version this config is pinned to; preserved across a save so the
   *  server doesn't silently bump the app to its latest version. */
  usedVersionId?: number;
  /** Comma-separated Android permissions parsed from this selected version's locally hosted APK; absent for system
   *  apps and remote APKs until the device permission-inventory follow-up exists. */
  requestedPermissions?: string | null;
  // Headwind launcher layout for the app (configurationApplications columns). The console doesn't edit them, but
  // a save re-inserts every row from what it sends, so they must go back exactly as loaded.
  screenOrder?: number | null;
  keyCode?: number | null;
  bottom?: boolean | null;
  longTap?: boolean | null;
}

export type SystemUpdatePolicyMode = 'automatic' | 'windowed' | 'postpone';

export interface SystemUpdateFreezePeriod {
  /** Calendar month-day in MM-DD format. */
  start: string;
  /** Calendar month-day in MM-DD format. */
  end: string;
}

export interface SystemUpdatePolicyConfig {
  policy: SystemUpdatePolicyMode;
  /** Inclusive window start minute of day (0..1439); present only when policy is 'windowed'. */
  windowStart?: number;
  /** Exclusive window end minute of day (0..1439); present only when policy is 'windowed'. */
  windowEnd?: number;
  /** Optional freeze periods (Android 9+, at most 10 periods). */
  freezePeriods?: SystemUpdateFreezePeriod[];
}

// Full configuration. Field access is by key (the editor is schema-driven), so we
// keep a permissive index signature alongside the well-known fields. The whole object
// is round-tripped on save (the server replaces all columns), so never send a partial.
export interface Configuration {
  id?: number;
  name: string;
  description?: string;
  qrCodeKey?: string;
  /** Optimistic-lock counter bumped on every save; sent back on update so a stale editor cannot overwrite newer edits. */
  version?: number;
  /** The server answers null (getConfigurationApps reads them); a save with null keeps the stored ones, [] removes them. */
  applications?: ConfigApp[] | null;
  /**
   * Server plugins' and extensions' data by namespace (an extension id, or `<id>.<name>`), each a JSON object. The
   * server keeps what is stored when a save leaves it out, and replaces it whole when a save carries it. Only
   * getConfiguration has it: list rows leave it out.
   */
  extensions?: Record<string, unknown>;
  /**
   * Core policies stored in `configurations.policies` (JSONB), keyed by wire policy key. Absent keys mean unmanaged;
   * omitting `policies` on update keeps what is stored.
   */
  policies?: Record<string, unknown> | null;
  [key: string]: unknown;
}

/**
 * Every configuration's columns — same endpoint as the list. A row has no `files`, `applicationSettings`,
 * `applicationUsageParameters`, `extensions` or assigned `applications`, so never save one: edit from getConfiguration.
 */
export async function getConfigurations(): Promise<Configuration[]> {
  return apiClient.get<Configuration[]>('/private/configurations/search');
}

/**
 * The server's own base URL (its `base.url` setting), which the server puts on every configuration it
 * returns. null when there is no configuration to read it from.
 */
export async function getServerBaseUrl(): Promise<string | null> {
  const list = await getConfigurations();
  const u = list.map((c) => c.baseUrl).find((v): v is string => typeof v === 'string' && v.trim() !== '');
  return u ?? null;
}

/** A kiosk background image as devices get it once a configuration is saved with it (KioskBackgroundImageInfo). */
export interface KioskBackgroundImageInfo {
  fileId: number;
  /** Where devices download it (from the server's current base URL). */
  url: string;
  /** The file name, without the `kiosk-<hex>-` prefix it is hosted under. */
  name: string;
  format: 'PNG' | 'JPEG' | 'WebP';
  /** As displayed (after the EXIF orientation). */
  width: number;
  height: number;
  orientation: number;
  /** Bytes, without metadata. */
  size: number;
  sha256: string;
  uploadTime?: number | null;
  /** The uploaded file still carries metadata (location, camera), which saving removes. */
  hasMetadata?: boolean;
  /**
   * Another account's file that this configuration uses (one copied from the main account's template): devices get it
   * as it is hosted there. Absent for the account's own files.
   */
  fromAnotherAccount?: boolean;
}

/** Describes an uploaded background image file; refused (ApiError with a readable message) as a save would. */
export async function getKioskBackgroundImage(fileId: number): Promise<KioskBackgroundImageInfo> {
  return apiClient.get<KioskBackgroundImageInfo>(`/private/configurations/backgroundImage/${fileId}`);
}

/** A gallery entry: one per image content, the file to use, and the configurations using it. */
export interface KioskGalleryItem extends KioskBackgroundImageInfo {
  /** Every uploaded file with these bytes. */
  fileIds: number[];
  /** The configurations using it that this user may see. */
  usedBy: { id: number; name: string }[];
  /** All configurations using it. */
  usedByCount: number;
}

export interface KioskGalleryPage {
  items: KioskGalleryItem[];
  total: number;
  page: number;
  size: number;
}

/** The customer's kiosk background images, newest first. */
export async function listKioskBackgroundImages(page = 0, size = 20): Promise<KioskGalleryPage> {
  return apiClient.get<KioskGalleryPage>(`/private/configurations/backgroundImages?page=${page}&size=${size}`);
}

/** Deletes an uploaded kiosk image nothing uses; refused (ApiError with a readable message) otherwise. */
export async function deleteKioskBackgroundImage(fileId: number): Promise<void> {
  await apiClient.post<void>(`/private/configurations/backgroundImages/${fileId}/delete`);
}

/** One full configuration: every column plus its files, app settings and usage parameters (not its apps). */
export async function getConfiguration(id: number): Promise<Configuration> {
  return apiClient.get<Configuration>(`/private/configurations/${id}`);
}

// The app↔configuration matrix for one config. The server (GET
// /configurations/applications/{id}) returns EVERY library app carrying a
// `selected` flag plus its per-config columns (action, usedVersionId, showIcon…).
// The list endpoint (/configurations/search) does NOT include applications, so
// the editor must fetch the assigned set here — otherwise it would show none, and
// adding one would replace the rest.
interface ConfigAppRow extends ConfigApp {
  selected?: boolean;
}

/** The apps currently assigned to a configuration (selected rows only). */
export async function getConfigurationApps(configId: number): Promise<ConfigApp[]> {
  const rows = await apiClient.get<ConfigAppRow[]>(
    `/private/configurations/applications/${configId}`,
  );
  // The whole row minus the matrix's `selected` flag: the server re-inserts each assigned app from the saved
  // body, so any column dropped here (the launcher layout, or one a newer server adds) would be wiped on save.
  return rows.filter((a) => a.selected).map(({ selected: _selected, ...app }) => app);
}

/**
 * Create (id null) or update (id set). Returns the saved configuration.
 *
 * `config.extensions` is the extensions data as loaded (the server's GET, or a template's), and `changed` the
 * namespaces the editor changed. The server replaces all of `extensions` when a save carries it, so a save with changes
 * sends the loaded object with the changed namespaces on top: every other namespace, including those of extensions
 * this build lacks, goes back as stored. An update without changes leaves `extensions` out, so the server keeps what is
 * stored; a new configuration keeps the one it carries, so one made from a template takes the template's, as a copy
 * does.
 */
export async function saveConfiguration(config: Configuration, changed?: Readonly<Record<string, unknown>>): Promise<Configuration> {
  const { extensions: loaded, ...body } = config;
  const changes = changed && Object.keys(changed).length > 0;
  // The server replaces the whole object: changes without what they go on top of would wipe the rest.
  if (changes && config.id != null && loaded == null) {
    throw new Error('The configuration’s extensions data did not load, so it cannot be saved without losing it.');
  }
  const extensions = changes ? { ...loaded, ...changed } : config.id == null ? loaded : undefined;
  return apiClient.put<Configuration>('/private/configurations', extensions === undefined ? body : { ...body, extensions });
}

/** One reason the server refused a save's `extensions` (com.hmdm.extension.ExtensionError). */
export interface ExtensionError {
  /** The namespace it is about; null when it is about all of them (their total size). */
  namespace: string | null;
  /** A message key: `error.extensions.<code>` for core's checks, `error.extension.<namespace>.<code>` for a plugin's. */
  key: string;
  /** A sentence for people. */
  message: string;
}

/**
 * The problems of a save the server refused for its `extensions` (an ERROR whose message is the first one's key and
 * whose data lists them all), or null for any other failure.
 */
export function extensionErrorsOf(error: unknown): ExtensionError[] | null {
  if (!(error instanceof ApiError) || !Array.isArray(error.data) || error.data.length === 0) return null;
  const rows: ExtensionError[] = [];
  for (const e of error.data as unknown[]) {
    if (typeof e !== 'object' || e === null) continue;
    const { namespace, key, message } = e as Record<string, unknown>;
    if (typeof key !== 'string') continue;
    if (!key.startsWith('error.extension')) return null;
    // A plugin's Problem may come without a sentence: its key is better than nothing.
    const sentence = typeof message === 'string' && message ? message : key;
    rows.push({ namespace: typeof namespace === 'string' ? namespace : null, key, message: sentence });
  }
  return rows.length ? rows : null;
}

/** What keeps a configuration from being deleted: GET /rest/private/configurations/{id}/usage. */
export interface ConfigurationUsage {
  /** Devices on it, wiped ones included. */
  devices: number;
  wiped: number;
  /** It is the configuration for new devices. */
  newDevices: boolean;
  /** Enrollment codes that name it and still work, and when the last of them expires (ms). */
  codes: number;
  codesUntil?: number | null;
}

export async function getConfigurationUsage(id: number, signal?: AbortSignal): Promise<ConfigurationUsage> {
  return apiClient.get<ConfigurationUsage>(`/private/configurations/${id}/usage`, signal);
}

/**
 * Deletes it, or refuses with an ApiError whose data is the ConfigurationUsage. `stopCodes` first stops the enrollment
 * codes that name it (undone when refused).
 */
export async function deleteConfiguration(id: number, stopCodes = false): Promise<void> {
  await apiClient.del(`/private/configurations/${id}${stopCodes ? '?stopCodes=true' : ''}`);
}

/** The configuration for new devices: GET and PUT /rest/private/settings/newDevices. */
export interface NewDevicesSetting {
  /** False on an install with several customers, which has none. */
  available: boolean;
  configurationId: number | null;
  name: string | null;
}

export async function getNewDevicesSetting(signal?: AbortSignal): Promise<NewDevicesSetting> {
  return apiClient.get<NewDevicesSetting>('/private/settings/newDevices', signal);
}

/**
 * Sets it (null: none, and codes must name a configuration). Clearing it while codes made with the server default still
 * work is refused with `error.enrollment.default.codes` and their number as data, unless `stopCodes` stops them too.
 */
export async function setNewDevicesConfiguration(configurationId: number | null, stopCodes = false): Promise<void> {
  await apiClient.put('/private/settings/newDevices', stopCodes ? { configurationId, stopCodes } : { configurationId });
}

export async function copyConfiguration(
  id: number,
  name: string,
  description?: string,
): Promise<void> {
  await apiClient.put('/private/configurations/copy', { id, name, description });
}
