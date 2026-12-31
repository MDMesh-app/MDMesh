import { useEffect, useId, useMemo, useState } from 'react';
import { defineMessages, FormattedMessage, useIntl, type NoMessageValues } from 'react-intl';
import { searchDevices, type DeviceView } from '../api/devices';
import { configReachMessages, listConfigurationNames, type ConfigurationSummary } from '../api/configurations';
import { getAppConfigLinks, updateAppConfigLinks, type AppConfigLink } from '../api/applications';
import { bulkInstall, commandErrorText } from '../api/commands';
import type { DeployModes, DeploySubject } from '../data/apps';
import { isCurrentlyQuiet, nextScheduleBoundaryMs, presenceOf } from '../data/fleetHealth';
import { useNow } from '../data/useNow';
import { useToast } from './toast';
import { Button } from './Button';
import { Callout } from './Card';
import { Field } from './Field';
import { ErrorState } from './ErrorState';
import { IconWarning } from './icons';
import { Checkbox, SearchInput, Select } from './Input';
import { Modal } from './Modal';
import { RelativeTime } from './RelativeTime';
import { SkeletonRows } from './Skeleton';
import { STATUS_META, StatusDot } from './Status';
import { TabPanel, Tabs } from './Tabs';
import './DeployModal.css';
import { apiErrorText } from '../api/errorText';

type Mode = 'device' | 'config';

const installOnce = defineMessages<{
  tab: NoMessageValues;
  note: NoMessageValues;
  quietWait: { count: number };
}>({
  tab: { id: 'apps.deploy.installOnce', defaultMessage: 'Install once' },
  note: {
    id: 'apps.deploy.installOnce.note',
    defaultMessage: 'Not part of a configuration: a kiosk won’t show it, and new or reset devices won’t get it.',
  },
  quietWait: {
    id: 'apps.deploy.quietWait',
    defaultMessage:
      '{count, plural, one {# selected device is} other {# selected devices are}} outside their connectivity schedule. APK downloads and installs wait until their connectivity window opens.',
  },
});

/**
 * Deploy dialog (classic components/DeployModal): add the app to a configuration (library apps only, and where a
 * library app opens), or install it once on any number of devices, offering the modes the role may use. Keep it
 * mounted while it closes (`open` false, the last subject kept) so it plays its exit; mount a fresh one (a new `key`)
 * for each opening.
 */
