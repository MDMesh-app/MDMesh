import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { Link } from 'react-router';
import {
  getDeviceState,
  listCommandHistory,
  queueCommand,
  type CommandHistoryItem,
  type DeviceState,
} from '../api/commands';
import type { ConfigurationSummary } from '../api/configurations';
import { bulkSetConfiguration, type DeviceView } from '../api/devices';
import { getTelemetry, type TelemetrySnapshot } from '../api/telemetry';
import { apiErrorText } from '../api/errorText';
import { isOnline } from '../data/presence';
import type { Presence } from '../data/fleetHealth';
import { useSyncNow } from '../data/useSyncNow';
import { paths } from '../routes';
import { ProgressBar, batteryTone } from './Bars';
import { Button, IconButton } from './Button';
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
  IconSync,
} from './icons';
import { Select } from './Input';
import { Reveal } from './Reveal';
import { StatusPill, type StatusKind } from './Status';
import { useToast } from './toast';
import { useUndo } from './UndoBar';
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

const COMMAND_LABELS: Record<string, string> = {
  'device.sync': 'Sync configuration',
  'device.lock': 'Lock screen',
  'device.reboot': 'Reboot device',
  'device.ring': 'Ring device',
  'device.ringStop': 'Stop ringing',
  'device.powerMode': 'Connection mode',
  'device.locationMode': 'Location mode',
  'config.apply': 'Apply configuration',
  'app.install': 'Install app',
  'app.uninstall': 'Uninstall app',
  'kiosk.enter': 'Enter kiosk',
  'kiosk.exit': 'Exit kiosk',
};

function labelForCommand(type: string): string {
  return COMMAND_LABELS[type] ?? type;
}

function statusKindForCommand(status: string): StatusKind {
  const s = status.toLowerCase();
  if (s === 'done' || s === 'completed' || s === 'acked' || s === 'success') return 'done';
  if (s === 'failed' || s === 'error' || s === 'rejected') return 'failed';
  if (s === 'expired') return 'expired';
  if (s === 'delivered' || s === 'running') return 'applying';
  return 'pending';
}

