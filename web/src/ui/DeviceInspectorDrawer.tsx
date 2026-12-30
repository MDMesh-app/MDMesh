import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { defineMessages, useIntl, type IntlShape, type MessageDescriptor, type NoMessageValues } from 'react-intl';
import { Link } from 'react-router';
import {
  ACTION_TEMPLATES,
  cancelCommand,
  capabilityWaitText,
  commandErrorText,
  forceSync,
  getDeviceState,
  listCommandHistory,
  queueCommand,
  type CommandHistoryItem,
  type CommandTemplateExt,
  type DeviceState,
} from '../api/commands';
import type { ConfigurationSummary } from '../api/configurations';
import { bulkSetConfiguration, type DeviceView } from '../api/devices';
import { getTelemetry, type TelemetrySnapshot } from '../api/telemetry';
import { apiErrorText } from '../api/errorText';
import { notConnected } from '../data/presence';
import {
  effectiveQuietWindow,
  formatQuietOpeningTime,
  isCurrentlyQuiet,
  isInOpeningGrace,
  presenceOf,
  scheduleDelayFor,
  type Presence,
} from '../data/fleetHealth';
import { useNow } from '../data/useNow';
import { useSyncNow } from '../data/useSyncNow';
import { CORE_PAGE_ACCESS } from '../ext/core/access';
import { usePermission } from '../ext/permissions';
import { paths } from '../routes';
import { ActionDialog } from './ActionDialog';
import { ProgressBar, batteryTone } from './Bars';
import { Button, IconButton, LinkButton } from './Button';
import { cx } from './cx';
import { DeviceTile, deriveDeviceKind } from './DeviceGlyph';
import { PresenceStatus } from './DeviceCells';
import { RelativeTime } from './RelativeTime';
import { orDash } from './format';
import {
  IconBattery,
  IconChevronDown,
  IconClose,
  IconLock,
  IconPower,
  IconRing,
  IconStopRing,
  IconSync,
} from './icons';
import { Select } from './Input';
import { LiveChannelBadge } from './LiveChannelBadge';
import { Reveal } from './Reveal';
import { StatusPill, type StatusKind } from './Status';
import { useToast } from './toast';
import { useUndo } from './UndoBar';
import { useStickyValue } from './useStickyValue';
import './DeviceInspectorDrawer.css';

export interface DeviceInspectorDrawerProps {
  device: DeviceView | null;
  configurations: ConfigurationSummary[];
  configName?: string;
  presence?: Presence;
  syncReason?: string;
  canEdit: boolean;
  /** 'docked' pushes page content left from the right edge; 'container' overlays its parent; 'viewport' pins to window. */
  placement?: 'viewport' | 'container' | 'docked';
  /** For docked placement, keeps the closing device visible while the grid column glides shut. */
  open?: boolean;
  /** Optional list position for stepping through devices without closing the drawer. */
  position?: { index: number; total: number; onPrev: () => void; onNext: () => void };
  onClose: () => void;
  /** Called after a mutation (such as moving configurations) so the parent list refreshes. */
  onMutated?: () => void | Promise<void>;
}

interface StreamItem {
  id: string;
  type: string;
  status: string;
  detail?: string | null;
  subject?: string | null;
  createdAt?: number;
  completedAt?: number;
  local?: boolean;
}

const inspectorMessages = defineMessages<
  Record<
    | 'cmdSync'
    | 'cmdLock'
    | 'cmdReboot'
    | 'cmdRing'
    | 'cmdRingStop'
    | 'cmdPowerMode'
    | 'cmdLocationMode'
    | 'cmdConfigApply'
    | 'cmdAppInstall'
    | 'cmdAppUninstall'
    | 'cmdKioskEnter'
    | 'cmdKioskExit'
    | 'stateDone'
    | 'stateFailed'
    | 'stateDelivered'
    | 'stateQueued'
    | 'stateExpired'
    | 'syncNextCheckIn'
    | 'syncWakeLive'
    | 'unassigned'
    | 'undoFailed'
    | 'changeFailed'
    | 'prevDevice'
    | 'nextDevice'
    | 'close'
    | 'seenPrefix'
    | 'vitalsLabel'
    | 'battery'
    | 'charging'
    | 'android'
    | 'hardware'
    | 'kioskUnit'
    | 'agentIp'
    | 'configuration'
    | 'editPolicy'
    | 'deviceConfigLabel'
    | 'quickActions'
    | 'syncing'
    | 'syncNow'
    | 'ringing'
    | 'ring'
    | 'stopRinging'
    | 'stopping'
    | 'cancelRing'
    | 'cancelling'
    | 'lock'
    | 'reboot'
    | 'cancel'
    | 'cancelFailed'
    | 'commandStreamLabel'
    | 'commandStreamTitle'
    | 'updating'
    | 'loadingCommands'
    | 'noRecentCommands'
    | 'openFullPage'
    | 'waitingCheckIn',
    NoMessageValues
  > & {
    waitingCapability: { capability: string };
    actionQueued: { action: string };
    actionFailed: { action: string };
    cmdCancelled: { action: string };
    configNumberFallback: { id: number };
    movedTitle: { number: string; name: string };
    movedDetail: { name: string };
    restoredTitle: { number: string };
    restoredDetail: { name: string };
    assignedTitle: { name: string };
    assignedDetail: { number: string };
    inspectLabel: { title: string };
    agentVersion: { version: string };
    opensAt: { time: string };
  }
