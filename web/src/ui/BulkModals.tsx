// Dialogs that act on a set of devices (the Devices list's bulk bar and row menus; any page with a device selection):
// run an action, move to a configuration, delete. Same operations, payloads and toasts as the v0.3 console's bulk
// dialogs, on <Modal> (Escape, focus trap, focus return). Each takes `open`: keep it mounted while closed (its content
// from useStickyValue, a fresh `key` per opening) so it animates out. Not in the barrel (API code): import from
// '../ui/BulkModals'.
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { listApplications, type Application } from '../api/applications';
import {
  ACTION_TEMPLATES,
  EPHEMERAL_COMMAND_TTL_MS,
  bulkInstall,
  bulkQueueCommand,
  bulkToast,
  commandErrorText,
  isBulkForbidden,
  isEphemeralCommandType,
  mayHaveBeenQueued,
  requiresActionDialog,
  type AppInstallSpec,
  type CommandTemplateExt,
} from '../api/commands';
import {
  isCurrentlyQuiet,
  isInOpeningGrace,
  nextScheduleBoundaryMs,
} from '../data/fleetHealth';
import {
  getConfigurationApps,
  getConfigurations,
  type Configuration,
  type ConfigurationSummary,
} from '../api/configurations';
import { bulkDeletePartial, bulkErrorText, bulkSetConfiguration, deleteDevicesBulk } from '../api/devices';
import { EXIT_PIN_RULE, exitPinValid } from '../data/configurationRules';
import {
  buildKioskPayload,
  configuredKiosk,
  CONFIGURED_KIOSK_COMMAND,
  configuredKioskSummary,
  EXIT_PIN_HELP,
  EXIT_PIN_PLACEHOLDER,
  kioskBlocker,
  kioskTheme,
  type ConfiguredKiosk,
  type KioskChoice,
} from '../data/kiosk';
import { useToast } from './toast';
import { useUndo } from './UndoBar';
import { Button } from './Button';
import { Callout } from './Card';
import { cx } from './cx';
import { EmptyState } from './EmptyState';
import { ErrorState } from './ErrorState';
import { Eyebrow, Field } from './Field';
import {
  IconAlert,
  IconBattery,
  IconDownload,
  IconEnterKiosk,
  IconExitKiosk,
  IconKey,
  IconLock,
  IconNetwork,
  IconPin,
  IconPower,
  IconRing,
  IconScreenMessage,
  IconStopRing,
  IconWarning,
} from './icons';
import { Checkbox, Input, SearchInput, Select } from './Input';
import { Modal } from './Modal';
import { PasswordInput } from './Password';
import { Segmented } from './Segmented';
import { SkeletonRows } from './Skeleton';
import { Tooltip } from './Tooltip';
import './BulkModals.css';
import { apiErrorText, asSentence } from '../api/errorText';

const plural = (n: number, word = 'device') => `${n} ${word}${n === 1 ? '' : 's'}`;
const errText = apiErrorText;

// ---------------------------------------------------------------------------------------------------------------
// Run action
// ---------------------------------------------------------------------------------------------------------------

// Semantic command sections for the Run action picker: Notify & Locate, Kiosk, Apps & Connectivity,
// and Power & Security (danger). Destructive commands (isBulkForbidden) stay on the device page only.
const BULK_TEMPLATE_BY_KEY: Record<string, CommandTemplateExt> = Object.fromEntries(
  ACTION_TEMPLATES.filter((t) => !isBulkForbidden(t.request.type) && !t.customDialog).map((t) => [t.key, t]),
);

function iconForTemplate(key: string): ReactNode {
  switch (key) {
    case 'alert':
      return <IconAlert size={16} />;
    case 'lockscreen-message':
      return <IconScreenMessage size={16} />;
    case 'ring':
      return <IconRing size={16} />;
    case 'ring-stop':
      return <IconStopRing size={16} />;
    case 'kiosk-exit':
      return <IconExitKiosk size={16} />;
    case 'kiosk-clear-lockout':
      return <IconKey size={16} />;
    case 'power-always':
      return <IconNetwork size={16} />;
    case 'power-adaptive':
      return <IconBattery size={16} />;
    case 'location-active':
    case 'location-passive':
      return <IconPin size={16} />;
    case 'lock':
      return <IconLock size={16} />;
    case 'reboot':
      return <IconPower size={16} />;
    default:
      return <IconAlert size={16} />;
  }
}

const bulkActionPickerMessages = defineMessages<
  Record<
    | 'sectionNotify'
    | 'sectionKiosk'
    | 'sectionAppsConnectivity'
    | 'sectionPowerSecurity'
    | 'returnKioskLabel'
    | 'returnKioskDesc'
    | 'customKioskLabel'
    | 'customKioskDesc'
    | 'installAppLabel'
    | 'installAppDesc'
    | 'moveContinue'
    | 'moveBack'
    | 'movePending'
    | 'moveUndoRestored'
    | 'moveUndoFailed'
    | 'moveUnassigned',
    NoMessageValues
  > & {
    moveConfirmTitleVars: { count: number; name: string };
    moveConfirmSummaryVars: { count: number; name: string };
    moveConfirmButtonVars: { count: number };
    moveBlastCountVars: { count: number };
    moveUndoTitleVars: { count: number; name: string };
    moveUndoDetailVars: { from: string };
    moveUndoDetailWithUnassignedVars: { from: string; unassigned: number; name: string };
    moveUndoRestoredVars: { count: number };
    moveUndoPartialVars: { restored: number; total: number };
    moveAlreadyOnTargetVars: { count: number };
  }
