import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { defineMessages, useIntl, type IntlShape, type MessageTag, type NoMessageValues } from 'react-intl';
import {
  ACTION_TEMPLATES,
  CLEAR_PIN_LOCKOUT_AGENT,
  type CommandHistoryItem,
  type CommandTemplateExt,
} from '../api/commands';
import { effectiveState, staleCause, type ConfigStatus } from '../api/configSync';
import type { DeviceEvent } from '../api/events';
import { DO_NOT_TRACK_HINT } from '../api/locationTracking';
import { paths } from '../routes';
import {
  Button,
  ButtonLink,
  Callout,
  Card,
  CardHeader,
  EmptyState,
  Field,
  IconAlert,
  IconCheckSmall,
  IconCrossSmall,
  IconDashSmall,
  IconDownload,
  IconEnterKiosk,
  IconExitKiosk,
  IconFactoryReset,
  IconHistory,
  IconKey,
  IconPower,
  IconRing,
  IconScreenMessage,
  IconStopRing,
  IconSync,
  IconWarning,
  Input,
  Modal,
  Segmented,
  Skeleton,
  SkeletonRows,
  StatusPill,
  Table,
  Tooltip,
  cx,
  LinkButton,
  type Column,
} from '../ui';
import { capitalise, commandStatus, configNeedsPanel, fmtWhen, isoTime, shortRevision } from './deviceDetailFormat';
import type { DeviceView } from '../api/devices';
import { classifyOutcome, outcomeSummary, unsupportedOutcomeReason, type Outcome } from '../data/configOutcomes';
import { commandBy, commandDetail, commandName, commandTime, type CommandBy } from '../data/deviceActivity';
import { parseOutcomes } from '../api/configSync';
import { fmtDateTime } from '../ui/format';
import { versionAtLeast } from '../data/kiosk';
import './DeviceDetailPage.css';

export const TEMPLATE: Record<string, CommandTemplateExt> = Object.fromEntries(ACTION_TEMPLATES.map((t) => [t.key, t]));

/* ===============================================================================================================
   Configuration status panel ("Configuration didn't fully apply")
   =============================================================================================================== */

type PanelTone = 'alert' | 'warn' | 'idle' | 'ok';

const OUTCOME_TONE: Record<Outcome['kind'], 'ok' | 'alert' | 'idle' | 'warn'> = {
  applied: 'ok',
  failed: 'alert',
  unsupported: 'idle',
  deferred: 'warn',
};

function OutcomeIcon({ kind }: { kind: Outcome['kind'] }) {
  if (kind === 'applied') return <IconCheckSmall size={12} />;
  if (kind === 'failed') return <IconCrossSmall size={12} />;
  return <IconDashSmall size={12} />;
}

function OutcomeGrid({ list }: { list: Outcome[] }) {
  return (
    <ul className="v2-device-cfg__outcomes">
      {list.map((o) => (
        <li key={o.key} className={`is-${OUTCOME_TONE[o.kind]}`}>
          <span className="v2-device-cfg__oicon" aria-hidden="true">
            <OutcomeIcon kind={o.kind} />
          </span>
          <span className="v2-device-cfg__okey">
            {o.label}
            {o.reason && o.kind !== 'failed' ? <span className="v2-device-cfg__oreason">{o.reason}</span> : null}
          </span>
          {o.kind === 'failed' && o.reason ? (
            // A failed key shows why in the value column ("Needs device owner").
            <span className="v2-device-cfg__oval">
              <span className="v2-visually-hidden">Failed: </span>
              {capitalise(o.reason)}
            </span>
          ) : (
            <span className="v2-device-cfg__oval">{o.text}</span>
          )}
        </li>
      ))}
    </ul>
  );
}

/** Human labels for top-level config.apply sections listed in proto/config-sections.json. */
export const configSectionMessages = defineMessages({
  policies: { id: 'configSection.policies', defaultMessage: 'Policies' },
  kiosk: { id: 'configSection.kiosk', defaultMessage: 'Kiosk' },
  location: { id: 'configSection.location', defaultMessage: 'Location' },
  connectivity: { id: 'configSection.connectivity', defaultMessage: 'Connectivity' },
  appPermissions: { id: 'configSection.appPermissions', defaultMessage: 'App permissions' },
});

