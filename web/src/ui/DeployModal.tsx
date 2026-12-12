import { useEffect, useId, useMemo, useState } from 'react';
import { FormattedMessage } from 'react-intl';
import { searchDevices, type DeviceView } from '../api/devices';
import { listConfigurationNames, type ConfigurationSummary } from '../api/configurations';
import { getAppConfigLinks, updateAppConfigLinks, type AppConfigLink } from '../api/applications';
import { commandErrorText, installApp } from '../api/commands';
import type { DeployModes, DeploySubject } from '../data/apps';
import { presenceOf } from '../data/fleetHealth';
import { useNow } from '../data/useNow';
import { useToast } from './toast';
import { Button } from './Button';
import { Field } from './Field';
import { Checkbox, SearchInput, Select } from './Input';
import { Modal } from './Modal';
import { RelativeTime } from './RelativeTime';
import { SkeletonRows } from './Skeleton';
import { STATUS_META, StatusDot } from './Status';
import { TabPanel, Tabs } from './Tabs';
import './DeployModal.css';
import { apiErrorText, asSentence } from '../api/errorText';

type Mode = 'device' | 'config';

/**
 * Deploy dialog (classic components/DeployModal): push the app to any number of devices now, or add it to a
 * configuration (library apps only), offering the modes the role may use. Keep it mounted while it closes (`open`
 * false, the last subject kept) so it plays its exit; mount a fresh one (a new `key`) for each opening.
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
  const idBase = useId();
  const canAssign = subject.applicationId != null;
  const [chosenMode, setMode] = useState<Mode>(modes.devices ? 'device' : 'config');
  // A role refresh can take a mode away while the dialog is open: the other one shows (the page closes the dialog
  // when the role has none left).
  const mode: Mode = chosenMode === 'device' ? (modes.devices ? 'device' : 'config') : modes.configuration ? 'config' : 'device';
  const [devices, setDevices] = useState<DeviceView[] | null>(null);
  const [devicesError, setDevicesError] = useState(false);
  const [configs, setConfigs] = useState<Pick<ConfigurationSummary, 'id' | 'name'>[]>([]);
  const [picked, setPicked] = useState<Set<string>>(() => new Set());
  const [config, setConfig] = useState('');
  const [runAfter, setRunAfter] = useState(false);
  const [filter, setFilter] = useState('');
  const [busy, setBusy] = useState(false);
  const now = useNow(30_000);

  useEffect(() => {
    let cancelled = false;
    searchDevices({ pageSize: 1000 })
      .then((r) => !cancelled && setDevices(r.devices?.items ?? []))
      .catch(() => {
        if (cancelled) return;
        setDevices([]);
        setDevicesError(true);
      });
    listConfigurationNames()
      .then((l) => !cancelled && setConfigs(l ?? []))
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, []);

  const shown = useMemo(() => {
    const q = filter.trim().toLowerCase();
    const list = devices ?? [];
    if (!q) return list;
    return list.filter((d) => `${d.number ?? ''} ${d.description ?? ''}`.toLowerCase().includes(q));
  }, [devices, filter]);

  // A wiped device erased itself: there is nothing to install on, so it can't be picked (as on the Devices page).
  const pickable = useMemo(() => shown.filter((d) => d.wipedAt == null), [shown]);
  const allShownPicked = pickable.length > 0 && pickable.every((d) => picked.has(d.number));

  function toggle(num: string) {
    setPicked((prev) => {
      const next = new Set(prev);
      if (next.has(num)) next.delete(num);
      else next.add(num);
      return next;
    });
  }

  function toggleShown() {
    setPicked((prev) => {
      const next = new Set(prev);
      for (const d of pickable) {
        if (allShownPicked) next.delete(d.number);
        else next.add(d.number);
      }
      return next;
    });
  }

  async function pushNow() {
    if (picked.size === 0) return;
    setBusy(true);
    let ok = 0;
    let fail = 0;
    const reasons = new Set<string>();
    for (const num of picked) {
      try {
        await installApp(num, {
          url: subject.url,
          packageName: subject.packageName,
          versionCode: subject.versionCode,
          sha256: subject.sha256,
          runAfterInstall: runAfter,
          parts: subject.parts,
        });
        ok++;
      } catch (e) {
        fail++;
        const reason = commandErrorText(e).trim();
        // Each its own sentence: not every server text ends with a full stop.
        if (reason) reasons.add(asSentence(reason));
      }
    }
    setBusy(false);
    // Each different reason once: the same refusal for every device reads as one.
    toast.push(
      fail === 0 ? 'ok' : ok === 0 ? 'err' : 'warn',
      `Deploy ${subject.label}`,
      `${ok} device${ok === 1 ? '' : 's'} queued${fail ? `, ${fail} failed` : ''}.` + [...reasons].map((r) => ` ${r}`).join(''),
    );
    onClose();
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
      toast.push('ok', `Added ${subject.label}`, `Assigned to ${name}.`);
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
          {subject.versionCode != null ? ` · version code ${subject.versionCode}` : ''}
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
            pendingLabel={<FormattedMessage id="apps.deploy.pending" defaultMessage="Deploying…" />}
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
            ...(modes.devices ? [{ key: 'device' as const, label: 'Push to devices' }] : []),
            ...(modes.configuration ? [{ key: 'config' as const, label: 'Add to a configuration', disabled: !canAssign }] : []),
          ]}
        />
        {modes.configuration && !canAssign ? (
          <p className="v2-deploy__note">Only apps in the library can be added to a configuration.</p>
        ) : null}

        {mode === 'device' ? (
          <TabPanel idBase={idBase} tabKey="device" className="v2-deploy__panel">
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
                  indeterminate={!allShownPicked && pickable.some((d) => picked.has(d.number))}
                  onChange={toggleShown}
                />
              ) : null}
            </div>
            {devices === null ? (
              <div className="v2-deploy__list" aria-busy="true">
                <SkeletonRows compact count={4} label="Loading devices…" />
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
                    const presence = STATUS_META[presenceOf(d.lastUpdate, false, now, d.wipedAt)];
                    return (
                      <li key={d.id}>
                        <label className="v2-deploy__row">
                          <Checkbox
                            checked={picked.has(d.number)}
                            disabled={d.wipedAt != null}
                            onChange={() => toggle(d.number)}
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
            <div className="v2-deploy__foot">
              <Checkbox label="Launch the app after install" checked={runAfter} onChange={(e) => setRunAfter(e.target.checked)} />
              <span className="v2-deploy__count" aria-live="polite">
                {picked.size} selected
              </span>
            </div>
          </TabPanel>
        ) : (
          <TabPanel idBase={idBase} tabKey="config" className="v2-deploy__panel">
            <Field label="Configuration" help="Every device on this configuration installs the app on its next sync.">
              <Select value={config} onChange={(e) => setConfig(e.target.value)}>
                <option value="">Select a configuration</option>
                {configs.map((c) => (
                  <option key={c.id} value={String(c.id)}>
                    {c.name}
                  </option>
                ))}
              </Select>
            </Field>
          </TabPanel>
        )}
      </div>
    </Modal>
  );
}
