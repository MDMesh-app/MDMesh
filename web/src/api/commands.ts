import { defineMessages, type IntlShape, type NoMessageValues, type TypedMessageDescriptor } from 'react-intl';
import { ApiError, apiClient, isUnreachable } from './client';
import { apiErrorText } from './errorText';

// Queue a command for a device (agent v1 contract):
//   POST /rest/private/agent/v1/devices/{deviceId}/commands
//   body: { type, requiresCapability?, payload? }   payload is a JSON STRING.
// Returns the queued command (we read its id defensively for the toast).

export interface QueueCommandRequest {
  type: string;
  requiresCapability?: string;
  /** A JSON-encoded string, not an object. */
  payload?: string;
}

export interface QueuedCommand {
  id?: number | string;
  type?: string;
  status?: string;
  /** Server-computed pending expiry deadline (epoch ms, serialized from CommandHistoryView.expiresAt). */
  expiresAt?: number;
  /** The requiresCapability the device's agent doesn't report yet: the command waits for it. */
  missingCapability?: string;
  [key: string]: unknown;
}

/** A user-facing command the console can dispatch. */
export interface CommandTemplate {
  key: string;
  label: string;
  description: string;
  /** Visual tone: a destructive/disruptive action is flagged. */
  danger?: boolean;
  request: QueueCommandRequest;
}

/** Why a command type isn't sent to several devices at once (isBulkForbidden). */
export const BULK_FORBIDDEN_TEXT = 'Wipe, passcode reset and app uninstall are sent from the device’s page only.';

const commandMessages: Record<string, string> = {
  'error.agent.command.wiped': 'The device was wiped, so it takes no more commands.',
  'error.agent.command.noConfiguration': 'The device has no configuration, so there is no configured kiosk to return to.',
  'error.agent.command.serverOwned': 'The server sends the configuration itself. Use Retry apply on the device page.',
  'error.agent.command.bulkForbidden': BULK_FORBIDDEN_TEXT,
  'error.agent.device.unknown': 'The server has no device with this number. It may have been deleted.',
};
/** What a refused command (or Install configuration apps, or Retry apply) says, by the server's error key. */
export function commandErrorText(e: unknown): string {
  const message = e instanceof Error ? e.message : '';
  return commandMessages[message] ?? apiErrorText(e);
}

export async function queueCommand(
  deviceId: number | string,
  req: QueueCommandRequest,
  signal?: AbortSignal,
): Promise<QueuedCommand> {
  return apiClient.post<QueuedCommand>(
    `/private/agent/v1/devices/${deviceId}/commands`,
    req,
    signal,
  );
}

export interface BulkCommandResult {
  queued: number;
  skipped: number[];
  /** Queued devices whose agent doesn't report the command's requiresCapability yet. */
  withoutCapability?: number[];
}

const capabilityMessages = defineMessages<{
  waits: NoMessageValues;
  waitsUntil: { until: string };
  someWait: { count: number };
}>({
  waits: {
    id: 'device.command.waitsForCapability',
    defaultMessage: 'The device’s agent doesn’t report that it can do this yet. The command stays queued until it expires.',
  },
  waitsUntil: {
    id: 'device.command.waitsForCapabilityUntil',
    defaultMessage: 'The device’s agent doesn’t report that it can do this yet. The command stays queued until {until}.',
  },
  someWait: {
    id: 'device.command.someWaitForCapability',
    defaultMessage:
      '{count, plural, one {# device’s agent doesn’t report that it} other {# devices’ agents don’t report that they}} can do this yet. The command stays queued for them until it expires.',
  },
});