const configPanelMessages = defineMessages<{
  appPermissionsUnsupportedTitle: NoMessageValues;
  appPermissionsUnsupported: { name: string; b: MessageTag; updates: MessageTag };
  sectionsUnsupportedTitle: NoMessageValues;
  sectionsUnsupported: { name: string; sections: string; b: MessageTag; updates: MessageTag };
  sectionsUnsupportedGeneric: { name: string; b: MessageTag; updates: MessageTag };
  wipedTitle: NoMessageValues;
  wipedText: { name: string; b: MessageTag };
}>({
  appPermissionsUnsupportedTitle: {
    id: 'device.config.appPermissionsUnsupported.title',
    defaultMessage: 'App permission rules not applied',
  },
  appPermissionsUnsupported: {
    id: 'device.config.appPermissionsUnsupported.text',
    defaultMessage:
      'The device applied <b>{name}</b> except its app permission rules, which its agent can’t apply: they need agent 0.5.0 or later (<updates>Settings → Updates</updates>), running as the device owner. It stays out of sync until then.',
  },
  sectionsUnsupportedTitle: {
    id: 'device.config.sectionsUnsupported.title',
    defaultMessage: 'Some configuration sections not applied',
  },
  sectionsUnsupported: {
    id: 'device.config.sectionsUnsupported.text',
    defaultMessage:
      'The device applied <b>{name}</b> except {sections}, which its agent can’t apply. Update the agent (<updates>Settings → Updates</updates>); it stays out of sync until then.',
  },
  sectionsUnsupportedGeneric: {
    id: 'device.config.sectionsUnsupported.genericText',
    defaultMessage:
      'The device applied <b>{name}</b> except sections its agent can’t apply. Update the agent (<updates>Settings → Updates</updates>); it stays out of sync until then.',
  },
  wipedTitle: {
    id: 'device.config.wiped.title',
    defaultMessage: 'Device was wiped',
  },
  wipedText: {
    id: 'device.config.wiped.text',
    defaultMessage: 'This device erased itself and can no longer report whether <b>{name}</b> is applied.',
  },
});