>({
  sectionNotify: { id: 'devices.bulk.picker.notify', defaultMessage: 'Notify & Locate' },
  sectionKiosk: { id: 'devices.bulk.picker.kiosk', defaultMessage: 'Kiosk' },
  sectionAppsConnectivity: { id: 'devices.bulk.picker.appsConnectivity', defaultMessage: 'Apps & Connectivity' },
  sectionPowerSecurity: { id: 'devices.bulk.picker.powerSecurity', defaultMessage: 'Power & Security' },
  returnKioskLabel: { id: 'devices.bulk.picker.returnKiosk', defaultMessage: 'Return to configured kiosk' },
  returnKioskDesc: {
    id: 'devices.bulk.picker.returnKioskDesc',
    defaultMessage: 'Puts each device back into the kiosk its configuration defines.',
  },
  customKioskLabel: { id: 'devices.bulk.picker.customKiosk', defaultMessage: 'Custom kiosk' },
  customKioskDesc: {
    id: 'devices.bulk.picker.customKioskDesc',
    defaultMessage: 'Locks the devices to apps you pick now, as a one-time kiosk their configurations don’t define.',
  },
  installAppLabel: { id: 'devices.bulk.picker.installApp', defaultMessage: 'Install app' },
  installAppDesc: {
    id: 'devices.bulk.picker.installAppDesc',
    defaultMessage: 'Deploy an APK or split bundle from the Library.',
  },
  moveContinue: { id: 'devices.bulk.move.continue', defaultMessage: 'Review move' },
  moveBack: { id: 'devices.bulk.move.back', defaultMessage: 'Back' },
  movePending: { id: 'devices.bulk.move.pending', defaultMessage: 'Moving' },
  moveConfirmTitleVars: {
    id: 'devices.bulk.move.confirmTitle',
    defaultMessage: 'Move {count, plural, one {# device} other {# devices}} to {name}?',
  },
  moveConfirmSummaryVars: {
    id: 'devices.bulk.move.confirmSummary',
    defaultMessage:
      '{count, plural, one {# device switches} other {# devices switch}} to {name} at the next check-in. Policies, apps and kiosk settings from the new configuration replace the current ones.',
  },
  moveConfirmButtonVars: {
    id: 'devices.bulk.move.confirmButton',
    defaultMessage: 'Move {count, plural, one {# device} other {# devices}}',
  },
  moveBlastCountVars: {
    id: 'devices.bulk.move.blastCount',
    defaultMessage: '{count, plural, one {# device} other {# devices}}',
  },
  moveUndoTitleVars: {
    id: 'devices.bulk.move.undoTitle',
    defaultMessage: 'Moved {count, plural, one {# device} other {# devices}} to {name}',
  },
  moveUndoDetailVars: {
    id: 'devices.bulk.move.undoDetail',
    defaultMessage: 'Previously on {from}',
  },
  moveUndoDetailWithUnassignedVars: {
    id: 'devices.bulk.move.undoDetailUnassigned',
    defaultMessage:
      'Previously on {from}. {unassigned, plural, one {# unassigned device stays} other {# unassigned devices stay}} on {name}.',
  },
  moveUndoRestored: { id: 'devices.bulk.move.undoRestoredPlain', defaultMessage: 'Previous configurations restored' },
  moveUndoRestoredVars: {
    id: 'devices.bulk.move.undoRestored',
    defaultMessage: 'Restored {count, plural, one {# device} other {# devices}} to previous configurations.',
  },
  moveUndoPartialVars: {
    id: 'devices.bulk.move.undoPartial',
    defaultMessage: 'Restored {restored} of {total} devices before an error occurred.',
  },
  moveUndoFailed: { id: 'devices.bulk.move.undoFailed', defaultMessage: 'Could not undo configuration move' },
  moveUnassigned: { id: 'devices.bulk.move.unassigned', defaultMessage: 'Unassigned' },
  moveAlreadyOnTargetVars: {
    id: 'devices.bulk.move.alreadyOnTarget',
    defaultMessage: '{count, plural, one {# device is} other {# devices are}} already on this configuration.',
  },
});

/** A Library app as an install spec (single url or split bundle parts); null when nothing is hosted. */
function specForApp(app: Application): AppInstallSpec | null {
  let parts: { url: string; sha256?: string }[] | undefined;
  if (app.parts) {
    try {
      const arr = JSON.parse(app.parts) as { url: string; sha256?: string }[];
      if (Array.isArray(arr) && arr.length) parts = arr;
    } catch {
      parts = undefined;
    }
  }
  if (!parts && !app.url) return null;
  return { url: app.url ?? '', packageName: app.pkg, versionCode: app.versionCode, parts };
}

type Step =
  | { kind: 'catalog' }
  | { kind: 'params'; t: CommandTemplateExt }
  | { kind: 'apps' }
  | { kind: 'kiosk' }
  | { kind: 'configured' };

/** The selected devices of one configuration, and its kiosk (null: skipped, `skip` says why). */
interface KioskGroup {
  key: string;
  name: string;
  ids: number[];
  kiosk: ConfiguredKiosk | null;
  skip?: string;
}

/**
 * The selection by configuration, each with the kiosk its configuration defines (configuredKiosk), for "Return to
 * configured kiosk". Throws when the configurations or a kiosk configuration's apps can't be loaded.
 */
async function loadKioskGroups(
  deviceIds: number[],
  devices: ReadonlyArray<{ id: number; configurationId?: number }>,
): Promise<KioskGroup[]> {
  const byConfig = new Map<number | undefined, number[]>();
  for (const id of deviceIds) {
    const cid = devices.find((d) => d.id === id)?.configurationId;
    byConfig.set(cid, [...(byConfig.get(cid) ?? []), id]);
  }
  const configs = await getConfigurations();
  const groups: KioskGroup[] = [];
  for (const [cid, ids] of byConfig) {
    const cfg = cid == null ? undefined : configs.find((c) => c.id === cid);
    const key = String(cid ?? 'none');
    if (cid == null) {
      groups.push({ key, name: 'No configuration', ids, kiosk: null, skip: 'no configuration, so no configured kiosk' });
    } else if (!cfg) {
      groups.push({ key, name: `Configuration ${cid}`, ids, kiosk: null, skip: 'its configuration isn’t available to you' });
    } else if (cfg.kioskMode !== true) {
      groups.push({ key, name: cfg.name, ids, kiosk: null, skip: 'kiosk mode is off in this configuration' });
    } else {
      const kiosk = configuredKiosk(cfg, await getConfigurationApps(cid));
      groups.push(
        kiosk && kiosk.apps.length
          ? { key, name: cfg.name, ids, kiosk }
          : { key, name: cfg.name, ids, kiosk: null, skip: 'no app is set to Install and shown in kiosk' },
      );
    }
  }
  // Devices that return first, then the skipped ones; by name within each.
  return groups.sort((a, b) => Number(!a.kiosk) - Number(!b.kiosk) || a.name.localeCompare(b.name));
}

/** Library apps, loaded when a step needs them. */
function useLibrary(enabled: boolean) {
  const [apps, setApps] = useState<Application[] | null>(null);
  const [err, setErr] = useState<string | null>(null);
  useEffect(() => {
    if (!enabled || apps) return;
    let cancelled = false;
    listApplications()
      .then((r) => {
        if (!cancelled) setApps(r);
      })
      .catch((e) => {
        if (!cancelled) setErr(errText(e) || 'Failed to load apps');
      });
    return () => {
      cancelled = true;
    };
  }, [enabled, apps]);
  return { apps, err };
}