function stateLabelForCommand(status: string): string {
  const s = status.toLowerCase();
  if (s === 'done' || s === 'completed' || s === 'acked' || s === 'success') return 'Done';
  if (s === 'failed' || s === 'error') return 'Failed';
  if (s === 'delivered' || s === 'running') return 'Delivered';
  if (s === 'queued' || s === 'pending') return 'Queued';
  if (s === 'expired') return 'Expired';
  return status;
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
  return (
    <div className={cx('v2-inspect-stage', open && 'is-open', className)}>
      <div className="v2-inspect-stage__main">{children}</div>
      <div className="v2-inspect-stage__slot" aria-hidden={!open || undefined}>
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
  const isOpen = open ?? device !== null;
  const toast = useToast();
  const undo = useUndo();
  const { spinning: syncSpinning, sync: triggerSync } = useSyncNow();

  const [state, setState] = useState<DeviceState | null>(null);
  const [telemetry, setTelemetry] = useState<TelemetrySnapshot | null>(null);
  const [commands, setCommands] = useState<StreamItem[]>([]);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [expandedCmd, setExpandedCmd] = useState<string | null>(null);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [confirmAction, setConfirmAction] = useState<'lock' | 'reboot' | null>(null);
  const [localCfgId, setLocalCfgId] = useState<string>(device?.configurationId != null ? String(device.configurationId) : '');
  const [movingCfg, setMovingCfg] = useState(false);

  const panelRef = useRef<HTMLDivElement>(null);
  const busyActionRef = useRef<string | null>(null);
  const movingCfgRef = useRef(false);
  const actionCooldownRef = useRef(0);

  useEffect(() => {
    setLocalCfgId(device?.configurationId != null ? String(device.configurationId) : '');
    setConfirmAction(null);
    setExpandedCmd(null);
  }, [device?.id, device?.configurationId]);

  const loadHistory = useCallback(
    async (deviceNumber: string, signal?: AbortSignal) => {
      try {
        const list: CommandHistoryItem[] = await listCommandHistory(deviceNumber, 0, signal);
        if (signal?.aborted) return;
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
    if (!device || !isOpen) return;
    const ctl = new AbortController();
    setLoadingDetail(true);
    setState(null);
    setTelemetry(null);
    setCommands([]);
    void Promise.allSettled([
      getDeviceState(device.number),
      getTelemetry(device.number),
      loadHistory(device.number, ctl.signal),
    ]).then(([stRes, telRes]) => {
      if (ctl.signal.aborted) return;
      if (stRes.status === 'fulfilled') setState(stRes.value);
      if (telRes.status === 'fulfilled') setTelemetry(telRes.value);
      setLoadingDetail(false);
    });
    return () => ctl.abort();
  }, [device, isOpen, loadHistory]);

  // Smart calm polling (#4): only polls gently while commands are in flight (every 3.5s).
  const hasInFlight = useMemo(() => commands.some((c) => isInFlight(c.status)), [commands]);
  useEffect(() => {
    if (!device || !isOpen || !hasInFlight) return;
    const ctl = new AbortController();
    const id = window.setInterval(() => {
      void loadHistory(device.number, ctl.signal);
    }, 3500);
    return () => {
      ctl.abort();
      window.clearInterval(id);
    };
  }, [device, isOpen, hasInFlight, loadHistory]);

  // Escape closes the drawer.
  useEffect(() => {
    if (!device || !isOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) {
        if (confirmAction) {
          e.preventDefault();
          setConfirmAction(null);
        } else {
          e.preventDefault();
          onClose();
        }
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [device, isOpen, confirmAction, onClose]);

  if (!device) return null;

  const title = device.description?.trim() || device.number;
  const kind = deriveDeviceKind({ kioskMode: device.kioskMode || state?.kioskActive, name: title });
  const resolvedPresence: Presence =
    presence ?? (device.wipedAt != null ? 'wiped' : isOnline(device.lastUpdate) ? 'online' : 'offline');
  const wiped = resolvedPresence === 'wiped';
  const battery = readBattery(state, telemetry);
  const model = readModel(telemetry);
  const androidVer = state?.androidRelease || device.androidVersion;

  const pushLocalCommand = (type: string, detail?: string) => {
    const entry: StreamItem = {
      id: `local-${Date.now()}`,
      type,
      status: 'queued',
      detail,
      createdAt: Date.now(),
      local: true,
    };
    setCommands((prev) => [entry, ...prev].slice(0, 8));
  };

  const isSyncing = syncSpinning(device.number);

  const runSync = async () => {
    if (busyActionRef.current !== null || isSyncing) return;
    const reach = await triggerSync(device.number);
    if (!reach) return;
    pushLocalCommand('device.sync', reach.connected === false ? 'Will apply at next check-in.' : 'Wake delivered to live connection.');
    void loadHistory(device.number);
  };

  const runQueuedAction = async (key: 'ring' | 'lock' | 'reboot') => {
    const now = Date.now();
    if (busyActionRef.current !== null || now < actionCooldownRef.current) return;
    busyActionRef.current = key;
    setBusyAction(key);
    setConfirmAction(null);
    const req =
      key === 'ring'
        ? { type: 'device.ring', requiresCapability: 'device.ring', payload: JSON.stringify({ durationMs: 30000 }) }
        : key === 'lock'
          ? { type: 'device.lock', requiresCapability: 'device.lock' }
          : { type: 'device.reboot', requiresCapability: 'device.reboot' };
    try {
      const queued = await queueCommand(device.number, req);
      actionCooldownRef.current = Date.now() + 900;
      pushLocalCommand(req.type, queued.missingCapability ? `Waiting for capability ${queued.missingCapability}` : undefined);
      void loadHistory(device.number);
    } catch (e) {
      toast.push('err', `${labelForCommand(req.type)} failed`, apiErrorText(e));
    } finally {
      busyActionRef.current = null;
      setBusyAction(null);
    }
  };

  const handleConfigChange = async (nextIdStr: string) => {
    if (movingCfgRef.current) return;
    const nextId = Number(nextIdStr);
    if (!Number.isFinite(nextId) || nextId <= 0) return;
    const prevId = device.configurationId;
    const prevName =
      prevId != null
        ? (configurations.find((c) => c.id === prevId)?.name ?? configName ?? `Configuration #${prevId}`)
        : 'Unassigned';
    const nextName = configurations.find((c) => c.id === nextId)?.name ?? `Configuration #${nextId}`;

    movingCfgRef.current = true;
    setLocalCfgId(nextIdStr);
    setMovingCfg(true);
    try {
      await bulkSetConfiguration([device.id], nextId);
      await onMutated?.();
      if (prevId != null && prevId !== nextId) {
        undo.show({
          title: `Moved ${device.number} to ${nextName}`,
          detail: `Previously on ${prevName}`,
          onUndo: async () => {
            try {
              await bulkSetConfiguration([device.id], prevId);
              setLocalCfgId(String(prevId));
              await onMutated?.();
              toast.push('ok', `Restored ${device.number}`, `Moved back to ${prevName}.`);
            } catch (err) {
              toast.push('err', 'Could not undo configuration change', apiErrorText(err));
            }
          },
        });
      } else {
        toast.push('ok', `Assigned ${nextName}`, `Updated ${device.number}.`);
      }
    } catch (e) {
      setLocalCfgId(prevId != null ? String(prevId) : '');
      toast.push('err', 'Could not change configuration', apiErrorText(e));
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
      role="dialog"
      aria-modal="false"
      aria-label={`Inspect ${title}`}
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
                  label="Previous device"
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
                  label="Next device"
                  disabled={position.index >= position.total - 1}
                  onClick={position.onNext}
                >
                  <IconChevronDown size={14} />
                </IconButton>
              </span>
            ) : null}
            <IconButton size="xs" label="Close inspector" onClick={onClose}>
              <IconClose size={14} />
            </IconButton>
          </div>
        </header>

        <div className="v2-inspector__body">
          {/* Status + presence banner */}
          <div className="v2-inspector__statusband">
            <PresenceStatus status={resolvedPresence} reason={syncReason} layout="inline" />
            <span className="v2-inspector__seen">
              <RelativeTime value={device.lastUpdate} prefix="Seen " />
            </span>
          </div>

          {/* Hardware & live telemetry summary */}
          <section className="v2-inspector__section" aria-label="Device vitals">
            <div className="v2-inspector__vitals">
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">
                  <IconBattery size={13} /> Battery
                </span>
                {battery.level !== null ? (
                  <div className="v2-inspector__battery">
                    <span className="v2-inspector__vval v2-num">
                      {battery.level}%{battery.charging ? ' · Charging' : ''}
                    </span>
                    <ProgressBar value={battery.level} tone={batteryTone(battery.level)} />
                  </div>
                ) : (
                  <span className="v2-inspector__vval v2-secondary">{loadingDetail ? '…' : '—'}</span>
                )}
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">Android</span>
                <span className="v2-inspector__vval v2-num">{orDash(androidVer)}</span>
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">Hardware</span>
                <span className="v2-inspector__vval">{model ?? (device.kioskMode ? 'Kiosk unit' : '—')}</span>
              </div>
              <div className="v2-inspector__vital">
                <span className="v2-inspector__vlabel">Agent / IP</span>
                <span className="v2-inspector__vval v2-mono">
                  {state?.agentVersion ? `v${state.agentVersion}` : orDash(device.publicIp)}
                </span>
              </div>
            </div>
          </section>

          {/* Configuration switcher (with Optimistic Undo #7) */}
          <section className="v2-inspector__section" aria-label="Configuration">
            <div className="v2-inspector__secrow">
              <span className="v2-eyebrow">Configuration</span>
              {device.configurationId != null ? (
                <Link to={paths.configuration(device.configurationId)} className="v2-inspector__seclink" onClick={onClose}>
                  Edit policy ↗
                </Link>
              ) : null}
            </div>
            {canEdit && !wiped && configurations.length > 0 ? (
              <Select
                aria-label="Device configuration"
                value={localCfgId}
                disabled={movingCfg}
                onChange={(e) => void handleConfigChange(e.target.value)}
              >
                {localCfgId === '' ? <option value="">Unassigned</option> : null}
                {configurations.map((c) => (
                  <option key={c.id} value={String(c.id)}>
                    {c.name}
                  </option>
                ))}
              </Select>
            ) : (
              <div className="v2-inspector__readonly">{configName ?? 'Unassigned'}</div>
            )}
          </section>

          {/* Quick remote actions */}
          {canEdit && !wiped ? (
            <section className="v2-inspector__section" aria-label="Quick actions">
              <span className="v2-eyebrow">Quick actions</span>
              <div className="v2-inspector__actions">
                <Button
                  size="sm"
                  icon={<IconSync size={14} />}
                  pending={isSyncing}
                  pendingLabel="Syncing"
                  disabled={busyAction !== null}
                  onClick={() => void runSync()}
                >
                  Sync now
                </Button>
                <Button
                  size="sm"
                  icon={<IconRing size={14} />}
                  pending={busyAction === 'ring'}
                  pendingLabel="Ringing"
                  disabled={busyAction !== null}
                  onClick={() => void runQueuedAction('ring')}
                >
                  Ring
                </Button>
                <Button
                  size="sm"
                  icon={<IconLock size={14} />}
                  disabled={busyAction !== null}
                  onClick={() => setConfirmAction('lock')}
                >
                  Lock
                </Button>
                <Button
                  size="sm"
                  icon={<IconPower size={14} />}
                  disabled={busyAction !== null}
                  onClick={() => setConfirmAction('reboot')}
                >
                  Reboot
                </Button>
              </div>
              <Reveal open={confirmAction !== null}>
                <div className="v2-inspector__confirm">
                  <span className="v2-inspector__confirmtext">
                    {confirmAction === 'lock'
                      ? `Lock ${device.number}'s screen now?`
                      : `Restart ${device.number}? It will be offline for ~1 minute.`}
                  </span>
                  <div className="v2-inspector__confirmbtns">
                    <Button size="sm" variant="ghost" onClick={() => setConfirmAction(null)}>
                      Cancel
                    </Button>
                    <Button
                      size="sm"
                      variant="danger"
                      pending={busyAction === confirmAction}
                      onClick={() => confirmAction && void runQueuedAction(confirmAction)}
                    >
                      {confirmAction === 'lock' ? 'Lock now' : 'Reboot now'}
                    </Button>
                  </div>
                </div>
              </Reveal>
            </section>
          ) : null}

          {/* Smart Calm Live Command Stream (#4) */}
          <section className="v2-inspector__section" aria-label="Command stream">
            <div className="v2-inspector__secrow">
              <span className="v2-eyebrow">Live command stream</span>
              {hasInFlight ? <span className="v2-inspector__live">Updating</span> : null}
            </div>
            {commands.length === 0 ? (
              <div className="v2-inspector__empty">
                {loadingDetail ? 'Loading recent commands…' : 'No recent commands queued for this device.'}
              </div>
            ) : (
              <ul className="v2-stream">
                {commands.map((cmd) => {
                  const hasDetail = !!(cmd.detail || cmd.subject);
                  const open = expandedCmd === cmd.id;
                  return (
                    <li key={cmd.id} className="v2-stream__item">
                      <button
                        type="button"
                        className={cx('v2-stream__row', hasDetail && 'is-clickable')}
                        onClick={() => hasDetail && setExpandedCmd((cur) => (cur === cmd.id ? null : cmd.id))}
                        aria-expanded={hasDetail ? open : undefined}
                      >
                        <span className="v2-stream__main">
                          <span className="v2-stream__label">{labelForCommand(cmd.type)}</span>
                          <span className="v2-stream__time">
                            <RelativeTime value={cmd.completedAt ?? cmd.createdAt} />
                          </span>
                        </span>
                        <StatusPill status={statusKindForCommand(cmd.status)} label={stateLabelForCommand(cmd.status)} />
                      </button>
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
            Open full page ↗
          </Link>
        </footer>
      </aside>
  );

  if (placement === 'docked') return panel;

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

  return placement === 'container' ? drawer : createPortal(drawer, document.body);
}