export function ConfigPanel({
  status,
  configName,
  isDeviceOwner,
  androidSdkInt,
  busy,
  onRetry,
  now,
  events,
}: {
  status: ConfigStatus | null;
  configName: string | undefined;
  /** Telemetry security.isDeviceOwner (undefined when not reported). */
  isDeviceOwner: boolean | undefined;
  /** Telemetry hardware.sdkInt; used only to explain version-gated policy outcomes. */
  androidSdkInt: number | undefined;
  busy: boolean;
  /** Sends the configuration again ("Retry apply"); left out for a role that may not, which then sees no button. */
  onRetry?: () => void;
  now: number;
  /** The device's recent events: one may say why its configuration is out of date ([staleCause]). */
  events?: ReadonlyArray<DeviceEvent>;
}) {
  const titleId = useId();
  const intl = useIntl();
  const syncState = effectiveState(status);
  const outcomes = useMemo(() => {
    const parsed = parseOutcomes(status?.lastCommand?.detail);
    if (!parsed) return [];
    if (parsed.revision && status?.currentRevision && parsed.revision !== status.currentRevision) return [];
    if (
      status?.state === 'in_sync' &&
      Object.values(parsed.outcomes).some(
        (v) => typeof v === 'string' && (v.startsWith('failed') || v.startsWith('deferred')),
      )
    ) {
      return [];
    }
    return Object.entries(parsed.outcomes).map(([k, v]) => {
      const outcome = classifyOutcome(k, String(v));
      return outcome.kind === 'unsupported'
        ? { ...outcome, reason: unsupportedOutcomeReason(outcome.key, { androidSdkInt, isDeviceOwner }) }
        : outcome;
    });
  }, [status?.lastCommand?.detail, status?.currentRevision, status?.state, androidSdkInt, isDeviceOwner]);
  const cfgId = status?.configurationId ?? null;
  const name = configName ?? 'Its configuration';
  const strongName = <strong>{name}</strong>;

  if (!status || cfgId == null) {
    return (
      <PanelShell
        tone="idle"
        icon={<IconDashSmall size={14} />}
        titleId={titleId}
        title="No configuration"
        text="This device has no configuration, so nothing is enforced on it."
      />
    );
  }

  const unsupported = outcomes.filter((o) => o.kind === 'unsupported').length;
  const full = configNeedsPanel(status, outcomes) || syncState !== 'in_sync';

  // W6: the revisions are detail, not the headline: folded under "Revision", 7-character short forms.
  const appliedWhen =
    status.appliedAt && isoTime(status.appliedAt) ? (
      <time dateTime={isoTime(status.appliedAt)} title={fmtDateTime(status.appliedAt)}>
        {fmtWhen(status.appliedAt, now)}
      </time>
    ) : null;
  const rev = (r: string | null | undefined) => (
    <span className="v2-mono" title={r ?? undefined}>
      {shortRevision(r)}
    </span>
  );
  const sameRevision = !!status.appliedRevision && status.appliedRevision === status.currentRevision;
  const revisionLine = (
    <details className="v2-device-cfg__rev">
      <summary>Revision</summary>
      <p>
        {sameRevision ? (
          <>
            Revision {rev(status.currentRevision)}
            {appliedWhen ? <> · applied {appliedWhen}</> : null}
          </>
        ) : (
          <>
            Expected revision {rev(status.currentRevision)} ·{' '}
            {status.appliedRevision ? (
              <>
                device reports {rev(status.appliedRevision)}
                {appliedWhen ? <> ({appliedWhen})</> : null}
              </>
            ) : (
              'device reports none yet'
            )}
          </>
        )}
      </p>
    </details>
  );
  const edit = (
    <ButtonLink to={paths.configuration(cfgId)} className="v2-btn--wrap">
      Edit {configName ?? 'configuration'}
    </ButtonLink>
  );

  if (!full) {
    // Clean "In sync": one compact panel, the per-key list folded away.
    return (
      <PanelShell
        tone="ok"
        icon={<IconCheckSmall size={14} />}
        titleId={titleId}
        title="Configuration in sync"
        text={<>{strongName} is applied on this device.</>}
      >
        {outcomes.length ? (
          <details className="v2-device-cfg__more">
            <summary>
              Show {outcomes.length} setting{outcomes.length === 1 ? '' : 's'}
            </summary>
            <OutcomeGrid list={outcomes} />
          </details>
        ) : null}
        <div className="v2-device-cfg__actions">
          {edit}
          {revisionLine}
        </div>
      </PanelShell>
    );
  }

  let tone: PanelTone = 'warn';
  let title = 'Configuration out of sync';
  let text: ReactNode = (
    <>
      The device runs an older revision of {strongName}. It applies the current one at its next check-in.
    </>
  );
  if (syncState === 'unsupported') {
    title = 'Agent too old for configurations';
    text = (
      <>
        Update the agent (<Link to={`${paths.settings}#updates`}>Settings → Updates</Link>) to enable configuration
        enforcement.
      </>
    );
  } else if (syncState === 'apply_failed') {
    tone = 'alert';
    title = outcomes.length && outcomes.some((o) => o.kind === 'applied') ? 'Configuration didn’t fully apply' : 'Configuration didn’t apply';
    text = outcomes.length ? (
      <>
        {strongName}: {outcomeSummary(outcomes)}
      </>
    ) : (
      <>
        {strongName} failed to apply{status.lastCommand?.detail ? `: ${status.lastCommand.detail}` : '.'}
      </>
    );
  } else if (syncState === 'app_permissions_unsupported') {
    title = intl.formatMessage(configPanelMessages.appPermissionsUnsupportedTitle);
    text = intl.formatMessage(configPanelMessages.appPermissionsUnsupported, {
      name,
      b: (chunks) => <strong>{chunks}</strong>,
      updates: (chunks) => <Link to={`${paths.settings}#updates`}>{chunks}</Link>,
    });
  } else if (syncState === 'sections_unsupported') {
    title = intl.formatMessage(configPanelMessages.sectionsUnsupportedTitle);
    const sectionNames = (status.unsupportedSections ?? []).map((s) =>
      Object.prototype.hasOwnProperty.call(configSectionMessages, s)
        ? intl.formatMessage(configSectionMessages[s as keyof typeof configSectionMessages])
        : s,
    );
    text =
      sectionNames.length > 0
        ? intl.formatMessage(configPanelMessages.sectionsUnsupported, {
            name,
            sections: sectionNames.join(', '),
            b: (chunks) => <strong>{chunks}</strong>,
            updates: (chunks) => <Link to={`${paths.settings}#updates`}>{chunks}</Link>,
          })
        : intl.formatMessage(configPanelMessages.sectionsUnsupportedGeneric, {
            name,
            b: (chunks) => <strong>{chunks}</strong>,
            updates: (chunks) => <Link to={`${paths.settings}#updates`}>{chunks}</Link>,
          });
  } else if (syncState === 'applying') {
    tone = 'idle';
    title = 'Applying configuration';
    text = <>{strongName} is on its way to the device.</>;
  } else if (syncState === 'never_seen') {
    tone = 'idle';
    title = 'Configuration not reported yet';
    text = <>The device hasn’t reported which revision of {strongName} it runs.</>;
  } else if (syncState === 'wiped') {
    tone = 'idle';
    title = intl.formatMessage(configPanelMessages.wipedTitle);
    text = intl.formatMessage(configPanelMessages.wipedText, {
      name,
      b: (chunks) => <strong>{chunks}</strong>,
    });
  } else if (syncState === 'device_reset') {
    title = 'Configuration out of date on the device';
    const cause = staleCause(events, status);
    text = cause ? (
      <>
        {cause} The device asked for {strongName} again; the server re-sends it.
      </>
    ) : (
      <>
        The device asked for {strongName} again; the server re-sends it. If the device turned Wi-Fi back on to stay
        reachable after Wi-Fi radio turned it off, Wi-Fi stays on until {strongName} changes.
      </>
    );
  } else if (syncState === 'in_sync_deferred') {
    title = 'Some settings were deferred';
    text = (
      <>
        {strongName}: {outcomeSummary(outcomes)} Deferred settings are tried again at the next configuration change,
        reboot or agent update.
      </>
    );
  } else if (syncState === 'in_sync' && unsupported > 0) {
    tone = 'idle';
    title = 'Some settings aren’t supported';
    text = (
      <>
        {strongName}: {outcomeSummary(outcomes)}
      </>
    );
  }

  const retryable = syncState === 'apply_failed' || syncState === 'out_of_sync';
  const icon = tone === 'idle' ? <IconDashSmall size={14} /> : <IconWarning size={17} />;

  return (
    <PanelShell
      tone={tone}
      icon={icon}
      titleId={titleId}
      title={title}
      text={
        <>
          {text}
          {unsupported > 0 && isDeviceOwner === false ? (
            <> This device’s agent isn’t the device owner, and most of these settings need device-owner mode.</>
          ) : null}
        </>
      }
    >
      {outcomes.length ? <OutcomeGrid list={outcomes} /> : null}
      <div className="v2-device-cfg__actions">
        {retryable && onRetry ? (
          <Button variant="primary" icon={<IconSync />} pending={busy} onClick={onRetry}>
            Retry apply
          </Button>
        ) : null}
        {edit}
        {revisionLine}
      </div>
    </PanelShell>
  );
}