export function DeployModal({
  open = true,
  subject,
  modes,
  onClose,
  onAssigned,
}: {
  /** Default true: rendered means open. Pass false to close it with its exit motion. */
  open?: boolean;
  subject: DeploySubject;
  modes: DeployModes;
  onClose: () => void;
  /** After the app was added to a configuration (its "Used in" changed). */
  onAssigned?: (applicationId: number) => void;
}) {
  const toast = useToast();
  const intl = useIntl();
  const idBase = useId();
  const canAssign = subject.applicationId != null;
  // A configuration is how an app stays on its devices; installing once is the exception.
  const [chosenMode, setMode] = useState<Mode>(
    modes.configuration && canAssign ? 'config' : modes.devices ? 'device' : 'config',
  );
  // A role refresh can take a mode away while the dialog is open: the other one shows (the page closes the dialog
  // when the role has none left).
  const mode: Mode = chosenMode === 'device' ? (modes.devices ? 'device' : 'config') : modes.configuration ? 'config' : 'device';
  const [devices, setDevices] = useState<DeviceView[] | null>(null);
  const [devicesError, setDevicesError] = useState(false);
  const [configs, setConfigs] = useState<Pick<ConfigurationSummary, 'id' | 'name'>[]>([]);
  const [configsError, setConfigsError] = useState<string | null>(null);
  const [configsAttempt, setConfigsAttempt] = useState(0);
  const [picked, setPicked] = useState<Set<number>>(() => new Set());
  const [config, setConfig] = useState('');
  const [runAfter, setRunAfter] = useState(false);
  const [filter, setFilter] = useState('');
  const [busy, setBusy] = useState(false);
  const pollNow = useNow(30_000);
  const [clockNow, setClockNow] = useState<number>(() => Date.now());
  const now = Math.max(pollNow, clockNow);

  useEffect(() => {
    let cancelled = false;
    searchDevices({ pageSize: 1000 })
      .then((r) => !cancelled && setDevices(r.devices?.items ?? []))
      .catch(() => {
        if (cancelled) return;
        setDevices([]);
        setDevicesError(true);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    let cancelled = false;
    listConfigurationNames()
      .then((l) => {
        if (cancelled) return;
        setConfigs(l ?? []);
        setConfigsError(null);
      })
      .catch((e) => !cancelled && setConfigsError(apiErrorText(e)));
    return () => {
      cancelled = true;
    };
  }, [configsAttempt]);

  const shown = useMemo(() => {
    const q = filter.trim().toLowerCase();
    const list = devices ?? [];
    if (!q) return list;
    return list.filter((d) => `${d.number ?? ''} ${d.description ?? ''}`.toLowerCase().includes(q));
  }, [devices, filter]);

  // A wiped device erased itself: there is nothing to install on, so it can't be picked (as on the Devices page).
  const pickable = useMemo(() => shown.filter((d) => d.wipedAt == null), [shown]);
  const allShownPicked = pickable.length > 0 && pickable.every((d) => picked.has(d.id));
  const pickedDevices = useMemo(
    () => (devices ?? []).filter((d) => picked.has(d.id)),
    [devices, picked],
  );
  const pickedQuietCount = useMemo(
    () => pickedDevices.filter((d) => isCurrentlyQuiet(d, now)).length,
    [pickedDevices, now],
  );

  useEffect(() => {
    if (!open || pickedDevices.length === 0) return;
    const boundary = nextScheduleBoundaryMs(pickedDevices, now);
    if (boundary === null) return;
    const waitMs = Math.max(10, boundary - Date.now() + 25);
    const id = window.setTimeout(() => setClockNow(Date.now()), waitMs);
    return () => window.clearTimeout(id);
  }, [open, pickedDevices, now]);

  function toggle(id: number) {
    setPicked((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function toggleShown() {
    setPicked((prev) => {
      const next = new Set(prev);
      for (const d of pickable) {
        if (allShownPicked) next.delete(d.id);
        else next.add(d.id);
      }
      return next;
    });
  }

  async function pushNow() {
    if (picked.size === 0) return;
    const freshNow = Date.now();
    const freshQuietCount = pickedDevices.filter((d) => isCurrentlyQuiet(d, freshNow)).length;
    if (freshQuietCount > pickedQuietCount) {
      setClockNow(freshNow);
      return;
    }
    setBusy(true);
    try {
      const spec = { ...subject, runAfterInstall: runAfter };
      toast.push(...(await bulkInstall(intl, [...picked], spec, subject.label)));
      onClose();
    } catch (e) {
      toast.push('err', 'Install failed', commandErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function assignConfig() {
    if (!config || subject.applicationId == null) return;
    setBusy(true);
    try {
      const cid = Number(config);
      const links = await getAppConfigLinks(subject.applicationId);
      let found = false;
      const updated: AppConfigLink[] = links.map((l) => {
        if (l.configurationId !== cid) return l;
        found = true;
        return { ...l, action: 1, remove: false, notify: true };
      });
      if (!found) {
        updated.push({
          configurationId: cid,
          applicationId: subject.applicationId,
          action: 1,
          showIcon: true, // configurationApplications.showIcon is NOT NULL
          remove: false,
          notify: true,
        });
      }
      await updateAppConfigLinks({ applicationId: subject.applicationId, configurations: updated });
      const name = configs.find((c) => c.id === cid)?.name ?? 'configuration';
      toast.push('ok', `Added ${subject.label}`, intl.formatMessage(configReachMessages.appAdded, { name }));
      onAssigned?.(subject.applicationId);
      onClose();
    } catch (e) {
      toast.push('err', 'Assign failed', apiErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  const canSubmit = mode === 'device' ? picked.size > 0 : !!config;
  const submitLabel =
    mode === 'device'
      ? picked.size > 0
        ? `Deploy to ${picked.size} device${picked.size === 1 ? '' : 's'}`
        : 'Deploy'
      : 'Add to configuration';

  return (
    <Modal
      open={open}
      onClose={() => !busy && onClose()}
      dismissOnBackdrop={!busy}
      title={`Deploy ${subject.label}`}
      description={
        <>
          <span className="v2-mono">{subject.packageName}</span>
          {subject.versionName ? (
            <FormattedMessage
              id="apps.deploy.version"
              defaultMessage=" · version {name}"
              values={{ name: subject.versionName }}
            />
          ) : subject.versionCode != null ? (
            ` · version code ${subject.versionCode}`
          ) : null}
          {subject.parts?.length ? ` · ${subject.parts.length} parts` : ''}
        </>
      }
      footer={
        <>
          <Button size="lg" onClick={onClose} disabled={busy}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="primary"
            disabled={!canSubmit}
            disabledReason={
              mode === 'device' ? (
                <FormattedMessage id="apps.deploy.blocked.device" defaultMessage="Pick at least one device." />
              ) : (
                <FormattedMessage id="apps.deploy.blocked.configuration" defaultMessage="Pick a configuration." />
              )
            }
            pending={busy}
            pendingLabel={<FormattedMessage id="apps.deploy.pending" defaultMessage="Deploying" />}
            onClick={() => void (mode === 'device' ? pushNow() : assignConfig())}
          >
            {submitLabel}
          </Button>
        </>
      }
    >
      <div className="v2-deploy">
        <Tabs
          size="md"
          idBase={idBase}
          aria-label="How to deploy"
          value={mode}
          onChange={setMode}
          items={[
            ...(modes.configuration ? [{ key: 'config' as const, label: 'Add to a configuration', disabled: !canAssign }] : []),
            ...(modes.devices ? [{ key: 'device' as const, label: intl.formatMessage(installOnce.tab) }] : []),
          ]}
        />
        {modes.configuration && !canAssign ? (
          <p className="v2-deploy__note">Only apps in the library can be added to a configuration.</p>
        ) : null}

        {mode === 'device' ? (
          <TabPanel idBase={idBase} tabKey="device" className="v2-deploy__panel">
            <p className="v2-deploy__note">{intl.formatMessage(installOnce.note)}</p>
            <div className="v2-deploy__tools">
              <SearchInput
                className="v2-deploy__search"
                aria-label="Filter devices"
                placeholder="Filter devices"
                value={filter}
                onChange={setFilter}
              />
              {pickable.length > 0 ? (
                <Checkbox
                  label={allShownPicked ? 'Clear shown' : `Select all ${pickable.length} shown`}
                  checked={allShownPicked}
                  indeterminate={!allShownPicked && pickable.some((d) => picked.has(d.id))}
                  onChange={toggleShown}
                />
              ) : null}
            </div>
            {devices === null ? (
              <div className="v2-deploy__list" aria-busy="true">
                <SkeletonRows compact count={4} label="Loading devices" />
              </div>
            ) : (
              <ul className="v2-deploy__list" aria-label="Devices">
                {shown.length === 0 ? (
                  <li className="v2-deploy__empty">
                    {devicesError ? 'Couldn’t load devices.' : devices.length === 0 ? 'No devices yet.' : 'No devices match.'}
                  </li>
                ) : (
                  shown.map((d) => {
                    // As on the Devices page, without its configuration check (this dialog doesn't load it).
                    const presence = STATUS_META[presenceOf(d.lastUpdate, false, now, d.wipedAt, d)];
                    return (
                      <li key={d.id}>
                        <label className="v2-deploy__row">
                          <Checkbox
                            checked={picked.has(d.id)}
                            disabled={d.wipedAt != null}
                            onChange={() => toggle(d.id)}
                          />
                          <StatusDot tone={presence.tone} shape={presence.shape} />
                          <span className="v2-visually-hidden">{presence.label}, </span>
                          <span className="v2-deploy__num">{d.number || '—'}</span>
                          <span className="v2-deploy__desc">{d.description}</span>
                          <RelativeTime className="v2-deploy__seen" value={d.lastUpdate} />
                        </label>
                      </li>
                    );
                  })
                )}
              </ul>
            )}
            {pickedQuietCount > 0 ? (
              <Callout tone="warn" role="alert" icon={<IconWarning size={16} />}>
                {intl.formatMessage(installOnce.quietWait, { count: pickedQuietCount })}
              </Callout>
            ) : null}
            <div className="v2-deploy__foot">
              <Checkbox label="Launch the app after install" checked={runAfter} onChange={(e) => setRunAfter(e.target.checked)} />
              <span className="v2-deploy__count" aria-live="polite">
                {picked.size} selected
              </span>
            </div>
          </TabPanel>
        ) : (
          <TabPanel idBase={idBase} tabKey="config" className="v2-deploy__panel">
            {configsError ? (
              <ErrorState
                thing="configurations"
                detail={configsError}
                onRetry={() => setConfigsAttempt((n) => n + 1)}
              />
            ) : (
              <Field label="Configuration" help={intl.formatMessage(configReachMessages.appWillReach)}>
                <Select value={config} onChange={(e) => setConfig(e.target.value)}>
                  <option value="">Select a configuration</option>
                  {configs.map((c) => (
                    <option key={c.id} value={String(c.id)}>
                      {c.name}
                    </option>
                  ))}
                </Select>
              </Field>
            )}
          </TabPanel>
        )}
      </div>
    </Modal>
  );
}