const bulkModalMessages = defineMessages<{
  partlySent: { queued: number; skipped: number; rest: number; reason: string };
  partlyUnconfirmed: { queued: number; skipped: number; unconfirmed: number; rest: number; reason: string };
  quietSelected: { count: number; total: number };
  quietGraceSelected: { count: number; total: number };
  quietSelectedExpires: { count: number; expiring: number };
  quietInstallSelected: { count: number; total: number };
}>({
  partlySent: {
    id: 'devices.bulk.partlySent',
    defaultMessage:
      'Queued for {queued, plural, one {# device} other {# devices}}{skipped, plural, =0 {} other { (# skipped)}}; not sent to {rest, plural, one {# device} other {# devices}}: {reason}',
    description:
      'A send to several devices that stopped part-way: queued, skipped by the server, and not sent; reason is why the rest were not sent',
  },
  partlyUnconfirmed: {
    id: 'devices.bulk.partlyUnconfirmed',
    defaultMessage:
      'Queued for {queued, plural, one {# device} other {# devices}}{skipped, plural, =0 {} other { (# skipped)}}; unconfirmed for {unconfirmed, plural, one {# device} other {# devices}}, which may have it already{rest, plural, =0 {} one {; not sent to # device} other {; not sent to # devices}}: {reason}',
    description:
      'A send to several devices whose answer was lost part-way: queued, skipped by the server, sent but not confirmed (the server may have queued it), and not sent; reason is the lost answer',
  },
  quietSelected: {
    id: 'devices.bulk.quietSelected',
    defaultMessage:
      '{count, plural, one {# of {total} selected devices is} other {# of {total} selected devices are}} outside their connectivity schedule and will wait until their window opens (or next safety check-in).',
  },
  quietGraceSelected: {
    id: 'devices.bulk.quietGraceSelected',
    defaultMessage:
      '{count, plural, one {# of {total} selected devices is} other {# of {total} selected devices are}} waiting for check-in after their connectivity window opened.',
  },
  quietSelectedExpires: {
    id: 'devices.bulk.quietSelectedExpires',
    defaultMessage:
      '{count, plural, one {# selected device is} other {# selected devices are}} outside their connectivity schedule. This command expires after 60 minutes, before the window opens for {expiring, plural, one {# device} other {# devices}}.',
  },
  quietInstallSelected: {
    id: 'devices.bulk.quietInstallSelected',
    defaultMessage:
      '{count, plural, one {# of {total} selected devices is} other {# of {total} selected devices are}} outside their connectivity schedule. APK downloads and installs wait until their connectivity window opens.',
  },
});

function bulkScheduleCounts(list: ReadonlyArray<BulkActionDevice>, ts: number, commandType?: string) {
  let quietCount = 0;
  let graceCount = 0;
  let expiringCount = 0;
  const ephemeral = Boolean(commandType && isEphemeralCommandType(commandType));
  for (const d of list) {
    if (isCurrentlyQuiet(d, ts)) {
      quietCount += 1;
      if (ephemeral && typeof d.quietUntil === 'number' && ts + EPHEMERAL_COMMAND_TTL_MS < d.quietUntil) {
        expiringCount += 1;
      }
    } else if (isInOpeningGrace(d.lastUpdate, d, ts)) {
      graceCount += 1;
    }
  }
  return { quietCount, graceCount, expiringCount };
}

export interface BulkActionDevice {
  id: number;
  configurationId?: number;
  quietFrom?: number | null;
  quietUntil?: number | null;
  lastUpdate?: number;
}