function PanelShell({
  tone,
  icon,
  title,
  titleId,
  text,
  children,
}: {
  tone: PanelTone;
  icon: ReactNode;
  title: ReactNode;
  titleId: string;
  text: ReactNode;
  children?: ReactNode;
}) {
  return (
    <Card
      aria-labelledby={titleId}
      tone={tone === 'alert' ? 'alert' : tone === 'warn' ? 'warn' : 'default'}
      className={cx('v2-device-cfg', `is-${tone}`)}
    >
      <span className="v2-device-cfg__tile" aria-hidden="true">
        {icon}
      </span>
      <div className="v2-device-cfg__body">
        <div className="v2-device-cfg__intro">
          <h2 id={titleId} className="v2-device-cfg__title">
            {title}
          </h2>
          <p className="v2-device-cfg__text">{text}</p>
        </div>
        {children}
      </div>
    </Card>
  );
}

/* ===============================================================================================================
   Remote actions (Message / Kiosk & apps / Device / Power use / Reset and wipe)
   =============================================================================================================== */

/** The Remote actions card's id: the header menu's "All actions" scrolls to it and focuses it. */
export const REMOTE_ACTIONS_ID = 'v2-device-remote-actions';

type ActionRunner = (t: CommandTemplateExt) => void;

interface Tile {
  key: string;
  label: string;
  icon: ReactNode;
  /** A template key, or a local action. */
  run: () => void;
  /** What it does, in a tooltip. */
  tip?: string;
  /** Default subtle; the row's main action is primary. */
  variant?: 'primary' | 'subtle';
  /** Can't run on this device: left out, and the row's hint says why. */
  disabled?: boolean;
  /** Whether it is available isn't known yet: a placeholder of its size stands in for it. */
  loading?: boolean;
}

function ActionHead({ id, title, sub }: { id: string; title: string; sub: string }) {
  return (
    <div className="v2-device-actions__head">
      <span id={id} className="v2-device-actions__title">
        {title}
      </span>
      <span className="v2-device-actions__sub">{sub}</span>
    </div>
  );
}

function ActionRow({
  title,
  sub,
  tiles,
  busy,
  hint,
}: {
  title: string;
  sub: string;
  tiles: Tile[];
  busy: boolean;
  /** A note under the buttons: why one is left out. */
  hint?: ReactNode;
}) {
  const id = useId();
  return (
    <div className="v2-device-actions__row" role="group" aria-labelledby={id}>
      <ActionHead id={id} title={title} sub={sub} />
      <div className="v2-device-actions__tiles">
        {tiles.filter((t) => !t.disabled).map((t) =>
          t.loading ? (
            <Skeleton key={t.key} width="11em" height="control" />
          ) : (
            <Tooltip key={t.key} content={t.tip}>
              <Button
                variant={t.variant ?? 'subtle'}
                icon={t.icon}
                pending={busy}
                onClick={t.run}
              >
                {t.label}
              </Button>
            </Tooltip>
          ),
        )}
        {hint ? (
          <p className="v2-device-actions__hint">
            {hint}
          </p>
        ) : null}
      </div>
    </div>
  );
}

/** The configured-kiosk action in Remote actions: absent (the hint says why), or offered, possibly unavailable. */
export interface KioskReturnOffer {
  /** Show "Return to configured kiosk". */
  offered: boolean;
  /** Offered but unavailable: left out, and the hint says why. */
  disabled?: boolean;
  /** Under the kiosk buttons: why there is no configured kiosk, or why it can't be used now. */
  hint?: ReactNode;
  onReturn: () => void;
}