>({
  cmdSync: { id: 'ui.deviceInspector.cmd.sync', defaultMessage: 'Sync configuration' },
  cmdLock: { id: 'ui.deviceInspector.cmd.lock', defaultMessage: 'Lock screen' },
  cmdReboot: { id: 'ui.deviceInspector.cmd.reboot', defaultMessage: 'Reboot device' },
  cmdRing: { id: 'ui.deviceInspector.cmd.ring', defaultMessage: 'Ring device' },
  cmdRingStop: { id: 'ui.deviceInspector.cmd.ringStop', defaultMessage: 'Stop ringing' },
  cmdPowerMode: { id: 'ui.deviceInspector.cmd.powerMode', defaultMessage: 'Connection mode' },
  cmdLocationMode: { id: 'ui.deviceInspector.cmd.locationMode', defaultMessage: 'Location mode' },
  cmdConfigApply: { id: 'ui.deviceInspector.cmd.configApply', defaultMessage: 'Apply configuration' },
  cmdAppInstall: { id: 'ui.deviceInspector.cmd.appInstall', defaultMessage: 'Install app' },
  cmdAppUninstall: { id: 'ui.deviceInspector.cmd.appUninstall', defaultMessage: 'Uninstall app' },
  cmdKioskEnter: { id: 'ui.deviceInspector.cmd.kioskEnter', defaultMessage: 'Enter kiosk' },
  cmdKioskExit: { id: 'ui.deviceInspector.cmd.kioskExit', defaultMessage: 'Exit kiosk' },
  stateDone: { id: 'ui.deviceInspector.state.done', defaultMessage: 'Done' },
  stateFailed: { id: 'ui.deviceInspector.state.failed', defaultMessage: 'Failed' },
  stateDelivered: { id: 'ui.deviceInspector.state.delivered', defaultMessage: 'Delivered' },
  stateQueued: { id: 'ui.deviceInspector.state.queued', defaultMessage: 'Queued' },
  stateExpired: { id: 'ui.deviceInspector.state.expired', defaultMessage: 'Expired' },
  syncNextCheckIn: { id: 'ui.deviceInspector.sync.nextCheckIn', defaultMessage: 'Will apply at next check-in.' },
  syncWakeLive: { id: 'ui.deviceInspector.sync.wakeLive', defaultMessage: 'Wake delivered to live connection.' },
  waitingCapability: { id: 'ui.deviceInspector.cmd.waitingCapability', defaultMessage: 'Waiting for capability {capability}' },
  actionQueued: { id: 'ui.deviceInspector.cmd.queued', defaultMessage: '{action} queued' },
  actionFailed: { id: 'ui.deviceInspector.cmd.failed', defaultMessage: '{action} failed' },
  cmdCancelled: { id: 'ui.deviceInspector.cmd.cancelled', defaultMessage: '{action} cancelled' },
  cancelFailed: { id: 'ui.deviceInspector.cmd.cancelFailed', defaultMessage: 'Couldn’t cancel command' },
  configNumberFallback: { id: 'ui.deviceInspector.config.numberFallback', defaultMessage: 'Configuration #{id}' },
  unassigned: { id: 'ui.deviceInspector.config.unassigned', defaultMessage: 'Unassigned' },
  movedTitle: { id: 'ui.deviceInspector.config.movedTitle', defaultMessage: 'Moved {number} to {name}' },
  movedDetail: { id: 'ui.deviceInspector.config.movedDetail', defaultMessage: 'Previously on {name}' },
  restoredTitle: { id: 'ui.deviceInspector.config.restoredTitle', defaultMessage: 'Restored {number}' },
  restoredDetail: { id: 'ui.deviceInspector.config.restoredDetail', defaultMessage: 'Moved back to {name}.' },
  undoFailed: { id: 'ui.deviceInspector.config.undoFailed', defaultMessage: 'Could not undo configuration change' },
  assignedTitle: { id: 'ui.deviceInspector.config.assignedTitle', defaultMessage: 'Assigned {name}' },
  assignedDetail: { id: 'ui.deviceInspector.config.assignedDetail', defaultMessage: 'Updated {number}.' },
  changeFailed: { id: 'ui.deviceInspector.config.changeFailed', defaultMessage: 'Could not change configuration' },
  inspectLabel: { id: 'ui.deviceInspector.label', defaultMessage: 'Inspect {title}' },
  prevDevice: { id: 'ui.deviceInspector.prevDevice', defaultMessage: 'Previous device' },
  nextDevice: { id: 'ui.deviceInspector.nextDevice', defaultMessage: 'Next device' },
  close: { id: 'ui.deviceInspector.close', defaultMessage: 'Close inspector' },
  seenPrefix: { id: 'ui.deviceInspector.seenPrefix', defaultMessage: 'Seen ' },
  vitalsLabel: { id: 'ui.deviceInspector.vitals.label', defaultMessage: 'Device vitals' },
  battery: { id: 'ui.deviceInspector.vitals.battery', defaultMessage: 'Battery' },
  charging: { id: 'ui.deviceInspector.vitals.charging', defaultMessage: ' · Charging' },
  android: { id: 'ui.deviceInspector.vitals.android', defaultMessage: 'Android' },
  hardware: { id: 'ui.deviceInspector.vitals.hardware', defaultMessage: 'Hardware' },
  kioskUnit: { id: 'ui.deviceInspector.vitals.kioskUnit', defaultMessage: 'Kiosk unit' },
  agentIp: { id: 'ui.deviceInspector.vitals.agentIp', defaultMessage: 'Agent / IP' },
  agentVersion: { id: 'ui.deviceInspector.vitals.agentVersion', defaultMessage: 'v{version}' },
  configuration: { id: 'ui.deviceInspector.config.title', defaultMessage: 'Configuration' },
  editPolicy: { id: 'ui.deviceInspector.config.editPolicy', defaultMessage: 'Edit policy ↗' },
  deviceConfigLabel: { id: 'ui.deviceInspector.config.selectLabel', defaultMessage: 'Device configuration' },
  quickActions: { id: 'ui.deviceInspector.actions.title', defaultMessage: 'Quick actions' },
  syncing: { id: 'ui.deviceInspector.actions.syncing', defaultMessage: 'Syncing' },
  syncNow: { id: 'ui.deviceInspector.actions.syncNow', defaultMessage: 'Sync now' },
  ringing: { id: 'ui.deviceInspector.actions.ringing', defaultMessage: 'Ringing' },
  ring: { id: 'ui.deviceInspector.actions.ring', defaultMessage: 'Ring' },
  stopRinging: { id: 'ui.deviceInspector.actions.stopRinging', defaultMessage: 'Stop ringing' },
  stopping: { id: 'ui.deviceInspector.actions.stopping', defaultMessage: 'Stopping' },
  cancelRing: { id: 'ui.deviceInspector.actions.cancelRing', defaultMessage: 'Cancel ring' },
  cancelling: { id: 'ui.deviceInspector.actions.cancelling', defaultMessage: 'Cancelling' },
  lock: { id: 'ui.deviceInspector.actions.lock', defaultMessage: 'Lock' },
  reboot: { id: 'ui.deviceInspector.actions.reboot', defaultMessage: 'Reboot' },
  cancel: { id: 'ui.deviceInspector.actions.cancel', defaultMessage: 'Cancel' },
  commandStreamLabel: { id: 'ui.deviceInspector.stream.label', defaultMessage: 'Command stream' },
  commandStreamTitle: { id: 'ui.deviceInspector.stream.title', defaultMessage: 'Live command stream' },
  updating: { id: 'ui.deviceInspector.stream.updating', defaultMessage: 'Updating' },
  loadingCommands: { id: 'ui.deviceInspector.stream.loading', defaultMessage: 'Loading recent commands' },
  noRecentCommands: {
    id: 'ui.deviceInspector.stream.empty',
    defaultMessage: 'No recent commands queued for this device.',
  },
  openFullPage: { id: 'ui.deviceInspector.openFullPage', defaultMessage: 'Open full page ↗' },
  waitingCheckIn: { id: 'ui.deviceInspector.waitingCheckIn', defaultMessage: 'Waiting for check-in' },
  opensAt: { id: 'ui.deviceInspector.opensAt', defaultMessage: 'Opens around {time}' },
});