function formatCapabilityExpiry(intl: IntlShape, expiresAt: number, now: number): string {
  const target = new Date(expiresAt);
  const current = new Date(now);
  const sameDay =
    target.getFullYear() === current.getFullYear() &&
    target.getMonth() === current.getMonth() &&
    target.getDate() === current.getDate();
  if (sameDay) {
    return intl.formatTime(target, { hour: 'numeric', minute: '2-digit' });
  }
  return intl.formatDate(target, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
}

/**
 * What the console says when a queued command waits for a capability the device's agent doesn't report yet: for one
 * device (using the server-returned `expiresAt` deadline when present), or with `count`, for that many of several.
 */
export function capabilityWaitText(intl: IntlShape, count?: number, expiresAt?: number, now: number = Date.now()): string {
  if (count !== undefined) return intl.formatMessage(capabilityMessages.someWait, { count });
  if (typeof expiresAt === 'number' && Number.isFinite(expiresAt) && expiresAt > now) {
    return intl.formatMessage(capabilityMessages.waitsUntil, {
      until: formatCapabilityExpiry(intl, expiresAt, now),
    });
  }
  return intl.formatMessage(capabilityMessages.waits);
}

/**
 * Whether a failed request may still have been carried out: the server couldn't be reached by the time the answer
 * came (no answer, a proxy's 5xx or the recovery page), or a server failure (5xx) that can come after it queued it. A
 * refusal the server answered (its ERROR reply, a 4xx) queued nothing.
 */
export const mayHaveBeenQueued = (e: unknown): boolean =>
  isUnreachable(e) || (e instanceof ApiError && e.httpStatus >= 500);

const bulkToastMessages = defineMessages<{ nothingQueued: { action: string } }>({
  nothingQueued: { id: 'devices.bulk.nothingQueued', defaultMessage: '{action}: nothing queued' },
});

/**
 * A send to several devices as its toast shows it: green when every device got it, amber when some didn't (skipped or
 * failed) or `waiting` of them wait for a capability their agent doesn't report yet, red when none did, titled so.
 * `text` is the toast's line.
 */
export function bulkToast(
  intl: IntlShape,
  action: string,
  queued: number,
  notQueued: number,
  text: string,
  waiting = 0,
): ['ok' | 'warn' | 'err', string, string] {
  if (queued === 0 && notQueued > 0) return ['err', intl.formatMessage(bulkToastMessages.nothingQueued, { action }), text];
  if (waiting > 0) return ['warn', `${action} queued`, `${text} ${capabilityWaitText(intl, waiting)}`];
  return [notQueued > 0 ? 'warn' : 'ok', `${action} queued`, text];
}

/** Command types with a 60-minute pending TTL on the server (reboot/ring/ringStop/alert). */
export const EPHEMERAL_COMMAND_TTL_MS = 60 * 60 * 1000;

export const EPHEMERAL_COMMAND_TYPES: ReadonlySet<string> = new Set([
  'device.reboot',
  'device.ring',
  'device.ringStop',
  'device.alert',
]);

/** Whether a command type expires after 60 minutes while pending (instead of 7 days). */
export const isEphemeralCommandType = (type: string): boolean => EPHEMERAL_COMMAND_TYPES.has(type);

/**
 * What the bulk endpoint refuses (AdminCommandPolicy.BULK_FORBIDDEN_TYPES), lowercase: wipe, passcode reset, and an
 * app's uninstall or hide (app.setHidden is reserved: no agent handles it yet).
 */
const BULK_FORBIDDEN_TYPES: readonly string[] = ['device.wipe', 'device.passcodereset', 'app.uninstall', 'app.sethidden'];

/** Whether the bulk endpoint refuses this command type, compared as the server compares it (trimmed, any case). */
export const isBulkForbidden = (type: string): boolean => BULK_FORBIDDEN_TYPES.includes(type.trim().toLowerCase());

/**
 * Queue one opaque command for many devices at once (agent-v1 bulk contract):
 *   POST /rest/private/agent/v1/bulk/commands   body: { deviceIds, command }
 * `deviceIds` are numeric device ids (as held by the DevicesPage selection); the server resolves each
 * to its device number. Destructive types are rejected server-side. Fire-and-forget.
 */
export async function bulkQueueCommand(
  deviceIds: number[],
  req: QueueCommandRequest,
  signal?: AbortSignal,
): Promise<BulkCommandResult> {
  return apiClient.post<BulkCommandResult>(
    '/private/agent/v1/bulk/commands',
    { deviceIds, command: req },
    signal,
  );
}

// --- Remote Actions catalog + device state/history/sync ----------------------------

export interface ActionParam {
  key: string;
  label: string;
  kind: 'text' | 'password' | 'number';
  required?: boolean;
  placeholder?: string;
}

interface CommandTemplateExtBase extends CommandTemplate {
  /** Inputs gathered before sending; values folded into the payload by `build`. */
  params?: ActionParam[];
  /** Optional translatable descriptor for `title` (when migrated to react-intl). */
  titleMessage?: TypedMessageDescriptor<NoMessageValues>;
  /** Builds the request from gathered params (overrides static `request` when present). */
  build?: (values: Record<string, string>) => QueueCommandRequest;
}

/**
 * A user-facing command template with its UI grouping and confirmation contract.
 * Disruptive and destructive actions must declare a confirmation mode and dialog title at compile time
 * (unless handled by a dedicated custom dialog such as the kiosk app picker).
 */
export type CommandTemplateExt =
  | (CommandTemplateExtBase & {
      group: 'safe';
      confirm?: 'simple';
      title?: string;
      customDialog?: false;
    })
  | (CommandTemplateExtBase & {
      group: 'disruptive';
      confirm: 'simple' | 'type-to-confirm';
      title: string;
      customDialog?: false;
    })
  | (CommandTemplateExtBase & {
      group: 'disruptive';
      /** Handled by a dedicated modal (e.g. kiosk-enter app-picker) rather than ActionDialog. */
      customDialog: true;
      confirm?: undefined;
      title?: string;
    })
  | (CommandTemplateExtBase & {
      group: 'destructive';
      confirm: 'simple' | 'type-to-confirm';
      title: string;
      danger: true;
      customDialog?: false;
    });

/**
 * Whether an action template must open a parameter or confirmation dialog before queueing.
 * Disruptive and destructive actions always gate here as defense in depth alongside the union type.
 */
export function requiresActionDialog(t: CommandTemplateExt): boolean {
  return (
    t.group === 'disruptive' ||
    t.group === 'destructive' ||
    (t.params != null && t.params.length > 0) ||
    t.confirm != null
  );
}

const actionTitleMessages = defineMessages<{ exitKiosk: NoMessageValues }>({
  exitKiosk: { id: 'device.action.exitKiosk.title', defaultMessage: 'Exit kiosk mode?' },
});

export const ACTION_TEMPLATES: CommandTemplateExt[] = [
  {
    key: 'lockscreen-message', label: 'Set lock-screen message', title: 'Lock-screen message', group: 'safe',
    description: 'Shows your message on the lock screen. Leave it empty to clear it.',
    params: [{ key: 'message', label: 'Message', kind: 'text', placeholder: 'Property of ACME IT' }],
    request: { type: 'device.lockscreenMessage', requiresCapability: 'device.lockscreenMessage' },
    build: (v) => ({
      type: 'device.lockscreenMessage', requiresCapability: 'device.lockscreenMessage',
      payload: JSON.stringify({ message: v.message ?? '' }),
    }),
  },
  {
    key: 'alert', label: 'Send alert', group: 'safe',
    description: 'Shows a high-priority message on the device.',
    params: [
      { key: 'title', label: 'Title', kind: 'text', placeholder: 'Message from IT' },
      { key: 'body', label: 'Message', kind: 'text', required: true },
    ],
    request: { type: 'device.alert', requiresCapability: 'device.alert' },
    build: (v) => ({
      type: 'device.alert', requiresCapability: 'device.alert',
      payload: JSON.stringify({ title: v.title || undefined, body: v.body ?? '' }),
    }),
  },
  {
    key: 'ring', label: 'Ring', group: 'safe',
    description: 'Plays a loud locate tone for 30 seconds.',
    request: {
      type: 'device.ring', requiresCapability: 'device.ring',
      payload: JSON.stringify({ durationMs: 30000 }),
    },
  },
  {
    key: 'ring-stop', label: 'Stop ringing', group: 'safe',
    description: 'Silences a locate tone that is playing.',
    request: { type: 'device.ringStop', requiresCapability: 'device.ringStop' },
  },
  {
    key: 'lock', label: 'Lock', title: 'Lock device?', group: 'disruptive', danger: true,
    description: 'Locks the screen when the device receives the command.', confirm: 'simple',
    request: { type: 'device.lock', requiresCapability: 'device.lock' },
  },
  {
    key: 'reboot', label: 'Reboot', title: 'Reboot device?', group: 'disruptive', danger: true,
    description: 'The device restarts and is unavailable for about a minute.', confirm: 'simple',
    request: { type: 'device.reboot', requiresCapability: 'device.reboot' },
  },
  {
    key: 'passcode-reset', label: 'Reset passcode', title: 'Reset passcode?', group: 'destructive', danger: true,
    description: 'The current passcode stops working. Leave the new one blank to remove it.', confirm: 'simple',
    params: [{ key: 'newPassword', label: 'New passcode (blank to clear)', kind: 'password' }],
    request: { type: 'device.passcodeReset', requiresCapability: 'device.passcodeReset' },
    build: (v) => ({
      type: 'device.passcodeReset', requiresCapability: 'device.passcodeReset',
      payload: JSON.stringify({ newPassword: v.newPassword ?? '' }),
    }),
  },
  {
    key: 'wipe', label: 'Factory reset', title: 'Factory reset?', group: 'destructive', danger: true,
    description: 'Erases all data. This can’t be undone.', confirm: 'type-to-confirm',
    request: { type: 'device.wipe', requiresCapability: 'device.wipe' },
  },
  {
    key: 'power-adaptive', label: 'Connectivity: Battery-saver', group: 'safe',
    description: 'Hold the live connection only when the screen is on or charging; use the low-power heartbeat when idle. Battery-friendly default.',
    request: {
      type: 'device.powerMode', requiresCapability: 'device.powerMode',
      payload: JSON.stringify({ mode: 'adaptive' }),
    },
  },
  {
    key: 'power-always', label: 'Connectivity: Always-on', group: 'safe',
    description: 'Keep the live connection up during active hours for instant connectivity (higher battery use).',
    request: {
      type: 'device.powerMode', requiresCapability: 'device.powerMode',
      payload: JSON.stringify({ mode: 'alwaysOn' }),
    },
  },
  {
    key: 'location-passive', label: 'Location: Battery-saver', group: 'safe',
    description: 'Report the device’s last-known location each check-in — near-zero battery, no active GPS.',
    request: {
      type: 'device.locationMode', requiresCapability: 'device.locationMode',
      payload: JSON.stringify({ mode: 'passive' }),
    },
  },
  {
    key: 'location-active', label: 'Location: Accurate', group: 'safe',
    description: 'Take a fresh GPS fix each check-in for tighter tracking (higher battery use).',
    request: {
      type: 'device.locationMode', requiresCapability: 'device.locationMode',
      payload: JSON.stringify({ mode: 'active' }),
    },
  },
  {
    // The custom (one-time) kiosk, handled specially: opens the app-picker dialog (library or a scan of the device,
    // builds the KioskApplyPayload, queues kiosk.enter ungated). Listed here only for the button + grouping. The
    // kiosk a configuration defines is "Return to configured kiosk" (data/kiosk.ts configuredKiosk).
    key: 'kiosk-enter', label: 'Custom kiosk', group: 'disruptive', danger: true, customDialog: true,
    description: 'Locks the device to apps you pick now, as a one-time kiosk its configuration doesn’t define.',
    request: { type: 'kiosk.enter' },
  },
  {
    key: 'kiosk-exit', label: 'Exit kiosk', title: String(actionTitleMessages.exitKiosk.defaultMessage),
    titleMessage: actionTitleMessages.exitKiosk, group: 'disruptive', danger: true,
    description: 'Ends kiosk mode and restores the normal home screen.', confirm: 'simple',
    request: { type: 'kiosk.exit' },
  },
  {
    // Gated on the agent's capability: an agent before 0.5.0 has no handler, so the server holds it from such a device.
    key: 'kiosk-clear-lockout', label: 'Clear PIN lockout', group: 'safe',
    description: 'Lets staff try the exit PIN again now, with a full set of tries. The device stays in kiosk.',
    request: { type: 'kiosk.clearPinLockout', requiresCapability: 'device.kioskClearPinLockout' },
  },
];

/** The agent release that takes Clear PIN lockout (`kiosk.clearPinLockout`, protocol 1.11). */
export const CLEAR_PIN_LOCKOUT_AGENT = '0.5.0';

export interface DeviceState {
  battery: number; charging: boolean; locked: boolean; kioskActive: boolean;
  androidRelease: string; lastBootAt: number; updatedAt: number;
  /** When the stored telemetry was reported: a check-in without telemetry keeps the last one. */
  telemetryAt?: number | null;
  agentVersion?: string | null;
  powerMode?: string | null;
  appliedConfigRevision?: string | null;
  /** Server-owned kiosk-command sequence and the generation of the latest on-device kiosk return. */
  kioskGeneration?: number | null;
  kioskReturnGeneration?: number | null;
  /** Whether the device holds an open wake WebSocket right now (computed per request; absent on older servers). */
  wsConnected?: boolean;
  /** Start of the device's current or most recent quiet window (epoch ms), or null/absent when not quiet. */
  quietFrom?: number | null;
  /** Estimated opening time of that quiet window (epoch ms), or null/absent when not quiet. */
  quietUntil?: number | null;
}

export interface CommandHistoryItem {
  id: number | string; type: string; status: string;
  detail?: string | null; createdAt?: number; deliveredAt?: number; completedAt?: number;
  /** When a pending command expires (epoch ms); absent once delivered or ended, and on older servers. */
  expiresAt?: number;
  /** Server-derived package name for app.install / app.uninstall; absent otherwise. Payloads are never returned. */
  subject?: string | null;
  /** A `kiosk.enter` sent as Return to configured kiosk (the server builds it from the configuration). */
  configured?: boolean;
  /** Who created it (absent before 0.7.0). Logins come only to users with the settings permission. */
  origin?: 'user' | 'support' | 'server';
  createdByLogin?: string; createdAs?: string;
}

export async function getDeviceState(deviceId: number | string): Promise<DeviceState | null> {
  return apiClient.get<DeviceState | null>(`/private/agent/v1/devices/${deviceId}/state`);
}

export async function listCommandHistory(
  deviceId: number | string, since = 0, signal?: AbortSignal,
): Promise<CommandHistoryItem[]> {
  return apiClient.get<CommandHistoryItem[]>(
    `/private/agent/v1/devices/${deviceId}/commands?since=${since}`,
    signal,
  );
}

/** Cancel a pending command before the device claims it. */
export async function cancelCommand(
  deviceId: number | string,
  commandId: number | string,
  signal?: AbortSignal,
): Promise<CommandHistoryItem> {
  return apiClient.post<CommandHistoryItem>(
    `/private/agent/v1/devices/${deviceId}/commands/${commandId}/cancel`,
    {},
    signal,
  );
}

/**
 * Whether a wake reaches the device now. `connected` is false when it has no live connection, so the wake goes
 * nowhere and it picks its commands up at its next check-in; `powerMode` is the connection mode it last reported
 * ('adaptive' is Battery-saver). `quietFrom`/`quietUntil` report the current quiet window when a connectivity
 * schedule is active. Each is undefined when the server does not say (an older one, or not known).
 */
export interface Reach {
  connected?: boolean;
  powerMode?: string;
  quietFrom?: number;
  quietUntil?: number;
}

function reachOf(
  res: { connected?: unknown; powerMode?: unknown; quietFrom?: unknown; quietUntil?: unknown } | null,
): Reach {
  return {
    connected: typeof res?.connected === 'boolean' ? res.connected : undefined,
    powerMode: typeof res?.powerMode === 'string' ? res.powerMode : undefined,
    quietFrom: typeof res?.quietFrom === 'number' && Number.isFinite(res.quietFrom) ? res.quietFrom : undefined,
    quietUntil: typeof res?.quietUntil === 'number' && Number.isFinite(res.quietUntil) ? res.quietUntil : undefined,
  };
}

/** Wake kind requested on forceSync: `'interactive'` triggers the agent's 2.5s fast-sync loop for 120s. */
export type SyncMode = 'commands' | 'interactive';

export interface BulkSyncRequest {
  deviceIds?: number[];
  configurationId?: number;
  mode?: SyncMode;
}

export interface BulkSyncResult {
  woken: number;
  notConnected: number;
  skipped: number;
}

/** Wake the device to check in now, and say whether the wake reaches it ([Reach]). */
export async function forceSync(
  deviceId: number | string,
  mode: SyncMode = 'commands',
): Promise<Reach> {
  const query = mode === 'interactive' ? '?mode=interactive' : '';
  return reachOf(await apiClient.post<{
    connected?: unknown; powerMode?: unknown; quietFrom?: unknown; quietUntil?: unknown;
  } | null>(
    `/private/agent/v1/devices/${deviceId}/sync${query}`,
    {},
  ));
}

/**
 * Wake many devices at once (either explicit `deviceIds`, up to 1000, or all accessible devices in `configurationId`).
 * Answers `{ woken, notConnected, skipped }`.
 */
export async function bulkForceSync(
  req: BulkSyncRequest,
  signal?: AbortSignal,
): Promise<BulkSyncResult> {
  return apiClient.post<BulkSyncResult>('/private/agent/v1/bulk/sync', req, signal);
}

/** What Retry apply did (AgentAdminResource.retryConfig). */
export type RetryConfigResult =
  | 'queued'
  | 'alreadyQueued'
  | 'inSync'
  | 'appPermissionsUnsupported'
  | 'sectionsUnsupported'
  | 'unsupported'
  | 'noConfiguration'
  | 'buildFailed';

/**
 * Retry apply: the server queues the device's configuration now, without the hour it otherwise waits after a failed
 * attempt, and wakes the device. `connected` false: no live connection, so it applies at its next check-in.
 */
export async function retryConfigApply(
  deviceId: number | string,
): Promise<{ result?: RetryConfigResult } & Reach> {
  const res = await apiClient.post<{
    result?: unknown; connected?: unknown; powerMode?: unknown; quietFrom?: unknown; quietUntil?: unknown;
  } | null>(
    `/private/agent/v1/devices/${deviceId}/retryConfig`,
    {},
  );
  const known: RetryConfigResult[] = [
    'queued', 'alreadyQueued', 'inSync', 'appPermissionsUnsupported', 'sectionsUnsupported', 'unsupported', 'noConfiguration', 'buildFailed',
  ];
  return {
    result: known.includes(res?.result as RetryConfigResult) ? (res?.result as RetryConfigResult) : undefined,
    ...reachOf(res),
  };
}

/**
 * Queue app.install for the device's configuration apps marked action=install. `failed`: apps that got no install
 * command (recorded as failed with the reason, or logged on the server); older servers don't send it.
 */
export async function syncConfigApps(deviceId: number | string): Promise<{ queued: number; failed?: number }> {
  return apiClient.post<{ queued: number; failed?: number }>(`/private/agent/v1/devices/${deviceId}/syncApps`, {});
}

// --- App deploy (app store) -------------------------------------------------

export interface AppInstallSpec {
  url: string;
  packageName: string;
  versionCode?: number;
  /** The APK's SHA-256 (required for a URL not hosted by MDMesh; the server hashes its own files). The agent refuses an install without one. */
  sha256?: string;
  runAfterInstall?: boolean;
  /** Split-APK bundle: when present the agent installs all parts in one session
   *  and `url`/`sha256` are ignored. */
  parts?: { url: string; sha256?: string }[];
}

/** Build the agent-v1 `app.install` command request for a spec (single APK or split bundle). */
export function buildInstallCommand(spec: AppInstallSpec): QueueCommandRequest {
  // A split bundle installs from `parts`; a single APK from `url`/`sha256`.
  const payload = spec.parts?.length
    ? {
        packageName: spec.packageName,
        versionCode: spec.versionCode,
        runAfterInstall: spec.runAfterInstall ?? false,
        parts: spec.parts,
      }
    : {
        url: spec.url,
        packageName: spec.packageName,
        versionCode: spec.versionCode,
        sha256: spec.sha256,
        runAfterInstall: spec.runAfterInstall ?? false,
      };
  return {
    type: 'app.install',
    // The gate token is the prefixed appManagement key (app.<key>); the agent advertises
    // app.silentInstall. (Bare 'silentInstall' never matched — see proto/endpoints.md.)
    requiresCapability: 'app.silentInstall',
    payload: JSON.stringify(payload),
  };
}

/**
 * Queue an app's install for many devices in one request, worded as its toast shows it: "Scanner → 3 devices
 * (1 skipped)." A refusal of the whole request (no permission, a hash the server can't look up) throws.
 */
export async function bulkInstall(
  intl: IntlShape,
  deviceIds: number[],
  spec: AppInstallSpec,
  label: string,
): Promise<ReturnType<typeof bulkToast>> {
  const res = await bulkQueueCommand(deviceIds, buildInstallCommand(spec));
  const skipped = res.skipped?.length ?? 0;
  const devices = `${res.queued} device${res.queued === 1 ? '' : 's'}`;
  const text = `${label} → ${devices}` + (skipped ? ` (${skipped} skipped)` : '') + '.';
  return bulkToast(intl, 'Install', res.queued, skipped, text, res.withoutCapability?.length);
}