export function RemoteActions({
  busy,
  onAction,
  onEnterKiosk,
  kioskReturn,
  onInstallConfigApps,
  powerMode,
  powerPending,
  configPowerMode,
  locationMode,
  locationPending,
  locationUnknown,
  doNotTrack,
  agentVersion,
  settling = false,
}: {
  busy: boolean;
  onAction: ActionRunner;
  /** Opens the custom (one-time) kiosk dialog. */
  onEnterKiosk: () => void;
  kioskReturn: KioskReturnOffer;
  onInstallConfigApps: () => void;
  /** Selected connection mode ('alwaysOn' | 'adaptive'), from state or the request just sent. */
  powerMode: string | undefined;
  powerPending: boolean;
  /** The connection mode the configuration sets ('alwaysOn' | 'adaptive'), or undefined when it doesn't manage it. */
  configPowerMode: string | undefined;
  /** Selected location mode ('active' | 'passive'), when known. */
  locationMode: string | undefined;
  locationPending: boolean;
  /** The current location mode can't be told (a device-level change was sent before; the agent doesn't report it). */
  locationUnknown: boolean;
  doNotTrack: boolean | null;
  /** The device's agent version, when reported: Clear PIN lockout needs CLEAR_PIN_LOCKOUT_AGENT. */
  agentVersion?: string | null;
  /** The device's first state report is still on its way: the actions that depend on it show placeholders. */
  settling?: boolean;
}) {
  const titleId = useId();
  // Unknown (not reported yet) stays available: the server holds the command from an agent that can't run it.
  const lockoutTooOld = versionAtLeast(agentVersion, CLEAR_PIN_LOCKOUT_AGENT) === false;
  const kioskHint =
    kioskReturn.hint || lockoutTooOld ? (
      <>
        {kioskReturn.hint}
        {kioskReturn.hint && lockoutTooOld ? ' ' : null}
        {lockoutTooOld ? `Clear PIN lockout needs agent ${CLEAR_PIN_LOCKOUT_AGENT} or later on the device.` : null}
      </>
    ) : undefined;
  const tile = (key: string, label: string, icon: ReactNode): Tile => ({
    key,
    label,
    icon,
    tip: TEMPLATE[key].description,
    run: () => onAction(TEMPLATE[key]),
  });
  const send = (key: string) => onAction(TEMPLATE[key]);

  return (
    <Card id={REMOTE_ACTIONS_ID} tabIndex={-1} aria-labelledby={titleId} className="v2-device-actions">
      <CardHeader title="Remote actions" titleId={titleId} className="v2-device-actions__h" />
      <ActionRow
        title="Message"
        sub="Get someone’s attention"
        busy={busy}
        tiles={[
          tile('alert', 'Send alert', <IconAlert />),
          tile('lockscreen-message', 'Lock-screen message', <IconScreenMessage />),
          tile('ring', 'Ring', <IconRing />),
          tile('ring-stop', 'Stop ringing', <IconStopRing />),
        ]}
      />
      <ActionRow
        title="Kiosk & apps"
        sub="What runs on screen"
        busy={busy}
        hint={kioskHint}
        tiles={[
          ...(kioskReturn.offered
            ? [
                {
                  key: 'kiosk-return',
                  label: 'Return to configured kiosk',
                  icon: <IconEnterKiosk />,
                  tip: 'Puts the device back into the kiosk its configuration defines.',
                  variant: 'primary' as const,
                  disabled: kioskReturn.disabled,
                  run: kioskReturn.onReturn,
                },
              ]
            : []),
          { key: 'kiosk-enter', label: 'Custom kiosk', icon: <IconEnterKiosk />, tip: TEMPLATE['kiosk-enter'].description, run: onEnterKiosk },
          tile('kiosk-exit', 'Exit kiosk', <IconExitKiosk />),
          { ...tile('kiosk-clear-lockout', 'Clear PIN lockout', <IconKey />), disabled: lockoutTooOld, loading: settling },
          {
            key: 'config-apps',
            label: 'Install configuration apps',
            icon: <IconDownload size={16} />,
            tip: 'Sends every app the configuration marks Install again. Apps added to it install at the next check-in.',
            run: onInstallConfigApps,
          },
        ]}
      />
      {/* Lock is the page header's quick action, so it isn't repeated here. */}
      <ActionRow title="Device" sub="Interrupts the user" busy={busy} tiles={[tile('reboot', 'Reboot', <IconPower />)]}
      />
      <div className="v2-device-actions__row" role="group" aria-labelledby={`${titleId}-pw`}>
        <ActionHead id={`${titleId}-pw`} title="Power use" sub="How often it reports" />
        {/* Two label / control pairs on one grid: both Segmented controls start at the same x (I14). */}
        <div className="v2-device-actions__power">
          <span className="v2-device-actions__seglabel" id={`${titleId}-conn`}>
            Connection
          </span>
          <span className="v2-device-actions__segctl">
            {settling && powerMode === undefined ? (
              <Skeleton width="15em" height="control" />
            ) : (
              <Segmented<string>
                aria-labelledby={`${titleId}-conn`}
                aria-describedby={configPowerMode ? `${titleId}-connhint` : undefined}
                value={powerMode}
                disabled={busy}
                onChange={(v) => send(v === 'alwaysOn' ? 'power-always' : 'power-adaptive')}
                options={[
                  { value: 'alwaysOn', label: 'Always-on' },
                  { value: 'adaptive', label: 'Battery-saver' },
                ]}
              />
            )}
            {powerPending ? <span className="v2-device-actions__pending">Waiting for the device</span> : null}
          </span>
          {configPowerMode ? (
            <p id={`${titleId}-connhint`} className="v2-device-actions__hint v2-device-actions__seghint">
              This device’s configuration sets Connectivity: {configPowerMode === 'alwaysOn' ? 'Always-on' : 'Battery-saver'}. A
              change here lasts until the configuration changes, the device restarts or the agent updates; to keep a mode,
              set it in the configuration.
            </p>
          ) : null}
          <span className="v2-device-actions__seglabel" id={`${titleId}-loc`}>
            Location
          </span>
          <span className="v2-device-actions__segctl">
            <Segmented<string>
              aria-labelledby={`${titleId}-loc`}
              aria-describedby={doNotTrack || locationUnknown ? `${titleId}-lochint` : undefined}
              value={doNotTrack ? undefined : locationMode}
              disabled={busy || doNotTrack === true}
              onChange={(v) => send(v === 'active' ? 'location-active' : 'location-passive')}
              options={[
                { value: 'active', label: 'Accurate' },
                { value: 'passive', label: 'Battery-saver' },
              ]}
            />
            {locationPending && !doNotTrack ? <span className="v2-device-actions__pending">Sent</span> : null}
          </span>
          {doNotTrack ? (
            <p id={`${titleId}-lochint`} className="v2-device-actions__hint v2-device-actions__seghint">
              {DO_NOT_TRACK_HINT}
            </p>
          ) : locationUnknown ? (
            <p id={`${titleId}-lochint`} className="v2-device-actions__hint v2-device-actions__seghint">
              The device doesn’t report its location mode; the last change was sent from this console.
            </p>
          ) : null}
        </div>
      </div>
      {/* Closed at the end, so they never sit beside Ring; each opens a confirmation. */}
      <details className="v2-device-actions__row v2-device-actions__reset">
        <summary>Reset and wipe</summary>
        <div className="v2-device-actions__tiles">
          <Tooltip content={TEMPLATE['passcode-reset'].description}>
            <Button variant="danger" icon={<IconKey />} pending={busy} onClick={() => send('passcode-reset')}>
              Reset passcode
            </Button>
          </Tooltip>
          <Tooltip content={TEMPLATE.wipe.description}>
            <Button variant="danger" icon={<IconFactoryReset />} pending={busy} onClick={() => send('wipe')}>
              Factory reset
            </Button>
          </Tooltip>
        </div>
      </details>
    </Card>
  );
}