const COMMAND_LABEL_MESSAGES: Record<string, MessageDescriptor> = {
  'device.sync': inspectorMessages.cmdSync,
  'device.lock': inspectorMessages.cmdLock,
  'device.reboot': inspectorMessages.cmdReboot,
  'device.ring': inspectorMessages.cmdRing,
  'device.ringStop': inspectorMessages.cmdRingStop,
  'device.powerMode': inspectorMessages.cmdPowerMode,
  'device.locationMode': inspectorMessages.cmdLocationMode,
  'config.apply': inspectorMessages.cmdConfigApply,
  'app.install': inspectorMessages.cmdAppInstall,
  'app.uninstall': inspectorMessages.cmdAppUninstall,
  'kiosk.enter': inspectorMessages.cmdKioskEnter,
  'kiosk.exit': inspectorMessages.cmdKioskExit,
};

function labelForCommand(intl: IntlShape, type: string): string {
  const msg = COMMAND_LABEL_MESSAGES[type];
  return msg ? intl.formatMessage(msg) : type;
}

function statusKindForCommand(status: string): StatusKind {
  const s = status.toLowerCase();
  if (s === 'done' || s === 'completed' || s === 'acked' || s === 'success') return 'done';
  if (s === 'failed' || s === 'error' || s === 'rejected') return 'failed';
  if (s === 'expired') return 'expired';
  if (s === 'delivered' || s === 'running') return 'applying';
  return 'pending';
}

function stateLabelForCommand(intl: IntlShape, status: string): string {
  const s = status.toLowerCase();
  if (s === 'done' || s === 'completed' || s === 'acked' || s === 'success') {
    return intl.formatMessage(inspectorMessages.stateDone);
  }
  if (s === 'failed' || s === 'error') return intl.formatMessage(inspectorMessages.stateFailed);
  if (s === 'delivered' || s === 'running') return intl.formatMessage(inspectorMessages.stateDelivered);
  if (s === 'queued' || s === 'pending') return intl.formatMessage(inspectorMessages.stateQueued);
  if (s === 'expired') return intl.formatMessage(inspectorMessages.stateExpired);
  return status;
}

const DRAWER_TEMPLATE: Record<string, CommandTemplateExt> = Object.fromEntries(
  ACTION_TEMPLATES.map((t) => [t.key, t]),
);

const RING_RECENT_WINDOW_MS = 60_000;

function isPendingCancellable(cmd: StreamItem): boolean {
  if (cmd.local) return false;
  const s = cmd.status.toLowerCase();
  return s === 'pending' || s === 'queued';
}

function isDeliveredOrDone(status: string): boolean {
  const s = status.toLowerCase();
  return s === 'done' || s === 'completed' || s === 'acked' || s === 'success' || s === 'delivered' || s === 'running';
}

function isInFlight(status: string): boolean {
  const s = status.toLowerCase();
  return s === 'queued' || s === 'pending' || s === 'delivered' || s === 'running';
}

function readModel(telemetry: TelemetrySnapshot | null): string | null {
  const hw = telemetry?.hardware;
  if (!hw) return null;
  const brand = typeof hw.manufacturer === 'string' ? hw.manufacturer : typeof hw.brand === 'string' ? hw.brand : '';
  const model = typeof hw.model === 'string' ? hw.model : '';
  const combined = [brand, model].filter(Boolean).join(' ').trim();
  return combined || null;
}

function readBattery(state: DeviceState | null, telemetry: TelemetrySnapshot | null): { level: number | null; charging: boolean } {
  if (state && typeof state.battery === 'number' && state.battery >= 0) {
    return { level: Math.round(state.battery), charging: !!state.charging };
  }
  const dyn = telemetry?.dynamic;
  const lvl = dyn && typeof dyn.batteryLevel === 'number' ? Math.round(dyn.batteryLevel) : null;
  const chg = !!(dyn && (dyn.batteryCharging === true || dyn.charging === true));
  return { level: lvl, charging: chg };
}