export function RunActionModal({
  open = true,
  deviceIds,
  devices,
  now,
  onClose,
  onDone,
}: {
  open?: boolean;
  deviceIds: number[];
  devices: ReadonlyArray<BulkActionDevice>;
  now?: number;
  onClose: () => void;
  /** After a command was queued (clears the selection). */
  onDone: () => void;
}) {
  const toast = useToast();
  const intl = useIntl();
  const n = deviceIds.length;
  const [clockNow, setClockNow] = useState<number>(() => Date.now());
  const [step, setStep] = useState<Step>({ kind: 'catalog' });
  const selectedDevices = useMemo(() => {
    const idSet = new Set(deviceIds);
    return devices.filter((d) => idSet.has(d.id));
  }, [deviceIds, devices]);

  const activeCommandType = step.kind === 'params' ? step.t.request.type : undefined;

  useEffect(() => {
    if (!open || now !== undefined) return;
    setClockNow(Date.now());
  }, [open, now, selectedDevices]);

  useEffect(() => {
    if (!open || now !== undefined) return;
    const boundary = nextScheduleBoundaryMs(selectedDevices, clockNow, activeCommandType);
    if (boundary === null) return;
    const waitMs = Math.max(10, boundary - Date.now() + 25);
    const id = window.setTimeout(() => setClockNow(Date.now()), waitMs);
    return () => window.clearTimeout(id);
  }, [open, now, clockNow, selectedDevices, activeCommandType]);

  const effectiveNow = now ?? clockNow;
  const quietDevices = useMemo(
    () => selectedDevices.filter((d) => isCurrentlyQuiet(d, effectiveNow)),
    [selectedDevices, effectiveNow],
  );
  const graceDevices = useMemo(
    () => selectedDevices.filter((d) => !isCurrentlyQuiet(d, effectiveNow) && isInOpeningGrace(d.lastUpdate, d, effectiveNow)),
    [selectedDevices, effectiveNow],
  );
  const [values, setValues] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const [appQuery, setAppQuery] = useState('');
  const library = useLibrary(step.kind === 'apps' || step.kind === 'kiosk');

  // kiosk step state
  const [mode, setMode] = useState<KioskChoice['mode']>('launcher');
  const [pkgs, setPkgs] = useState<Set<string>>(new Set());
  const [exitMode, setExitMode] = useState<KioskChoice['exitMode']>('gesture');
  const [password, setPassword] = useState('');
  // The PIN's error shows once the field is left, not while the first digits are typed.
  const [pinLeft, setPinLeft] = useState(false);

  // configured-kiosk step state
  const [groups, setGroups] = useState<KioskGroup[] | null>(null);
  const [groupsErr, setGroupsErr] = useState<string | null>(null);
  const [groupsAttempt, setGroupsAttempt] = useState(0);
  const [sendErr, setSendErr] = useState<string | null>(null);
  useEffect(() => {
    if (step.kind !== 'configured') return;
    let cancelled = false;
    setGroups(null);
    setGroupsErr(null);
    loadKioskGroups(deviceIds, devices)
      .then((g) => {
        if (!cancelled) setGroups(g);
      })
      .catch((e) => {
        if (!cancelled) setGroupsErr(errText(e) || 'request failed');
      });
    return () => {
      cancelled = true;
    };
  }, [step.kind, deviceIds, devices, groupsAttempt]);

  const finish = () => {
    onDone();
    onClose();
  };

  function scheduleWorsened(commandType?: string): boolean {
    if (now !== undefined) return false;
    const freshNow = Date.now();
    const rendered = bulkScheduleCounts(selectedDevices, effectiveNow, commandType);
    const fresh = bulkScheduleCounts(selectedDevices, freshNow, commandType);
    if (
      fresh.quietCount > rendered.quietCount ||
      fresh.expiringCount > rendered.expiringCount ||
      fresh.quietCount + fresh.graceCount > rendered.quietCount + rendered.graceCount
    ) {
      setClockNow(freshNow);
      return true;
    }
    return false;
  }

  async function run(t: CommandTemplateExt, vals: Record<string, string>, skipReCheck = false) {
    if (!skipReCheck && scheduleWorsened(t.request.type)) return;
    setBusy(true);
    try {
      const req = t.build ? t.build(vals) : t.request;
      const res = await bulkQueueCommand(deviceIds, req);
      const skipped = res.skipped?.length ?? 0;
      const text = `Queued for ${plural(res.queued)}` + (skipped ? ` (${skipped} skipped)` : '') + '.';
      toast.push(...bulkToast(intl, t.label, res.queued, skipped, text, res.withoutCapability?.length));
      finish();
    } catch (e) {
      toast.push('err', `${t.label} failed`, commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function runInstall(app: Application) {
    if (scheduleWorsened('app.install')) return;
    const spec = specForApp(app);
    if (!spec) {
      toast.push('err', 'Not installable', `${app.name} has no hosted APK.`);
      return;
    }
    setBusy(true);
    try {
      toast.push(...(await bulkInstall(intl, deviceIds, spec, app.name)));
      finish();
    } catch (e) {
      toast.push('err', 'Install failed', commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function enterKiosk() {
    if (scheduleWorsened('kiosk.enter')) return;
    setBusy(true);
    try {
      const choice: KioskChoice = { mode, packages: Array.from(pkgs), exitMode, password };
      // One command per configuration, each carrying that configuration's launcher theme (classic BulkKioskModal).
      const groups = new Map<number | undefined, number[]>();
      for (const id of deviceIds) {
        const cid = devices.find((d) => d.id === id)?.configurationId;
        groups.set(cid, [...(groups.get(cid) ?? []), id]);
      }
      const configs: Configuration[] = await getConfigurations().catch(() => []);
      let queued = 0;
      let skipped = 0;
      let sent = 0;
      let sending = 0;
      try {
        for (const [cid, ids] of groups) {
          const payload = buildKioskPayload(choice, kioskTheme(configs.find((c) => c.id === cid)));
          sending = ids.length;
          const res = await bulkQueueCommand(ids, { type: 'kiosk.enter', payload: JSON.stringify(payload) });
          queued += res.queued ?? 0;
          skipped += res.skipped?.length ?? 0;
          sent += ids.length;
        }
      } catch (e) {
        if (sent === 0) throw e;
        // Some configurations' devices already have it: say so, and why the rest don't. Every device is counted once.
        // When the answer was lost, the devices of that request may have it: they are unconfirmed, not "not sent", and
        // count as possibly queued for the toast's tone (red only when no device can have it).
        const reason = asSentence(commandErrorText(e));
        const unconfirmed = mayHaveBeenQueued(e) ? sending : 0;
        const rest = deviceIds.length - sent - unconfirmed;
        const text = unconfirmed
          ? intl.formatMessage(bulkModalMessages.partlyUnconfirmed, { queued, skipped, unconfirmed, rest, reason })
          : intl.formatMessage(bulkModalMessages.partlySent, { queued, skipped, rest, reason });
        toast.push(...bulkToast(intl, 'Custom kiosk', queued + unconfirmed, skipped + unconfirmed + rest, text));
        finish();
        return;
      }
      toast.push(...bulkToast(intl, 'Custom kiosk', queued, skipped, `Queued for ${plural(queued)}` + (skipped ? ` (${skipped} skipped)` : '') + '.'));
      finish();
    } catch (e) {
      toast.push('err', 'Custom kiosk failed', commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  /** One `kiosk.enter` for the devices whose configuration has a kiosk; the server fills in each one's own. */
  async function returnToConfiguredKiosk() {
    if (!groups) return;
    if (scheduleWorsened('kiosk.enter')) return;
    setBusy(true);
    setSendErr(null);
    const ready = groups.filter((g) => g.kiosk).flatMap((g) => g.ids);
    try {
      const res = await bulkQueueCommand(ready, { type: 'kiosk.enter', payload: CONFIGURED_KIOSK_COMMAND });
      const skipped = groups.filter((g) => !g.kiosk).reduce((n, g) => n + g.ids.length, 0) + (res.skipped?.length ?? 0);
      toast.push(
        ...bulkToast(
          intl,
          'Return to configured kiosk',
          res.queued ?? 0,
          skipped,
          `Queued for ${plural(res.queued ?? 0)}` + (skipped ? ` (${skipped} skipped)` : '') + '.',
        ),
      );
      finish();
    } catch (e) {
      setSendErr(`Couldn’t queue the command: ${asSentence(errText(e) || 'the server didn’t accept it')}`);
    } finally {
      setBusy(false);
    }
  }

  function pick(t: CommandTemplateExt) {
    // Inputs, confirmations, or any selected device currently in quiet hours or opening grace show the review step
    // first so the operator sees schedule delay / 60-minute expiry warnings before dispatch; everything else queues at once.
    const freshNow = now ?? Date.now();
    const fresh = bulkScheduleCounts(selectedDevices, freshNow, t.request.type);
    if (requiresActionDialog(t) || fresh.quietCount > 0 || fresh.graceCount > 0) {
      if (now === undefined) setClockNow(freshNow);
      setValues({});
      setStep({ kind: 'params', t });
      return;
    }
    void run(t, {}, true);
  }

  function togglePkg(pkg: string) {
    setPkgs((prev) => {
      if (mode === 'single') return new Set(prev.has(pkg) ? [] : [pkg]);
      const next = new Set(prev);
      if (next.has(pkg)) next.delete(pkg);
      else next.add(pkg);
      return next;
    });
  }
  function switchMode(m: KioskChoice['mode']) {
    setMode(m);
    if (m === 'single' && pkgs.size > 1) setPkgs(new Set([Array.from(pkgs)[0]]));
  }

  const filteredApps = useMemo(
    () => (library.apps ?? []).filter((a) => `${a.name} ${a.pkg}`.toLowerCase().includes(appQuery.toLowerCase())),
    [library.apps, appQuery],
  );

  const back = (
    <Button size="lg" disabled={busy} onClick={() => setStep({ kind: 'catalog' })}>
      Back
    </Button>
  );

  let title = `Run action on ${plural(n)}`;
  let description: string | undefined;
  let body: ReactNode;
  let footer: ReactNode;

  if (step.kind === 'catalog') {
    const templateItem = (key: string) => {
      const t = BULK_TEMPLATE_BY_KEY[key];
      if (!t) return null;
      return (
        <ActionPickerTile
          key={t.key}
          label={t.label}
          description={t.description}
          icon={iconForTemplate(t.key)}
          danger={t.danger}
          disabled={busy}
          onClick={() => pick(t)}
        />
      );
    };

    body = (
      <div className="v2-bulkmodal__catalog">
        <ActionGroup title={intl.formatMessage(bulkActionPickerMessages.sectionNotify)}>
          {templateItem('alert')}
          {templateItem('lockscreen-message')}
          {templateItem('ring')}
          {templateItem('ring-stop')}
        </ActionGroup>
        <ActionGroup title={intl.formatMessage(bulkActionPickerMessages.sectionKiosk)}>
          <ActionPickerTile
            label={intl.formatMessage(bulkActionPickerMessages.returnKioskLabel)}
            description={intl.formatMessage(bulkActionPickerMessages.returnKioskDesc)}
            icon={<IconEnterKiosk size={16} />}
            disabled={busy}
            onClick={() => {
              setSendErr(null);
              setStep({ kind: 'configured' });
            }}
          />
          <ActionPickerTile
            label={intl.formatMessage(bulkActionPickerMessages.customKioskLabel)}
            description={intl.formatMessage(bulkActionPickerMessages.customKioskDesc)}
            icon={<IconEnterKiosk size={16} />}
            disabled={busy}
            onClick={() => setStep({ kind: 'kiosk' })}
          />
          {templateItem('kiosk-exit')}
          {templateItem('kiosk-clear-lockout')}
        </ActionGroup>
        <ActionGroup title={intl.formatMessage(bulkActionPickerMessages.sectionAppsConnectivity)}>
          <ActionPickerTile
            label={intl.formatMessage(bulkActionPickerMessages.installAppLabel)}
            description={intl.formatMessage(bulkActionPickerMessages.installAppDesc)}
            icon={<IconDownload size={16} />}
            disabled={busy}
            onClick={() => setStep({ kind: 'apps' })}
          />
          {templateItem('power-always')}
          {templateItem('power-adaptive')}
          {templateItem('location-active')}
          {templateItem('location-passive')}
        </ActionGroup>
        <ActionGroup title={intl.formatMessage(bulkActionPickerMessages.sectionPowerSecurity)} danger>
          {templateItem('lock')}
          {templateItem('reboot')}
        </ActionGroup>
      </div>
    );
    footer = (
      <Button size="lg" disabled={busy} onClick={onClose}>
        Close
      </Button>
    );
  } else if (step.kind === 'params') {
    const t = step.t;
    const missing = t.params?.find((p) => p.required && !values[p.key]);
    const expiringCount = isEphemeralCommandType(t.request.type)
      ? quietDevices.filter(
          (d) => typeof d.quietUntil === 'number' && effectiveNow + EPHEMERAL_COMMAND_TTL_MS < d.quietUntil,
        ).length
      : 0;
    title = t.titleMessage ? intl.formatMessage(t.titleMessage) : (t.title ?? t.label);
    description = t.description;
    body = (
      <>
        <p className="v2-bulkmodal__text">
          This will run on <strong>{plural(n)}</strong>.
        </p>
        {quietDevices.length > 0 ? (
          <Callout tone="warn" role="alert" icon={<IconWarning size={16} />}>
            {expiringCount > 0
              ? intl.formatMessage(bulkModalMessages.quietSelectedExpires, {
                  count: quietDevices.length,
                  expiring: expiringCount,
                })
              : intl.formatMessage(bulkModalMessages.quietSelected, {
                  count: quietDevices.length,
                  total: n,
                })}
          </Callout>
        ) : graceDevices.length > 0 ? (
          <Callout tone="warn" role="alert" icon={<IconWarning size={16} />}>
            {intl.formatMessage(bulkModalMessages.quietGraceSelected, {
              count: graceDevices.length,
              total: n,
            })}
          </Callout>
        ) : null}
        {t.params?.map((p) =>
          p.kind === 'password' ? (
            <Field key={p.key} label={p.label}>
              <PasswordInput
                placeholder={p.placeholder}
                value={values[p.key] ?? ''}
                onChange={(e) => setValues((v) => ({ ...v, [p.key]: e.target.value }))}
              />
            </Field>
          ) : (
            <Field key={p.key} label={p.required ? p.label : `${p.label} (optional)`}>
              <Input
                type={p.kind === 'number' ? 'number' : 'text'}
                placeholder={p.placeholder}
                required={p.required}
                value={values[p.key] ?? ''}
                onChange={(e) => setValues((v) => ({ ...v, [p.key]: e.target.value }))}
              />
            </Field>
          ),
        )}
      </>
    );
    footer = (
      <>
        {back}
        <Button
          size="lg"
          variant={t.group === 'destructive' ? 'danger-primary' : 'primary'}
          disabled={!!missing}
          disabledReason={
            missing ? (
              <FormattedMessage id="devices.bulk.blocked.param" defaultMessage="Fill in {field}." values={{ field: missing.label }} />
            ) : undefined
          }
          pending={busy}
          pendingLabel="Queueing"
          onClick={() => {
            void run(t, values);
          }}
        >
          {t.danger ? `${t.label} ${plural(n)}` : `Send to ${plural(n)}`}
        </Button>
      </>
    );
  } else if (step.kind === 'apps') {
    title = `Install app on ${plural(n)}`;
    body = (
      <>
        {quietDevices.length > 0 ? (
          <Callout tone="warn" icon={<IconWarning size={16} />}>
            {intl.formatMessage(bulkModalMessages.quietInstallSelected, { count: quietDevices.length, total: n })}
          </Callout>
        ) : null}
        <SearchInput aria-label="Filter apps" placeholder="Filter apps" value={appQuery} onChange={setAppQuery} />
        <LibraryState apps={library.apps} err={library.err} empty={filteredApps.length === 0} />
        {filteredApps.length > 0 ? (
          <div className="v2-bulkmodal__grid">
            {filteredApps.map((a) => (
              <Tooltip key={a.id ?? a.pkg} content={a.pkg}>
                <Button
                  className="v2-btn--wrap"
                  disabled={busy}
                  onClick={() => {
                    void runInstall(a);
                  }}
                >
                  {a.name}
                  {a.version ? ` (${a.version})` : ''}
                </Button>
              </Tooltip>
            ))}
          </div>
        ) : null}
      </>
    );
    footer = back;
  } else if (step.kind === 'configured') {
    const ready = groups?.filter((g) => g.kiosk) ?? [];
    const readyCount = ready.reduce((k, g) => k + g.ids.length, 0);
    // Until the configurations answer, the count is unknown: no "0 devices", and no "none has a kiosk"
    const known = groups !== null && !groupsErr;
    title = 'Return to configured kiosk?';
    description = 'Each device goes back into the kiosk its configuration defines. Devices without one are skipped.';
    body = (
      <>
        {quietDevices.length > 0 ? (
          <Callout tone="warn" icon={<IconWarning size={16} />}>
            {intl.formatMessage(bulkModalMessages.quietSelected, { count: quietDevices.length, total: n })}
          </Callout>
        ) : null}
        {groupsErr ? (
          <ErrorState thing="the configurations’ kiosks" detail={groupsErr} onRetry={() => setGroupsAttempt((k) => k + 1)} />
        ) : !groups ? (
          <SkeletonRows compact count={2} label="Loading the configurations’ kiosks" />
        ) : (
          <ul className="v2-bulkmodal__kiosks" aria-label="By configuration">
            {groups.map((g) => (
              <li key={g.key} className={g.kiosk ? undefined : 'is-skipped'}>
                <strong>{g.name}</strong> · {plural(g.ids.length)}:{' '}
                {g.kiosk ? (
                  <>
                    {configuredKioskSummary(g.kiosk)}
                    {g.kiosk.mainAppLeftOut ? '. Its main app isn’t set to Install and shown in kiosk, so the kiosk leaves it out' : ''}
                  </>
                ) : (
                  `skipped, ${g.skip}`
                )}
              </li>
            ))}
          </ul>
        )}
        {sendErr ? (
          <Callout tone="alert" role="alert">
            {sendErr}
          </Callout>
        ) : null}
      </>
    );
    footer = (
      <>
        {back}
        <Button
          size="lg"
          variant="primary"
          disabled={readyCount === 0}
          disabledReason={
            groupsErr ? (
              <FormattedMessage
                id="devices.bulk.blocked.kiosksFailed"
                defaultMessage="The configurations’ kiosks couldn’t be loaded."
              />
            ) : !groups ? (
              <FormattedMessage id="devices.bulk.blocked.kiosksLoading" defaultMessage="Loading the configurations’ kiosks." />
            ) : (
              <FormattedMessage
                id="devices.bulk.blocked.noKiosk"
                defaultMessage="None of these devices has a kiosk in its configuration."
              />
            )
          }
          pending={busy}
          pendingLabel="Queueing"
          onClick={() => {
            void returnToConfiguredKiosk();
          }}
        >
          {known ? (
            `Return ${plural(readyCount)} to configured kiosk`
          ) : (
            <FormattedMessage id="devices.bulk.returnKiosk" defaultMessage="Return to configured kiosk" />
          )}
        </Button>
      </>
    );
  } else {
    // A custom kiosk's PIN is new: it follows the configurations' rule.
    const pinError = exitPinValid(password) ? undefined : EXIT_PIN_RULE;
    const blockedBy = kioskBlocker(pkgs.size, mode, pinError);
    const blocker = blockedBy ? <FormattedMessage {...blockedBy} /> : undefined;
    title = `Custom kiosk on ${plural(n)}`;
    description = 'A one-time kiosk with apps you pick now. The devices’ configurations don’t define it.';
    body = (
      <>
        {quietDevices.length > 0 ? (
          <Callout tone="warn" icon={<IconWarning size={16} />}>
            {intl.formatMessage(bulkModalMessages.quietSelected, { count: quietDevices.length, total: n })}
          </Callout>
        ) : null}
        <Segmented
          aria-label="Kiosk mode"
          value={mode}
          onChange={switchMode}
          options={[
            { value: 'launcher', label: 'Allowed apps (launcher grid)' },
            { value: 'single', label: 'Pin a single app' },
          ]}
        />
        <SearchInput aria-label="Filter Library apps" placeholder="Filter Library apps" value={appQuery} onChange={setAppQuery} />
        <LibraryState apps={library.apps} err={library.err} empty={filteredApps.length === 0} />
        {filteredApps.length > 0 ? (
          // I8: one row per app, its checkbox first (as the device page's custom kiosk).
          <div className="v2-bulkmodal__apps" role="group" aria-label={mode === 'single' ? 'App to pin' : 'Allowed apps'}>
            {filteredApps.map((a) => {
              const on = pkgs.has(a.pkg);
              return (
                <label key={a.id ?? a.pkg} className={`v2-bulkmodal__app${on ? ' is-on' : ''}`}>
                  <Checkbox checked={on} disabled={busy} onChange={() => togglePkg(a.pkg)} />
                  <span className="v2-bulkmodal__appmeta">
                    <span className="v2-bulkmodal__appname">{a.name}</span>
                    <span className="v2-bulkmodal__apppkg">{a.pkg}</span>
                  </span>
                </label>
              );
            })}
          </div>
        ) : null}
        <Field label="Exit mode">
          <Select value={exitMode} onChange={(e) => setExitMode(e.target.value as KioskChoice['exitMode'])}>
            <option value="gesture">Gesture</option>
            <option value="visible">Visible button</option>
            <option value="remote">Remote only</option>
          </Select>
        </Field>
        <Field
          label="Kiosk exit PIN"
          help={pinLeft && pinError ? undefined : '6 to 12 digits'}
          error={pinLeft ? pinError : undefined}
        >
          <Tooltip content={EXIT_PIN_HELP}>
            <PasswordInput
              value={password}
              autoComplete="new-password"
              inputMode="numeric"
              toggleLabel="Show PIN"
              placeholder={EXIT_PIN_PLACEHOLDER}
              onChange={(e) => setPassword(e.target.value)}
              onBlur={() => setPinLeft(true)}
            />
          </Tooltip>
        </Field>
      </>
    );
    footer = (
      <>
        {back}
        <Button
          size="lg"
          variant="primary"
          disabled={!!blocker}
          disabledReason={blocker}
          pending={busy}
          pendingLabel="Queueing"
          onClick={() => {
            void enterKiosk();
          }}
        >
          {`Enter kiosk on ${plural(n)}`}
        </Button>
      </>
    );
  }

  return (
    <Modal
      open={open}
      onClose={busy ? () => undefined : onClose}
      title={title}
      description={description}
      size={step.kind === 'catalog' ? 'lg' : undefined}
      dismissOnBackdrop={step.kind === 'catalog'}
      // A kiosk's picks and PIN stay across Back (an action's inputs don't: picking it again clears them).
      dirty={!busy && ((step.kind === 'params' && Object.values(values).some(Boolean)) || pkgs.size > 0 || password !== '')}
      footer={footer}
    >
      {body}
    </Modal>
  );
}

function ActionGroup({ title, danger, children }: { title: string; danger?: boolean; children: ReactNode }) {
  return (
    <section className={cx('v2-bulkmodal__group', danger && 'is-danger')} aria-label={title}>
      <Eyebrow as="h3">{title}</Eyebrow>
      <div className="v2-bulkmodal__picker">{children}</div>
    </section>
  );
}

function ActionPickerTile({
  label,
  description,
  icon,
  danger,
  disabled,
  onClick,
}: {
  label: string;
  description: string;
  icon: ReactNode;
  danger?: boolean;
  disabled?: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      className={cx('v2-actioncard', danger && 'is-danger')}
      disabled={disabled}
      onClick={onClick}
    >
      <span className="v2-actioncard__icon" aria-hidden="true">
        {icon}
      </span>
      <span className="v2-actioncard__body">
        <span className="v2-actioncard__title">{label}</span>{' '}
        <span className="v2-actioncard__desc">{description}</span>
      </span>
    </button>
  );
}

function LibraryState({ apps, err, empty }: { apps: Application[] | null; err: string | null; empty: boolean }) {
  if (err) return <ErrorState thing="the library" detail={err} />;
  if (!apps) return <SkeletonRows compact count={4} label="Loading the library" />;
  if (empty)
    return (
      <EmptyState bare title={apps.length ? 'No apps match' : 'No apps in the library yet'}>
        {apps.length ? 'Try another name or package.' : 'Add apps under Apps first.'}
      </EmptyState>
    );
  return null;
}

// ---------------------------------------------------------------------------------------------------------------
// Change configuration
// ---------------------------------------------------------------------------------------------------------------

export function ChangeConfigurationModal({
  open = true,
  ids,
  devices,
  configurations,
  configurationsError,
  label,
  onClose,
  onDone,
}: {
  open?: boolean;
  ids: number[];
  /** Optional device metadata (id + prior configurationId) for blast-radius summary and UndoBar revert. */
  devices?: ReadonlyArray<{ id: number; configurationId?: number | null }>;
  /** Every configuration, sorted by name. */
  configurations: ConfigurationSummary[];
  /** Shown instead of the choices when the configurations could not be loaded (the list is then empty). */
  configurationsError?: string | null;
  /** "KSK-0151" for a single device from its menu; otherwise "N devices". */
  label?: string;
  onClose: () => void;
  onDone: () => void | Promise<void>;
}) {
  const toast = useToast();
  const undo = useUndo();
  const intl = useIntl();
  const [target, setTarget] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const n = ids.length;
  const targetId = target ? Number(target) : null;
  const targetName = targetId != null ? (configurations.find((c) => c.id === targetId)?.name ?? 'configuration') : '';

  const breakdown = useMemo(() => {
    const byPrior = new Map<number | null, number[]>();
    let alreadyOnTarget = 0;
    if (devices && devices.length > 0) {
      const lookup = new Map(devices.map((d) => [d.id, d.configurationId ?? null]));
      for (const id of ids) {
        if (!lookup.has(id)) continue;
        const prev = lookup.get(id) ?? null;
        if (targetId != null && prev === targetId) {
          alreadyOnTarget += 1;
          continue;
        }
        const list = byPrior.get(prev);
        if (list) list.push(id);
        else byPrior.set(prev, [id]);
      }
    }
    const priorGroups = Array.from(byPrior.entries())
      .map(([cid, groupIds]) => ({
        cid,
        ids: groupIds,
        name:
          cid == null
            ? intl.formatMessage(bulkActionPickerMessages.moveUnassigned)
            : (configurations.find((c) => c.id === cid)?.name ?? `#${cid}`),
      }))
      .sort((a, b) => b.ids.length - a.ids.length || a.name.localeCompare(b.name));
    const revertible = priorGroups.filter((g): g is { cid: number; ids: number[]; name: string } => g.cid !== null);
    const unassignedCount = byPrior.get(null)?.length ?? 0;
    return { priorGroups, revertible, unassignedCount, alreadyOnTarget };
  }, [devices, ids, targetId, configurations, intl]);

  async function apply() {
    if (targetId == null || busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    try {
      await bulkSetConfiguration(ids, targetId);
      const { revertible, unassignedCount } = breakdown;
      const revertCount = revertible.reduce((sum, g) => sum + g.ids.length, 0);
      onClose();
      await onDone();
      if (revertCount > 0) {
        const fromSummary = revertible.map((g) => (revertible.length === 1 ? g.name : `${g.name} (${g.ids.length})`)).join(', ');
        undo.show({
          title: intl.formatMessage(bulkActionPickerMessages.moveUndoTitleVars, { count: n, name: targetName }),
          detail:
            unassignedCount > 0
              ? intl.formatMessage(bulkActionPickerMessages.moveUndoDetailWithUnassignedVars, {
                  from: fromSummary,
                  unassigned: unassignedCount,
                  name: targetName,
                })
              : intl.formatMessage(bulkActionPickerMessages.moveUndoDetailVars, { from: fromSummary }),
          onUndo: async () => {
            let restoredCount = 0;
            try {
              for (const g of revertible) {
                await bulkSetConfiguration(g.ids, g.cid);
                restoredCount += g.ids.length;
              }
              await onDone();
              toast.push(
                'ok',
                intl.formatMessage(bulkActionPickerMessages.moveUndoRestored),
                intl.formatMessage(bulkActionPickerMessages.moveUndoRestoredVars, { count: revertCount }),
              );
            } catch (err) {
              if (restoredCount > 0) {
                await onDone();
                const detail = apiErrorText(err);
                const partial = intl.formatMessage(bulkActionPickerMessages.moveUndoPartialVars, {
                  restored: restoredCount,
                  total: revertCount,
                });
                toast.push(
                  'err',
                  intl.formatMessage(bulkActionPickerMessages.moveUndoFailed),
                  detail ? `${partial} ${detail}` : partial,
                );
              } else {
                const detail = bulkErrorText(err, 'configuration');
                toast.push('err', intl.formatMessage(bulkActionPickerMessages.moveUndoFailed), detail);
              }
            }
          },
        });
      } else {
        toast.push('ok', 'Configuration changed', `${plural(n)} → ${targetName}.`);
      }
    } catch (e) {
      toast.push('err', 'Change failed', bulkErrorText(e, 'configuration') || 'The server didn’t accept the change.');
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }

  const needsBlastConfirm = n > 1;

  if (confirming && needsBlastConfirm && targetId != null) {
    return (
      <Modal
        open={open}
        size="sm"
        role="alertdialog"
        onClose={busy ? () => undefined : onClose}
        title={intl.formatMessage(bulkActionPickerMessages.moveConfirmTitleVars, { count: n, name: targetName })}
        footer={
          <>
            <Button size="lg" disabled={busy} onClick={() => setConfirming(false)}>
              {intl.formatMessage(bulkActionPickerMessages.moveBack)}
            </Button>
            <Button
              size="lg"
              variant="primary"
              pending={busy}
              pendingLabel={intl.formatMessage(bulkActionPickerMessages.movePending)}
              onClick={() => {
                void apply();
              }}
            >
              {intl.formatMessage(bulkActionPickerMessages.moveConfirmButtonVars, { count: n })}
            </Button>
          </>
        }
      >
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          {intl.formatMessage(bulkActionPickerMessages.moveConfirmSummaryVars, { count: n, name: targetName })}
        </Callout>
        {breakdown.priorGroups.length > 0 ? (
          <ul className="v2-bulkmodal__blast">
            {breakdown.priorGroups.map((g) => (
              <li key={String(g.cid ?? 'none')}>
                <strong>{g.name}</strong> ·{' '}
                {intl.formatMessage(bulkActionPickerMessages.moveBlastCountVars, { count: g.ids.length })} →{' '}
                <strong>{targetName}</strong>
              </li>
            ))}
          </ul>
        ) : null}
        {breakdown.alreadyOnTarget > 0 ? (
          <p className="v2-bulkmodal__note">
            {intl.formatMessage(bulkActionPickerMessages.moveAlreadyOnTargetVars, { count: breakdown.alreadyOnTarget })}
          </p>
        ) : null}
      </Modal>
    );
  }

  return (
    <Modal
      open={open}
      size="sm"
      onClose={busy ? () => undefined : onClose}
      title="Change configuration"
      description={`${label ?? plural(n)} ${n === 1 ? 'takes' : 'take'} the new configuration at the next check-in.`}
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onClose}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="primary"
            disabled={!target}
            disabledReason={
              <FormattedMessage id="devices.bulk.blocked.configuration" defaultMessage="Pick a configuration." />
            }
            pending={busy}
            pendingLabel={intl.formatMessage(bulkActionPickerMessages.movePending)}
            onClick={() => {
              if (needsBlastConfirm) setConfirming(true);
              else void apply();
            }}
          >
            {needsBlastConfirm ? intl.formatMessage(bulkActionPickerMessages.moveContinue) : 'Move'}
          </Button>
        </>
      }
    >
      {configurationsError ? (
        <Callout tone="alert" role="alert">
          {configurationsError}
        </Callout>
      ) : null}
      <Field label="Configuration">
        <Select
          value={target}
          disabled={!!configurationsError}
          onChange={(e) => {
            setTarget(e.target.value);
            setConfirming(false);
          }}
        >
          <option value="">Select a configuration</option>
          {configurations.map((c) => (
            <option key={c.id} value={String(c.id)}>
              {c.name}
            </option>
          ))}
        </Select>
      </Field>
    </Modal>
  );
}

// ---------------------------------------------------------------------------------------------------------------
// Delete
// ---------------------------------------------------------------------------------------------------------------

export function DeleteDevicesModal({
  open = true,
  ids,
  label,
  onClose,
  onDone,
}: {
  open?: boolean;
  ids: number[];
  label?: string;
  onClose: () => void;
  /** After a delete: `remaining` are the ids that weren't deleted (kept selected), none when all went. */
  onDone: (remaining?: number[]) => void | Promise<void>;
}) {
  const toast = useToast();
  const [busy, setBusy] = useState(false);
  const n = ids.length;

  async function apply() {
    setBusy(true);
    try {
      await deleteDevicesBulk(ids);
      toast.push('ok', n === 1 ? 'Device deleted' : 'Devices deleted', `${label && n === 1 ? label : plural(n)} removed.`);
      onClose();
      await onDone();
    } catch (e) {
      const partial = bulkDeletePartial(e);
      if (partial && partial.deleted.length > 0 && partial.notDeleted.length > 0) {
        // Some went: close, refresh the list, and keep the rest selected to try again.
        const left = partial.notDeleted.length;
        toast.push(
          'err',
          `${plural(left)} not deleted`,
          `${plural(partial.deleted.length)} deleted. ${left === 1 ? 'The other is' : `The other ${left} are`} still ` +
            'selected: delete again to retry.',
        );
        onClose();
        await onDone(partial.notDeleted);
      } else {
        // Nothing went: a plain failure. The dialog stays, and Delete retries (a device already gone counts).
        toast.push('err', n === 1 ? 'Device not deleted' : 'Devices not deleted',
          partial ? 'Try again.' : bulkErrorText(e) || 'The server didn’t accept the delete. Try again.');
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      open={open}
      size="sm"
      role="alertdialog"
      onClose={busy ? () => undefined : onClose}
      title={n === 1 ? 'Delete device?' : `Delete ${plural(n)}?`}
      description={
        n === 1
          ? 'Removes it from MDMesh with its commands, events and locations. To manage it again, enroll it again.'
          : 'Removes them from MDMesh with their commands, events and locations. To manage them again, enroll them again.'
      }
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onClose}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="danger-primary"
            className="v2-btn--wrap"
            pending={busy}
            pendingLabel="Deleting"
            onClick={() => {
              void apply();
            }}
          >
            {`Delete ${label && n === 1 ? label : plural(n)}`}
          </Button>
        </>
      }
    />
  );
}