/* ===============================================================================================================
   Action dialog (parameters and confirmations)
   =============================================================================================================== */

/** "WH-SCAN-07 · Warehouse scanner": which device a dialog acts on. */
export function DialogTarget({ device }: { device: Pick<DeviceView, 'number' | 'description'> }) {
  return (
    <p className="v2-device-target">
      Device <strong>{device.number}</strong>
      {device.description ? ` · ${device.description}` : null}
    </p>
  );
}

/**
 * Asks for a command's inputs or confirmation. The confirm button says the verb ("Reboot", "Factory reset"), never
 * "Confirm": solid red for what can't be undone (the destructive group), the normal primary otherwise. Keep it
 * mounted with `open` (and its template from useStickyValue) so it animates closed.
 */
export function ActionDialog({
  open = true,
  template,
  device,
  busy,
  onCancel,
  onSend,
}: {
  open?: boolean;
  template: CommandTemplateExt;
  /** Named in the dialog, so a confirmation always says which device it goes to. */
  device: Pick<DeviceView, 'number' | 'description'>;
  busy: boolean;
  onCancel: () => void;
  onSend: (values: Record<string, string>) => void;
}) {
  const intl = useIntl();
  const [values, setValues] = useState<Record<string, string>>({});
  const [confirmText, setConfirmText] = useState('');
  const formId = useId();
  const t = template;
  const dialogTitle = t.titleMessage ? intl.formatMessage(t.titleMessage) : (t.title ?? t.label);
  const typeToConfirm = t.confirm === 'type-to-confirm';
  const canSend = typeToConfirm
    ? confirmText === 'WIPE'
    : !t.params?.some((p) => p.required && !values[p.key]);
  const hasInputs = (t.params?.length ?? 0) > 0 || typeToConfirm;
  const irreversible = t.group === 'destructive';
  const submit = () => {
    if (open && !busy && canSend) onSend(values);
  };
  // Escape asks before typed input is lost. While a send runs the dialog can't close: closing would hide its outcome.
  const typed = confirmText !== '' || Object.values(values).some(Boolean);

  return (
    <Modal
      open={open}
      size="sm"
      role={t.danger ? 'alertdialog' : 'dialog'}
      title={dialogTitle}
      description={t.description}
      onClose={busy ? () => undefined : onCancel}
      dismissOnBackdrop={!hasInputs}
      dirty={typed && !busy}
      footer={
        <>
          <Button size="lg" disabled={busy} onClick={onCancel}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant={irreversible ? 'danger-primary' : 'primary'}
            disabled={!canSend}
            pending={busy}
            onClick={hasInputs ? undefined : submit}
            form={hasInputs ? formId : undefined}
            type={hasInputs ? 'submit' : 'button'}
          >
            {t.danger ? t.label : 'Send'}
          </Button>
        </>
      }
    >
      <DialogTarget device={device} />
      {hasInputs ? (
        <form
          id={formId}
          className="v2-device-actionform"
          onSubmit={(e) => {
            e.preventDefault();
            submit();
          }}
        >
          {t.params?.map((p) => (
            <Field key={p.key} label={p.label}>
              <Input
                type={p.kind === 'password' ? 'password' : p.kind === 'number' ? 'number' : 'text'}
                autoComplete={p.kind === 'password' ? 'new-password' : 'off'}
                placeholder={p.placeholder}
                required={p.required}
                value={values[p.key] ?? ''}
                onChange={(e) => setValues((v) => ({ ...v, [p.key]: e.target.value }))}
              />
            </Field>
          ))}
          {typeToConfirm ? (
            <Field
              label={
                <>
                  Type <strong>WIPE</strong> to confirm
                </>
              }
            >
              <Input value={confirmText} autoComplete="off" spellCheck={false} onChange={(e) => setConfirmText(e.target.value)} />
            </Field>
          ) : null}
        </form>
      ) : t.danger ? (
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          This interrupts whoever is using the device.
        </Callout>
      ) : null}
    </Modal>
  );
}