/**
 * Docked split layout for page-edge push-in inspection: aligns the inspector top with its content surface
 * (table, cards, or Overview cards), emerges from the right edge of the page, and pushes content smoothly inward.
 */
export function InspectorStage({
  open,
  inspector,
  className,
  children,
}: {
  open: boolean;
  inspector: ReactNode;
  className?: string;
  children: ReactNode;
}) {
  const slotRef = useRef<HTMLDivElement>(null);
  const returnFocus = useRef<HTMLElement | null>(null);
  const hadFocusRef = useRef(false);

  useLayoutEffect(() => {
    if (open) {
      returnFocus.current =
        document.activeElement instanceof HTMLElement && !slotRef.current?.contains(document.activeElement)
          ? document.activeElement
          : null;
      return;
    }
    const focusInside = hadFocusRef.current || !!slotRef.current?.contains(document.activeElement);
    hadFocusRef.current = false;
    if (focusInside) {
      const target = returnFocus.current;
      if (target && document.contains(target) && !slotRef.current?.contains(target)) {
        target.focus();
      } else if (document.activeElement instanceof HTMLElement && slotRef.current?.contains(document.activeElement)) {
        document.activeElement.blur();
      }
    }
  }, [open]);

  return (
    <div className={cx('v2-inspect-stage', open && 'is-open', className)}>
      <div className="v2-inspect-stage__main">{children}</div>
      <div
        ref={slotRef}
        className="v2-inspect-stage__slot"
        inert={!open || undefined}
        aria-hidden={!open || undefined}
        onFocusCapture={() => {
          if (open) hadFocusRef.current = true;
        }}
        onBlurCapture={(e) => {
          if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget as Node)) hadFocusRef.current = false;
        }}
      >
        {inspector}
      </div>
    </div>
  );
}

/**
 * Slide-Over / Docked Device Inspector Drawer (#2) with Smart Calm Live Command Stream (#4) and Optimistic Undo (#7)
 * for configuration switches. Keeps list scroll, filters, and triage rhythm completely intact.
 */
