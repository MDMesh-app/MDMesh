import { useEffect, useRef, useState } from 'react';
import { FormattedMessage, useIntl } from 'react-intl';
import { getLatestScan, scanApps, type ScanSnapshot } from '../../api/deviceApps';
import { searchDevices, type DeviceView } from '../../api/devices';
import { CORE_ACTION_ACCESS } from '../../ext/core/access';
import { usePermission } from '../../ext/permissions';
import { Button, Callout, Field, Input, Modal, Select } from '../../ui';
import { fmtDateTime } from '../../ui/format';

const PAGE_SIZE = 50;
const MAX_APPS = 100;
const PACKAGE = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*$/i;

function displayLabel(pkg: string, label: unknown): string {
  if (typeof label !== 'string') return pkg.slice(0, 160);
  return label.replace(/[\p{Cc}\p{Cs}]/gu, '').slice(0, 160).replace(/\p{Cs}$/u, '').trim() || pkg.slice(0, 160);
}

export function ExistingKioskApps({ configurationId, selected, managedPackages, readOnly, onChange }: {
  configurationId?: number;
  selected: Record<string, string>;
  managedPackages: ReadonlySet<string>;
  readOnly: boolean;
  onChange: (next: Record<string, string>) => void;
}) {
  const intl = useIntl();
  const [open, setOpen] = useState(false);
  const entries = Object.entries(selected).sort((a, b) => a[1].localeCompare(b[1]));

  function remove(pkg: string) {
    const next = { ...selected };
    delete next[pkg];
    onChange(next);
  }

  if (readOnly && entries.length === 0) return null;
  return (
    <section className="v2-cfged-existing-apps">
      <div className="v2-cfged-existing-apps__heading">
        <h3><FormattedMessage id="configurations.existingApps.title" defaultMessage="Already installed on devices" /></h3>
        {!readOnly && configurationId != null && (
          <Button size="sm" onClick={() => setOpen(true)} disabled={entries.length >= MAX_APPS}>
            <FormattedMessage id="configurations.existingApps.open" defaultMessage="Add from device scan" />
          </Button>
        )}
      </div>
      <p>
        <FormattedMessage id="configurations.existingApps.help"
          defaultMessage="The kiosk shows these apps on devices where they are installed and launchable. MDMesh will not install them." />
      </p>
      {entries.length > 0 && (
        <ul className="v2-cfged-existing-apps__list">
          {entries.map(([pkg, label]) => (
            <li key={pkg}>
              <div>
                <strong>{label}</strong>
                <code>{pkg}</code>
                {managedPackages.has(pkg) && (
                  <span><FormattedMessage id="configurations.existingApps.managed" defaultMessage="Visibility comes from the managed app settings." /></span>
                )}
              </div>
              {!readOnly && (
                <Button size="sm" variant="ghost" onClick={() => remove(pkg)} aria-label={intl.formatMessage({
                  id: 'configurations.existingApps.removeNamed', defaultMessage: 'Remove {app} from kiosk',
                }, { app: label })}>
                  <FormattedMessage id="configurations.existingApps.remove" defaultMessage="Remove" />
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {open && configurationId != null && (
        <ExistingAppsPicker configurationId={configurationId} selected={selected} managedPackages={managedPackages}
          onClose={() => setOpen(false)} onAdd={(pkg, label) => onChange({ ...selected, [pkg]: label })} />
      )}
    </section>
  );
}

function ExistingAppsPicker({ configurationId, selected, managedPackages, onClose, onAdd }: {
  configurationId: number;
  selected: Record<string, string>;
  managedPackages: ReadonlySet<string>;
  onClose: () => void;
  onAdd: (pkg: string, label: string) => void;
}) {
  const intl = useIntl();
  const canScan = usePermission(CORE_ACTION_ACCESS.editDevices);
  const [page, setPage] = useState(1);
  const [devices, setDevices] = useState<DeviceView[] | null>(null);
  const [total, setTotal] = useState(0);
  const [device, setDevice] = useState('');
  const [deviceError, setDeviceError] = useState(false);
  const [savedScan, setSavedScan] = useState<{ device: string; snapshot: ScanSnapshot } | null>(null);
  const [loadingScan, setLoadingScan] = useState(false);
  const [scanning, setScanning] = useState(false);
  const [scanError, setScanError] = useState(false);
  const [search, setSearch] = useState('');
  const scanRequest = useRef<AbortController | null>(null);

  useEffect(() => {
    let live = true;
    setDevices(null);
    setDevice('');
    setDeviceError(false);
    searchDevices({ configurationId, pageNum: page, pageSize: PAGE_SIZE }).then(({ devices: result }) => {
      if (!live) return;
      const eligible = result.items.filter((item) => item.configurationId === configurationId && !item.wipedAt);
      setDevices(eligible);
      setTotal(result.totalItemsCount);
      setDevice(eligible[0]?.number ?? '');
    }).catch(() => { if (live) setDeviceError(true); });
    return () => { live = false; };
  }, [configurationId, page]);

  useEffect(() => {
    setSavedScan(null);
    setScanError(false);
    setScanning(false);
    setLoadingScan(Boolean(device));
    if (!device) return;
    const request = new AbortController();
    scanRequest.current = request;
    void getLatestScan(device, request.signal).then((snapshot) => {
      if (!request.signal.aborted) {
        setSavedScan(snapshot ? { device, snapshot } : null);
        setLoadingScan(false);
      }
    });
    return () => request.abort();
  }, [device]);

  async function runScan() {
    const signal = scanRequest.current?.signal;
    if (!canScan || !device || !signal || signal.aborted) return;
    setScanError(false);
    setScanning(true);
    try {
      const apps = await scanApps(device, signal);
      if (!signal.aborted) setSavedScan({ device, snapshot: { apps, scannedAt: Date.now() } });
    } catch {
      if (!signal.aborted) setScanError(true);
    } finally {
      if (!signal.aborted) setScanning(false);
    }
  }

  const scan = savedScan?.device === device ? savedScan.snapshot : null;
  const matches = search.trim().toLowerCase();
  const apps = [...new Map(scan?.apps
    .filter((app) => app.launchable !== false && app.pkg.length <= 255 && PACKAGE.test(app.pkg))
    .map(({ pkg, label }) => [pkg, displayLabel(pkg, label)]) ?? []).entries()]
    .filter(([pkg, label]) => `${label} ${pkg}`.toLowerCase().includes(matches))
    .sort((a, b) => a[1].localeCompare(b[1]));
  const selectedPackages = new Set(Object.keys(selected));
  const full = selectedPackages.size >= MAX_APPS;

  return (
    <Modal open onClose={onClose}
      title={intl.formatMessage({ id: 'configurations.existingApps.pickerTitle', defaultMessage: 'Add installed apps to kiosk' })}
      footer={<Button onClick={onClose}><FormattedMessage id="configurations.existingApps.done" defaultMessage="Done" /></Button>}>
      {deviceError ? <Callout tone="alert"><FormattedMessage id="configurations.existingApps.deviceError" defaultMessage="Could not load devices for this configuration." /></Callout> : null}
      {!devices && !deviceError ? <p><FormattedMessage id="configurations.existingApps.loadingDevices" defaultMessage="Loading devices…" /></p> : null}
      {!!devices?.length && (
        <Field label={intl.formatMessage({ id: 'configurations.existingApps.device', defaultMessage: 'Scan source' })}>
          <Select value={device} onChange={(event) => setDevice(event.target.value)}>
            {devices.map((item) => <option key={item.number} value={item.number}>{item.description || item.number}</option>)}
          </Select>
        </Field>
      )}
      {devices?.length === 0 && <p><FormattedMessage id="configurations.existingApps.noDevices" defaultMessage="This page has no available devices assigned to the configuration." /></p>}
      {total > PAGE_SIZE && (
        <div className="v2-cfged-existing-apps__heading">
          <Button size="sm" disabled={page === 1 || devices === null} onClick={() => setPage(page - 1)}>
            <FormattedMessage id="configurations.existingApps.previousDevices" defaultMessage="Previous devices" />
          </Button>
          <Button size="sm" disabled={page * PAGE_SIZE >= total || devices === null} onClick={() => setPage(page + 1)}>
            <FormattedMessage id="configurations.existingApps.nextDevices" defaultMessage="Next devices" />
          </Button>
        </div>
      )}
      {device && (
        <>
          <div className="v2-cfged-existing-apps__heading">
            {loadingScan ? <p><FormattedMessage id="configurations.existingApps.loadingScan" defaultMessage="Loading saved scan…" /></p>
              : scan?.scannedAt ? <p><FormattedMessage id="configurations.existingApps.scanDate" defaultMessage="Saved scan from {date}" values={{ date: fmtDateTime(scan.scannedAt) }} /></p>
                : !scan && <p><FormattedMessage id="configurations.existingApps.noScan" defaultMessage="No saved app scan for this device." /></p>}
            <Button size="sm" onClick={() => void runScan()} disabled={!canScan || loadingScan || scanning}>
              {scanning ? <FormattedMessage id="configurations.existingApps.scanning" defaultMessage="Scanning…" />
                : <FormattedMessage id="configurations.existingApps.scan" defaultMessage="Scan now" />}
            </Button>
          </div>
          {!canScan && <p><FormattedMessage id="configurations.existingApps.scanPermission" defaultMessage="You need permission to edit devices to request a new scan." /></p>}
          {scanError && <Callout tone="alert"><FormattedMessage id="configurations.existingApps.scanError" defaultMessage="The device did not return a scan. Check that it is connected and try again." /></Callout>}
        </>
      )}
      {scan && (
        <>
          <Field label={intl.formatMessage({ id: 'configurations.existingApps.search', defaultMessage: 'Search scanned apps' })}>
            <Input type="search" value={search} onChange={(event) => setSearch(event.target.value)} />
          </Field>
          {apps.length === 0 && <p><FormattedMessage id="configurations.existingApps.noApps" defaultMessage="No launchable apps match." /></p>}
          <ul className="v2-cfged-existing-apps__list">
            {apps.map(([pkg, label]) => (
              <li key={pkg}>
                <div><strong>{label}</strong><code>{pkg}</code></div>
                {managedPackages.has(pkg) ? <FormattedMessage id="configurations.existingApps.managedApp" defaultMessage="Managed app" />
                  : selectedPackages.has(pkg) ? <FormattedMessage id="configurations.existingApps.added" defaultMessage="Added" />
                    : <Button size="sm" disabled={full} onClick={() => onAdd(pkg, label)} aria-label={intl.formatMessage({
                      id: 'configurations.existingApps.addNamed', defaultMessage: 'Add {app} to kiosk',
                    }, { app: label })}>
                      <FormattedMessage id="configurations.existingApps.add" defaultMessage="Add" />
                    </Button>}
              </li>
            ))}
          </ul>
        </>
      )}
    </Modal>
  );
}