/* ===============================================================================================================
   Commands: the full history on the Activity tab
   =============================================================================================================== */

const DETAIL_LIMIT = 160;

// Who sent a command, after its name in the history (commandBy). The server decides what this viewer may see.
const byMessages = defineMessages<{
  person: { login: string }; personAs: { login: string; as: string }; support: { as: string };
  user: NoMessageValues; server: NoMessageValues; unrecorded: NoMessageValues;
}>({
  person: { id: 'device.commands.by.person', defaultMessage: 'by {login}' },
  personAs: { id: 'device.commands.by.personAs', defaultMessage: 'by {login} (as {as})' },
  support: {
    id: 'device.commands.by.support',
    defaultMessage: 'by Support (as {as})',
    description: 'Support: the service provider, signed in as this account',
  },
  user: { id: 'device.commands.by.user', defaultMessage: 'by a user' },
  server: { id: 'device.commands.by.server', defaultMessage: 'automatic', description: 'Sent by the server itself' },
  unrecorded: { id: 'device.commands.by.unrecorded', defaultMessage: 'sender not recorded' },
});

function commandByLabel(intl: IntlShape, by: CommandBy): string {
  switch (by.kind) {
    case 'person':
      return by.as
        ? intl.formatMessage(byMessages.personAs, { login: by.login, as: by.as })
        : intl.formatMessage(byMessages.person, { login: by.login });
    case 'support':
      return intl.formatMessage(byMessages.support, { as: by.as });
    default:
      return intl.formatMessage(byMessages[by.kind]);
  }
}

/** Long details clamped at 160 characters with show more / show less (classic CommandDetail). */
function CommandDetail({ text }: { text: string }) {
  const [open, setOpen] = useState(false);
  if (text.length <= DETAIL_LIMIT) return <>{text}</>;
  return (
    <>
      {open ? text : `${text.slice(0, DETAIL_LIMIT)}…`}{' '}
      <LinkButton tone="quiet" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
        {open ? 'show less' : 'show more'}
      </LinkButton>
    </>
  );
}

/**
 * Safe zero-secret command types that can be re-sent from command history without needing the original payload.
 * Never include secret- or input-bearing types (passcodeReset, kiosk.enter, alert, lockscreenMessage, app.install).
 */
export const RESENDABLE_TYPES: ReadonlySet<string> = new Set([
  'device.lock',
  'device.ring',
  'device.ringStop',
  'device.reboot',
  'apps.scan',
]);

/** Maps each template-backed resendable command type to its ACTION_TEMPLATES key so confirmations stay intact. */
export const RESEND_TEMPLATE_KEY: Readonly<Record<string, string>> = {
  'device.lock': 'lock',
  'device.ring': 'ring',
  'device.ringStop': 'ring-stop',
  'device.reboot': 'reboot',
};

const commandActionMessages = defineMessages<{
  cancel: NoMessageValues;
  resend: NoMessageValues;
  retryApply: NoMessageValues;
  actions: NoMessageValues;
  expiresIn: { remaining: string };
  expiresUnderMinute: NoMessageValues;
  expiringSoon: NoMessageValues;
}>({
  cancel: { id: 'device.commands.cancel', defaultMessage: 'Cancel' },
  resend: { id: 'device.commands.resend', defaultMessage: 'Re-send' },
  retryApply: { id: 'device.commands.retryApply', defaultMessage: 'Retry apply' },
  actions: { id: 'device.commands.actions', defaultMessage: 'Actions' },
  expiresIn: { id: 'device.commands.expiresIn', defaultMessage: 'Expires in {remaining}' },
  expiresUnderMinute: { id: 'device.commands.expiresUnderMinute', defaultMessage: 'Expires in <1m' },
  expiringSoon: { id: 'device.commands.expiringSoon', defaultMessage: 'Expiring soon' },
});

function formatExpiresIn(intl: IntlShape, expiresAt: number, now: number): string {
  const diff = expiresAt - now;
  if (diff <= 0) return intl.formatMessage(commandActionMessages.expiringSoon);
  if (diff < 60_000) return intl.formatMessage(commandActionMessages.expiresUnderMinute);
  const totalMin = Math.ceil(diff / 60_000);
  const days = Math.floor(totalMin / 1440);
  const hours = Math.floor((totalMin % 1440) / 60);
  const mins = totalMin % 60;
  let remaining: string;
  if (days > 0) remaining = hours > 0 ? `${days}d ${hours}h` : `${days}d`;
  else if (hours > 0) remaining = mins > 0 ? `${hours}h ${mins}m` : `${hours}h`;
  else remaining = `${mins}m`;
  return intl.formatMessage(commandActionMessages.expiresIn, { remaining });
}