export function DeviceInspectorDrawer({
  device,
  configurations,
  configName,
  presence,
  syncReason,
  canEdit,
  placement = 'viewport',
  open,
  position,
  onClose,
  onMutated,
}: DeviceInspectorDrawerProps) {
  const intl = useIntl();
  const isOpen = open ?? device !== null;
  const toast = useToast();
  const undo = useUndo();
  const canEditConfig = usePermission(CORE_PAGE_ACCESS.configurations);
  const { spinning: syncSpinning, sync: triggerSync } = useSyncNow();

  const [state, setState] = useState<DeviceState | null>(null);
  const [stateLoaded, setStateLoaded] = useState(false);
  const [telemetry, setTelemetry] = useState<TelemetrySnapshot | null>(null);
  const [commands, setCommands] = useState<StreamItem[]>([]);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [expandedCmd, setExpandedCmd] = useState<string | null>(null);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [confirmAction, setConfirmAction] = useState<'ring' | 'ring-stop' | 'lock' | 'reboot' | null>(null);
  const shownConfirm = useStickyValue(confirmAction);
  const [cancellingIds, setCancellingIds] = useState<ReadonlySet<string>>(() => new Set());
  const cancellingRef = useRef<Set<string>>(new Set());
  const [localCfgId, setLocalCfgId] = useState<string>(device?.configurationId != null ? String(device.configurationId) : '');
  const [movingCfg, setMovingCfg] = useState(false);

  const panelRef = useRef<HTMLDivElement>(null);
  const busyActionRef = useRef<string | null>(null);
  const movingCfgRef = useRef(false);
  const actionCooldownRef = useRef(0);
  const activeDeviceIdRef = useRef<number | null>(device?.id ?? null);
  activeDeviceIdRef.current = device?.id ?? null;
  useEffect(() => () => {
    activeDeviceIdRef.current = null;
  }, []);

  const deviceId = device?.id ?? null;
  const deviceNumber = device?.number ?? null;

  useEffect(() => {
    setLocalCfgId(device?.configurationId != null ? String(device.configurationId) : '');
    setConfirmAction(null);
    setExpandedCmd(null);
  }, [deviceId, device?.configurationId]);

  const loadHistory = useCallback(
    async (targetNumber: string, targetId: number, signal?: AbortSignal) => {
      try {
        const list: CommandHistoryItem[] = await listCommandHistory(targetNumber, 0, signal);
        if (signal?.aborted || activeDeviceIdRef.current !== targetId) return;
        const normalized: StreamItem[] = [...list]
          .sort((a, b) => (b.createdAt ?? 0) - (a.createdAt ?? 0))
          .slice(0, 8)
          .map((c) => ({
            id: String(c.id),
            type: c.type,
            status: c.status || 'queued',
            detail: c.detail,
            subject: c.subject,
            createdAt: c.createdAt,
            completedAt: c.completedAt,
          }));
        setCommands(normalized);
      } catch {
        // Keep last stream items on transient poll errors.
      }
    },
    [],
  );

  useEffect(() => {
    if (deviceId === null || !deviceNumber || !isOpen) return;
    const ctl = new AbortController();
    setLoadingDetail(true);
    setState(null);
    setStateLoaded(false);
    setTelemetry(null);
    setCommands([]);
    void Promise.allSettled([
      getDeviceState(deviceNumber),
      getTelemetry(deviceNumber),
      loadHistory(deviceNumber, deviceId, ctl.signal),
    ]).then(([stRes, telRes]) => {
      if (ctl.signal.aborted || activeDeviceIdRef.current !== deviceId) return;
      if (stRes.status === 'fulfilled') {
        setState(stRes.value);
        setStateLoaded(true);
      }
      if (telRes.status === 'fulfilled') setTelemetry(telRes.value);
      setLoadingDetail(false);
    });
    return () => ctl.abort();
  }, [deviceId, deviceNumber, isOpen, loadHistory]);

  // Smart calm polling (#4): only polls gently while commands are in flight (every 3.5s).
  const hasInFlight = useMemo(() => commands.some((c) => isInFlight(c.status)), [commands]);
  useEffect(() => {
    if (deviceId === null || !deviceNumber || !isOpen || !hasInFlight) return;
    const ctl = new AbortController();
    const id = window.setInterval(() => {
      void loadHistory(deviceNumber, deviceId, ctl.signal);
    }, 3500);
    return () => {
      ctl.abort();
      window.clearInterval(id);
    };
  }, [deviceId, deviceNumber, isOpen, hasInFlight, loadHistory]);

  // Clear any open confirmation dialog whenever the drawer closes so it never floats detached.
  useEffect(() => {
    if (!isOpen) setConfirmAction(null);
  }, [isOpen]);

  // Escape closes the drawer. When a confirmation dialog is open, ActionDialog/Modal owns Escape
  // so it honors `busy` instead of force-closing mid-flight.
  useEffect(() => {
    if (deviceId === null || !isOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) {
        if (confirmAction) return;
        e.preventDefault();
        onClose();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [deviceId, isOpen, confirmAction, onClose]);

  const latestDeliveredRing = useMemo(
    () => commands.find((c) => c.type === 'device.ring' && isDeliveredOrDone(c.status)) ?? null,
    [commands],
  );
  const ringClock = useNow(5_000, isOpen && latestDeliveredRing !== null);
  const clock = useNow(30_000, isOpen);

  if (!device) return null;

  const title = device.description?.trim() || device.number;
  const kind = deriveDeviceKind({ kioskMode: device.kioskMode || state?.kioskActive, name: title });
  const lastSeen = Math.max(device.lastUpdate ?? 0, state?.updatedAt ?? 0) || undefined;
  const effectiveQuiet = effectiveQuietWindow(device, state, stateLoaded);
  const currentlyQuiet = isCurrentlyQuiet(effectiveQuiet, clock);
  const resolvedPresence: Presence =
    stateLoaded && state != null
      ? presenceOf(lastSeen, presence === 'attention', clock, device.wipedAt, effectiveQuiet)
      : (presence ?? presenceOf(lastSeen, false, clock, device.wipedAt, effectiveQuiet));
  const scheduleReason =
    resolvedPresence === 'outsideSchedule'
      ? isInOpeningGrace(lastSeen, effectiveQuiet, clock)
        ? intl.formatMessage(inspectorMessages.waitingCheckIn)
        : currentlyQuiet && typeof effectiveQuiet?.quietUntil === 'number'
          ? intl.formatMessage(inspectorMessages.opensAt, {
              time: formatQuietOpeningTime(intl, effectiveQuiet.quietUntil, clock),
            })
          : undefined
      : undefined;
  const effectiveDevice = {
    ...device,
    lastUpdate: lastSeen,
    quietFrom: effectiveQuiet?.quietFrom ?? undefined,
    quietUntil: effectiveQuiet?.quietUntil ?? undefined,
  };
  const wiped = resolvedPresence === 'wiped';
  const battery = readBattery(state, telemetry);
  const model = readModel(telemetry);
  const androidVer = state?.androidRelease || device.androidVersion;

  const pushLocalCommand = (targetId: number, type: string, detail?: string, serverId?: number | string, status = 'queued') => {
    if (activeDeviceIdRef.current !== targetId) return;
    const entry: StreamItem = {
      id: serverId != null ? String(serverId) : `local-${Date.now()}`,
      type,
      status,
      detail,
      createdAt: Date.now(),
      local: serverId == null,
    };
    setCommands((prev) => [entry, ...prev.filter((c) => c.id !== entry.id)].slice(0, 8));
  };

  const isSyncing = syncSpinning(device.number);

  const pendingRing = commands.find((c) => c.type === 'device.ring' && isPendingCancellable(c));
  const recentRingDelivered = (() => {
    if (!latestDeliveredRing) return false;
    const ringAt = latestDeliveredRing.completedAt ?? latestDeliveredRing.createdAt ?? 0;
    if (ringClock - ringAt > RING_RECENT_WINDOW_MS) return false;
    const newerStop = commands.find(
      (c) => c.type === 'device.ringStop' && (c.completedAt ?? c.createdAt ?? 0) >= ringAt,
    );
    return !newerStop;
  })();

  const runSync = async () => {
    if (busyActionRef.current !== null || isSyncing) return;
    const targetId = device.id;
    const targetNumber = device.number;
    const reach = await triggerSync(targetNumber, { mode: 'interactive' });
    if (!reach || activeDeviceIdRef.current !== targetId) return;
    if (typeof reach.connected === 'boolean') {
      setState((prev) =>
        prev
          ? {
              ...prev,
              wsConnected: reach.connected,
              quietFrom: reach.quietFrom ?? null,
              quietUntil: reach.quietUntil ?? null,
            }
          : prev,
      );
    }
    pushLocalCommand(
      targetId,
      'device.sync',
      intl.formatMessage(reach.connected === false ? inspectorMessages.syncNextCheckIn : inspectorMessages.syncWakeLive),
    );
    void loadHistory(targetNumber, targetId);
  };

  const runQueuedAction = async (key: 'ring' | 'ring-stop' | 'lock' | 'reboot') => {
    const now = Date.now();
    // Exempt `ring-stop` from the post-action cooldown so an operator can silence a ring immediately.
    if (busyActionRef.current !== null || (key !== 'ring-stop' && now < actionCooldownRef.current)) return;
    const tpl = DRAWER_TEMPLATE[key];
    if (!tpl) return;
    const targetId = device.id;
    const targetNumber = device.number;
    busyActionRef.current = key;
    setBusyAction(key);
    const req = tpl.request;
    const label = labelForCommand(intl, req.type);
    try {
      const queued = await queueCommand(targetNumber, req);
      actionCooldownRef.current = Date.now() + 900;
      setConfirmAction(null);
      if (queued?.missingCapability) {
        toast.push(
          'warn',
          intl.formatMessage(inspectorMessages.actionQueued, { action: label }),
          capabilityWaitText(intl, undefined, queued.expiresAt),
        );
      }
      if (activeDeviceIdRef.current === targetId) {
        pushLocalCommand(
          targetId,
          req.type,
          queued?.missingCapability
            ? intl.formatMessage(inspectorMessages.waitingCapability, { capability: queued.missingCapability })
            : undefined,
          queued?.id,
          queued?.status || 'pending',
        );
      }
      const nudge = await forceSync(targetNumber).catch(() => undefined);
      if (nudge?.connected === false) {
        toast.push(
          'warn',
          ...notConnected(intl, targetNumber, 'command', nudge.powerMode, nudge, Date.now(), {
            type: req.type,
            expiresAt: queued?.expiresAt,
          }),
        );
      }
      if (activeDeviceIdRef.current === targetId) {
        if (typeof nudge?.connected === 'boolean') {
          setState((prev) =>
            prev
              ? {
                  ...prev,
                  wsConnected: nudge.connected,
                  quietFrom: nudge.quietFrom ?? null,
                  quietUntil: nudge.quietUntil ?? null,
                }
              : prev,
          );
        }
        void loadHistory(targetNumber, targetId);
      }
    } catch (e) {
      toast.push(
        'err',
        intl.formatMessage(inspectorMessages.actionFailed, { action: label }),
        commandErrorText(e),
      );
    } finally {
      busyActionRef.current = null;
      setBusyAction(null);
    }
  };

  const cancelStreamCommand = async (cmd: StreamItem) => {
    if (cancellingRef.current.has(cmd.id)) return;
    const targetId = device.id;
    const targetNumber = device.number;
    cancellingRef.current.add(cmd.id);
    setCancellingIds((prev) => new Set(prev).add(cmd.id));
    try {
      await cancelCommand(targetNumber, cmd.id);
      toast.push(
        'ok',
        intl.formatMessage(inspectorMessages.cmdCancelled, { action: labelForCommand(intl, cmd.type) }),
        '',
      );
      if (activeDeviceIdRef.current === targetId) {
        await loadHistory(targetNumber, targetId);
      }
    } catch (e) {
      toast.push('err', intl.formatMessage(inspectorMessages.cancelFailed), commandErrorText(e));
    } finally {
      cancellingRef.current.delete(cmd.id);
      setCancellingIds((prev) => {
        const next = new Set(prev);
        next.delete(cmd.id);
        return next;
      });
    }
  };

  const handleConfigChange = async (nextIdStr: string) => {
    if (movingCfgRef.current) return;
    const nextId = Number(nextIdStr);
    if (!Number.isFinite(nextId) || nextId <= 0) return;
    const targetId = device.id;
    const targetNumber = device.number;
    const prevId = device.configurationId;
    const prevName =
      prevId != null
        ? (configurations.find((c) => c.id === prevId)?.name ??
          configName ??
          intl.formatMessage(inspectorMessages.configNumberFallback, { id: prevId }))
        : intl.formatMessage(inspectorMessages.unassigned);
    const nextName =
      configurations.find((c) => c.id === nextId)?.name ??
      intl.formatMessage(inspectorMessages.configNumberFallback, { id: nextId });

    movingCfgRef.current = true;
    setLocalCfgId(nextIdStr);
    setMovingCfg(true);
    try {
      await bulkSetConfiguration([targetId], nextId);
      await onMutated?.();
      if (prevId != null && prevId !== nextId) {
        undo.show({
          title: intl.formatMessage(inspectorMessages.movedTitle, { number: targetNumber, name: nextName }),
          detail: intl.formatMessage(inspectorMessages.movedDetail, { name: prevName }),
          onUndo: async () => {
            try {
              await bulkSetConfiguration([targetId], prevId);
              if (activeDeviceIdRef.current === targetId) setLocalCfgId(String(prevId));
              await onMutated?.();
              toast.push(
                'ok',
                intl.formatMessage(inspectorMessages.restoredTitle, { number: targetNumber }),
                intl.formatMessage(inspectorMessages.restoredDetail, { name: prevName }),
              );
            } catch (err) {
              toast.push('err', intl.formatMessage(inspectorMessages.undoFailed), apiErrorText(err));
            }
          },
        });
      } else {
        toast.push(
          'ok',
          intl.formatMessage(inspectorMessages.assignedTitle, { name: nextName }),
          intl.formatMessage(inspectorMessages.assignedDetail, { number: targetNumber }),
        );
      }
    } catch (e) {
      if (activeDeviceIdRef.current === targetId) setLocalCfgId(prevId != null ? String(prevId) : '');
      toast.push('err', intl.formatMessage(inspectorMessages.changeFailed), apiErrorText(e));
    } finally {
      movingCfgRef.current = false;
      setMovingCfg(false);
    }
  };

  const panel = (
    <aside
      ref={panelRef}
      className={cx(
        'v2-inspector',
        placement === 'container' && 'v2-inspector--container',
        placement === 'docked' && 'v2-inspector--docked',
      )}
      role={isOpen ? 'dialog' : undefined}
      aria-modal={isOpen ? 'false' : undefined}
      aria-label={isOpen ? intl.formatMessage(inspectorMessages.inspectLabel, { title }) : undefined}
    >
        <header className="v2-inspector__head">
          <div className="v2-inspector__identity">
            <DeviceTile kind={kind} />
            <div className="v2-inspector__titles">
              <h2 className="v2-inspector__name">{title}</h2>
              <span className="v2-inspector__num v2-mono">{device.number}</span>
            </div>
          </div>
          <div className="v2-inspector__headacts">
            {position && position.total > 1 ? (
              <span className="v2-inspector__stepper">
                <IconButton
                  size="xs"
                  label={intl.formatMessage(inspectorMessages.prevDevice)}
                  disabled={position.index <= 0}
                  onClick={position.onPrev}
                >
                  <IconChevronDown size={14} className="v2-inspector__rot-up" />
                </IconButton>
                <span className="v2-inspector__pos v2-num">
                  {position.index + 1}/{position.total}
                </span>
                <IconButton
                  size="xs"
                  label={intl.formatMessage(inspectorMessages.nextDevice)}
                  disabled={position.index >= position.total - 1}
                  onClick={position.onNext}
                >
                  <IconChevronDown size={14} />
                </IconButton>
              </span>
            ) : null}
            <IconButton size="xs" label={intl.formatMessage(inspectorMessages.close)} onClick={onClose}>
              <IconClose size={14} />
            </IconButton>
          </div>
        </header>

        <div className="v2-inspector__body">
          {/* Status + presence banner */}
          <div className="v2-inspector__statusband">
            <div className="v2-inspector__statusmain">
              <PresenceStatus status={resolvedPresence} reason={syncReason ?? scheduleReason} layout="inline" />
              {!wiped && typeof state?.wsConnected === 'boolean' ? (
                <LiveChannelBadge
                  wsConnected={state.wsConnected}
                  powerMode={state.powerMode}
                  outsideSchedule={currentlyQuiet}
                  variant="pill"
                />
              ) : null}
            </div>
            <span className="v2-inspector__seen">
              <RelativeTime value={lastSeen} prefix={intl.formatMessage(inspectorMessages.seenPrefix)} />
            </span>
          </div>

          {/* Hardware & live telemetry summary */}
          <section className="v2-inspector__section" aria-label={intl.formatMessage(inspectorMessages.vitalsLabel)}>
            <div className="v2-inspector__vitals">
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">
                  <IconBattery size={13} /> {intl.formatMessage(inspectorMessages.battery)}
                </span>
                {battery.level !== null ? (
                  <div className="v2-inspector__battery">
                    <span className="v2-inspector__vval v2-num">
                      {battery.level}%{battery.charging ? intl.formatMessage(inspectorMessages.charging) : ''}
                    </span>
                    <ProgressBar value={battery.level} tone={batteryTone(battery.level)} />
                  </div>
                ) : (
                  <span className="v2-inspector__vval v2-secondary">{loadingDetail ? '…' : '—'}</span>
                )}
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">{intl.formatMessage(inspectorMessages.android)}</span>
                <span className="v2-inspector__vval v2-num">{orDash(androidVer)}</span>
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">{intl.formatMessage(inspectorMessages.hardware)}</span>
                <span className="v2-inspector__vval">
                  {model ?? (device.kioskMode ? intl.formatMessage(inspectorMessages.kioskUnit) : '—')}
                </span>
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">{intl.formatMessage(inspectorMessages.agentIp)}</span>
                <span className="v2-inspector__vval v2-mono">
                  {(() => {
                    const ver = state?.agentVersion || device.agentVersion;
                    return ver
                      ? intl.formatMessage(inspectorMessages.agentVersion, { version: ver })
                      : orDash(device.publicIp);
                  })()}
                </span>
              </div>
            </div>
          </section>

          {/* Configuration switcher (with Optimistic Undo #7) */}
          <section className="v2-inspector__section" aria-label={intl.formatMessage(inspectorMessages.configuration)}>
            <div className="v2-inspector__secrow">
              <span className="v2-eyebrow">{intl.formatMessage(inspectorMessages.configuration)}</span>
              {canEditConfig && device.configurationId != null ? (
                <Link to={paths.configuration(device.configurationId)} className="v2-inspector__seclink" onClick={onClose}>
                  {intl.formatMessage(inspectorMessages.editPolicy)}
                </Link>
              ) : null}
            </div>
            {canEdit && !wiped && configurations.length > 0 ? (
              <Select
                aria-label={intl.formatMessage(inspectorMessages.deviceConfigLabel)}
                value={localCfgId}
                disabled={movingCfg}
                onChange={(e) => void handleConfigChange(e.target.value)}
              >
                {localCfgId === '' ? <option value="">{intl.formatMessage(inspectorMessages.unassigned)}</option> : null}
                {configurations.map((c) => (
                  <option key={c.id} value={String(c.id)}>
                    {c.name}
                  </option>
                ))}
              </Select>
            ) : (
              <div className="v2-inspector__readonly">{configName ?? intl.formatMessage(inspectorMessages.unassigned)}</div>
            )}
          </section>

          {/* Quick remote actions */}
          {canEdit && !wiped ? (
            <section className="v2-inspector__section" aria-label={intl.formatMessage(inspectorMessages.quickActions)}>
              <span className="v2-eyebrow">{intl.formatMessage(inspectorMessages.quickActions)}</span>
              <div className="v2-inspector__actions">
                <Button
                  size="sm"
                  icon={<IconSync size={14} />}
                  pending={isSyncing}
                  pendingLabel={intl.formatMessage(inspectorMessages.syncing)}
                  disabled={busyAction !== null}
                  onClick={() => void runSync()}
                >
                  {intl.formatMessage(inspectorMessages.syncNow)}
                </Button>
                <Button
                  size="sm"
                  icon={<IconRing size={14} />}
                  pending={busyAction === 'ring'}
                  pendingLabel={intl.formatMessage(inspectorMessages.ringing)}
                  disabled={busyAction !== null && busyAction !== 'ring'}
                  onClick={() => {
                    const d = scheduleDelayFor(effectiveDevice, DRAWER_TEMPLATE.ring.request.type, Date.now());
                    if (d !== null) setConfirmAction('ring');
                    else void runQueuedAction('ring');
                  }}
                >
                  {intl.formatMessage(inspectorMessages.ring)}
                </Button>
                {pendingRing ? (
                  <Button
                    size="sm"
                    icon={<IconStopRing size={14} />}
                    pending={cancellingIds.has(pendingRing.id)}
                    pendingLabel={intl.formatMessage(inspectorMessages.cancelling)}
                    disabled={busyAction !== null}
                    onClick={() => void cancelStreamCommand(pendingRing)}
                  >
                    {intl.formatMessage(inspectorMessages.cancelRing)}
                  </Button>
                ) : (
                  <Button
                    size="sm"
                    variant={recentRingDelivered ? 'primary' : 'secondary'}
                    icon={<IconStopRing size={14} />}
                    pending={busyAction === 'ring-stop'}
                    pendingLabel={intl.formatMessage(inspectorMessages.stopping)}
                    disabled={busyAction !== null && busyAction !== 'ring-stop'}
                    onClick={() => {
                      const d = scheduleDelayFor(effectiveDevice, DRAWER_TEMPLATE['ring-stop'].request.type, Date.now());
                      if (d !== null) setConfirmAction('ring-stop');
                      else void runQueuedAction('ring-stop');
                    }}
                  >
                    {intl.formatMessage(inspectorMessages.stopRinging)}
                  </Button>
                )}
                <Button
                  size="sm"
                  icon={<IconLock size={14} />}
                  disabled={busyAction !== null}
                  onClick={() => setConfirmAction('lock')}
                >
                  {intl.formatMessage(inspectorMessages.lock)}
                </Button>
                <Button
                  size="sm"
                  icon={<IconPower size={14} />}
                  disabled={busyAction !== null}
                  onClick={() => setConfirmAction('reboot')}
                >
                  {intl.formatMessage(inspectorMessages.reboot)}
                </Button>
              </div>
            </section>
          ) : null}

          {/* Smart Calm Live Command Stream (#4) */}
          <section className="v2-inspector__section" aria-label={intl.formatMessage(inspectorMessages.commandStreamLabel)}>
            <div className="v2-inspector__secrow">
              <span className="v2-eyebrow">{intl.formatMessage(inspectorMessages.commandStreamTitle)}</span>
              {hasInFlight ? <span className="v2-inspector__live">{intl.formatMessage(inspectorMessages.updating)}</span> : null}
            </div>
            {commands.length === 0 ? (
              <div className="v2-inspector__empty">
                {intl.formatMessage(loadingDetail ? inspectorMessages.loadingCommands : inspectorMessages.noRecentCommands)}
              </div>
            ) : (
              <ul className="v2-stream">
                {commands.map((cmd) => {
                  const hasDetail = !!(cmd.detail || cmd.subject);
                  const open = expandedCmd === cmd.id;
                  const cancellable = canEdit && !wiped && isPendingCancellable(cmd);
                  const cmdLabel = labelForCommand(intl, cmd.type);
                  return (
                    <li key={cmd.id} className="v2-stream__item">
                      <div className="v2-stream__itemrow">
                        <button
                          type="button"
                          className={cx('v2-stream__row', hasDetail && 'is-clickable')}
                          onClick={() => hasDetail && setExpandedCmd((cur) => (cur === cmd.id ? null : cmd.id))}
                          aria-expanded={hasDetail ? open : undefined}
                        >
                          <span className="v2-stream__main">
                            <span className="v2-stream__label">{cmdLabel}</span>
                            <span className="v2-stream__time">
                              <RelativeTime value={cmd.completedAt ?? cmd.createdAt} />
                            </span>
                          </span>
                          <StatusPill
                            status={statusKindForCommand(cmd.status)}
                            label={stateLabelForCommand(intl, cmd.status)}
                          />
                        </button>
                        {cancellable ? (
                          <LinkButton
                            className="v2-stream__cancel"
                            disabled={cancellingIds.has(cmd.id)}
                            onClick={() => void cancelStreamCommand(cmd)}
                          >
                            {intl.formatMessage(inspectorMessages.cancel)}{' '}
                            <span className="v2-visually-hidden">{cmdLabel}</span>
                          </LinkButton>
                        ) : null}
                      </div>
                      {hasDetail ? (
                        <Reveal open={open}>
                          <div className="v2-stream__detail">
                            {cmd.subject ? <span className="v2-mono">{cmd.subject}</span> : null}
                            {cmd.detail ? <span>{cmd.detail}</span> : null}
                          </div>
                        </Reveal>
                      ) : null}
                    </li>
                  );
                })}
              </ul>
            )}
          </section>
        </div>

        <footer className="v2-inspector__foot">
          <Link to={paths.device(device.number)} className="v2-inspector__full" onClick={onClose}>
            {intl.formatMessage(inspectorMessages.openFullPage)}
          </Link>
        </footer>
      </aside>
  );

  const confirmDialog = shownConfirm ? (
    <ActionDialog
      key={shownConfirm}
      open={isOpen && confirmAction !== null}
      template={DRAWER_TEMPLATE[shownConfirm]}
      device={effectiveDevice}
      busy={confirmAction !== null && busyAction === confirmAction}
      onCancel={() => setConfirmAction(null)}
      onSend={() => {
        if (isOpen && confirmAction) void runQueuedAction(confirmAction);
      }}
    />
  ) : null;

  if (placement === 'docked') {
    return (
      <>
        {panel}
        {confirmDialog}
      </>
    );
  }

  const drawer = (
    <div
      className={cx('v2-inspector-layer', placement === 'container' && 'v2-inspector-layer--container')}
      role="presentation"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      {panel}
    </div>
  );

  return (
    <>
      {placement === 'container' ? drawer : createPortal(drawer, document.body)}
      {confirmDialog}
    </>
  );
}