export function CommandsCard({
  title,
  items,
  now,
  loaded,
  busy = false,
  scanning = false,
  onCancel,
  onResend,
  onRetry,
}: {
  title: string;
  items: CommandHistoryItem[];
  now: number;
  loaded: boolean;
  busy?: boolean;
  scanning?: boolean;
  onCancel?: (cmd: CommandHistoryItem) => Promise<void>;
  onResend?: (cmd: CommandHistoryItem) => void;
  onRetry?: () => void;
}) {
  const titleId = useId();
  const intl = useIntl();
  const [cancelling, setCancelling] = useState<ReadonlySet<string>>(() => new Set());
  const cancellingRef = useRef<Set<string>>(new Set());
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  async function handleCancel(cmd: CommandHistoryItem) {
    if (!onCancel) return;
    const key = String(cmd.id);
    if (cancellingRef.current.has(key)) return;
    cancellingRef.current.add(key);
    setCancelling((prev) => new Set(prev).add(key));
    try {
      await onCancel(cmd);
    } finally {
      cancellingRef.current.delete(key);
      if (mountedRef.current) {
        setCancelling((prev) => {
          const next = new Set(prev);
          next.delete(key);
          return next;
        });
      }
    }
  }

  const hasActions = Boolean(onCancel || onResend || onRetry);
  const columns: Column<CommandHistoryItem>[] = [
    {
      key: 'command',
      header: 'Command',
      className: 'v2-device-cmds__cmd',
      cell: (c) => {
        const detail = commandDetail(c);
        return (
          <>
            <span className="v2-device-cmds__name">{commandName(c.type)}</span>{' '}
            <span className="v2-device-cmds__by">· {commandByLabel(intl, commandBy(c))}</span>
            {detail ? (
              <>
                {' '}
                <span className="v2-device-cmds__detail">
                  · <CommandDetail text={detail} />
                </span>
              </>
            ) : null}
          </>
        );
      },
    },
    {
      key: 'status',
      header: 'Status',
      shrink: true,
      cell: (c) => {
        const st = commandStatus(c.status);
        const expiry =
          c.status === 'pending' && typeof c.expiresAt === 'number' && Number.isFinite(c.expiresAt)
            ? formatExpiresIn(intl, c.expiresAt, now)
            : null;
        return (
          <span className="v2-device-cmds__status">
            <StatusPill status={st.kind} label={st.label} dot={false} />
            {expiry && c.expiresAt != null ? (
              <span className="v2-device-cmds__expiry" title={fmtDateTime(c.expiresAt)}>
                {expiry}
              </span>
            ) : null}
          </span>
        );
      },
    },
    {
      key: 'when',
      header: 'When',
      shrink: true,
      align: 'right',
      className: 'v2-device-cmds__when',
      cell: (c) => {
        const when = commandTime(c);
        return when && isoTime(when) ? (
          <time dateTime={isoTime(when)} title={fmtDateTime(when)}>
            {fmtWhen(when, now)}
          </time>
        ) : (
          '—'
        );
      },
    },
    ...(hasActions
      ? [
          {
            key: 'actions',
            header: intl.formatMessage(commandActionMessages.actions),
            headerHidden: true,
            shrink: true,
            align: 'right' as const,
            className: 'v2-device-cmds__actions',
            cell: (c: CommandHistoryItem) => {
              const name = commandName(c.type);
              if (c.status === 'pending' && onCancel) {
                const pendingCancel = cancelling.has(String(c.id));
                return (
                  <LinkButton disabled={pendingCancel} onClick={() => void handleCancel(c)}>
                    {intl.formatMessage(commandActionMessages.cancel)}{' '}
                    <span className="v2-visually-hidden">{name}</span>
                  </LinkButton>
                );
              }
              if (c.status === 'failed' || c.status === 'expired') {
                if (RESENDABLE_TYPES.has(c.type) && onResend) {
                  const resendBusy = busy || (c.type === 'apps.scan' && scanning);
                  return (
                    <LinkButton disabled={resendBusy} onClick={() => onResend(c)}>
                      {intl.formatMessage(commandActionMessages.resend)}{' '}
                      <span className="v2-visually-hidden">{name}</span>
                    </LinkButton>
                  );
                }
                if (c.type === 'config.apply' && onRetry) {
                  return (
                    <LinkButton disabled={busy} onClick={onRetry}>
                      {intl.formatMessage(commandActionMessages.retryApply)}{' '}
                      <span className="v2-visually-hidden">{name}</span>
                    </LinkButton>
                  );
                }
              }
              return null;
            },
          },
        ]
      : []),
  ];
  return (
    <Card padding="list" clip aria-labelledby={titleId} className="v2-device-cmds">
      <CardHeader
        inset
        title={title}
        titleId={titleId}
        actions={
          items.length ? (
            <span className="v2-device-meta">
              {items.length} command{items.length === 1 ? '' : 's'}
            </span>
          ) : null
        }
      />
      {!loaded && !items.length ? (
        <SkeletonRows compact count={4} label={`Loading ${title.toLowerCase()}`} />
      ) : items.length ? (
        <Table<CommandHistoryItem> aria-label={title} rowPad={10} rows={items} rowKey={(c) => String(c.id)} columns={columns} />
      ) : (
        <div className="v2-device-cmds__empty">
          <EmptyState bare icon={<IconHistory />} title="No commands yet">
            Actions you send to this device show up here with their result.
          </EmptyState>
        </div>
      )}
    </Card>
  );
}
