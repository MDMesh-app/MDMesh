import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type IntlShape } from 'react-intl';
import { Link } from 'react-router';
import {
  copyConfiguration,
  deleteConfiguration,
  getConfigurations,
  getConfigurationUsage,
  listConfigurationNames,
  setNewDevicesConfiguration,
  type Configuration,
  type ConfigurationUsage,
} from '../../api/configurations';
import { CORE_ACTION_ACCESS } from '../../ext/core/access';
import { usePermission } from '../../ext/permissions';
import { paths } from '../../routes';
import type { Application } from '../../api/applications';
import { APP_SOURCE_LABEL, appSourceOf, useServerBaseUrl, type AppSource } from '../appsModel';
import { CONFIG_FIELDS } from '../../data/configFields';
import {
  AppTile,
  Button,
  Checkbox,
  EmptyState,
  Field,
  IconCheckSmall,
  Input,
  Modal,
  SearchInput,
  Segmented,
  Select,
  useStickyValue,
  useToast,
} from '../../ui';
import { useRefocusAfterRemove } from '../../ui/useRefocusAfterRemove';
import { plural } from './sync';
import './modals.css';
import { apiErrorText } from '../../api/errorText';

const errMessage = apiErrorText;

const messages = defineMessages({
  duplicate: {
    id: 'configurations.name.duplicate',
    defaultMessage:
      'Another configuration has this name. Names must differ in more than upper and lower case or spaces at either end.',
  },
});

/** Why the server refused a delete, by its key: what still uses the configuration. */
const deleteRefusals = defineMessages({
  'error.configuration.device.use': {
    id: 'configurations.delete.refused.devices',
    defaultMessage: 'Devices still use this configuration.',
  },
  'error.configuration.new.device.default': {
    id: 'configurations.delete.refused.newDevices',
    defaultMessage: 'It is the configuration for new devices. Choose another one first.',
  },
  'error.configuration.enrollment.codes': {
    id: 'configurations.delete.refused.codes',
    defaultMessage:
      'Enrollment codes that still work enroll devices into it. Stop them on Enroll with another configuration chosen there, or wait until they expire.',
  },
});

/** The rule a save, rename or copy broke when the server says another configuration has the name; null otherwise. */
export const duplicateName = (intl: IntlShape, e: unknown) =>
  e instanceof Error && e.message === 'error.duplicate.configuration' ? intl.formatMessage(messages.duplicate) : null;

/**
 * A name as the server keeps it: spaces at either end removed, and only spaces, as the names' unique index trims. A scan
 * from each end, as a regular expression takes time in the square of a long run of spaces.
 */
export const trimName = (name: string) => {
  let start = 0;
  let end = name.length;
  while (start < end && name[start] === ' ') start++;
  while (end > start && name[end - 1] === ' ') end--;
  return name.slice(start, end);
};

/**
 * Copy a configuration on the server under a new name (classic CopyModal: "Copy" / "Use as template"). The server
 * copy (PUT /configurations/copy) takes every setting, the apps, configuration files and app settings of the saved
 * configuration; it is the one Duplicate path (list and editor). `onDone` gets the copy's id, found by its unique
 * name since the copy answers without one (null if it cannot be found).
 */
export function CopyConfigModal({
  source,
  note,
  onClose,
  onDone,
}: {
  source: Configuration | null;
  /** An extra line under the lead (the editor: unsaved changes are not copied). */
  note?: string;
  onClose: () => void;
  onDone: (name: string, id: number | null) => void;
}) {
  const [busy, setBusy] = useState(false);
  // A name other than the one offered: Escape asks before it is lost.
  const [dirty, setDirty] = useState(false);
  // Kept mounted with what it last showed, so it plays its exit (useStickyValue).
  const shown = useStickyValue(source);
  // Escape and the close button wait for a running copy (closing would hide its outcome).
  const close = () => {
    if (busy) return;
    setDirty(false);
    onClose();
  };
  const done = (name: string, id: number | null) => {
    setDirty(false);
    onDone(name, id);
  };
  return (
    <Modal
      open={source != null}
      onClose={close}
      title="Duplicate configuration"
      size="sm"
      dismissOnBackdrop={false}
      dirty={dirty && !busy}
    >
      {shown ? (
        <CopyForm
          key={shown.id}
          source={shown}
          note={note}
          busy={busy}
          setBusy={setBusy}
          onDirty={setDirty}
          onClose={close}
          onDone={done}
        />
      ) : null}
    </Modal>
  );
}

function CopyForm({
  source,
  note,
  busy,
  setBusy,
  onDirty,
  onClose,
  onDone,
}: {
  source: Configuration;
  note?: string;
  busy: boolean;
  setBusy: (b: boolean) => void;
  onDirty: (dirty: boolean) => void;
  onClose: () => void;
  onDone: (name: string, id: number | null) => void;
}) {
  const toast = useToast();
  const intl = useIntl();
  const offered = `${source.name} copy`;
  const [name, setName] = useState(offered);
  const [error, setError] = useState<string | null>(null);

  async function go(e: FormEvent) {
    e.preventDefault();
    const n = trimName(name);
    if (!n || source.id == null) return;
    setBusy(true);
    setError(null);
    try {
      await copyConfiguration(source.id, n, source.description as string | undefined);
    } catch (err) {
      const dup = duplicateName(intl, err);
      if (dup) setError(dup);
      toast.push('err', 'Duplicate failed', dup ?? errMessage(err));
      setBusy(false);
      return;
    }
    toast.push('ok', 'Configuration duplicated', n);
    const id = await getConfigurations().then(
      (list) => list.find((x) => x.name === n)?.id ?? null,
      () => null,
    );
    setBusy(false);
    onDone(n, id);
  }

  return (
    <form className="v2-configs-modalform" onSubmit={(e) => void go(e)}>
      <p className="v2-configs-modalform__lead">
        An editable copy of “{source.name}” with the same settings and apps. Devices stay on their current
        configuration.
      </p>
      {note ? <p className="v2-configs-modalform__lead">{note}</p> : null}
      <Field label="New name" error={error}>
        <Input
          value={name}
          onChange={(e) => {
            setName(e.target.value);
            onDirty(e.target.value !== offered);
          }}
          autoFocus
        />
      </Field>
      <div className="v2-configs-modalform__actions">
        <Button size="lg" onClick={onClose} disabled={busy}>
          Cancel
        </Button>
        <Button
          size="lg"
          variant="primary"
          type="submit"
          disabled={!trimName(name)}
          disabledReason={<FormattedMessage id="configs.duplicate.blocked.name" defaultMessage="Enter a name." />}
          pending={busy}
          pendingLabel="Duplicating"
        >
          Duplicate
        </Button>
      </div>
    </form>
  );
}

const deleteText = defineMessages({
  newDevices: {
    id: 'configurations.delete.newDevices',
    defaultMessage: 'New devices get this configuration, so the server will refuse to delete it.',
  },
  newDevicesChoose: { id: 'configurations.delete.newDevices.choose', defaultMessage: 'Configuration for new devices' },
  none: { id: 'configurations.delete.newDevices.none', defaultMessage: 'None (codes must name a configuration)' },
  newDevicesAsk: {
    id: 'configurations.delete.newDevices.ask',
    defaultMessage: 'Someone with Settings access can change it.',
  },
  onlyOne: {
    id: 'configurations.delete.newDevices.onlyOne',
    defaultMessage: 'It is the only configuration: set Configuration for new devices to None, or create another configuration first.',
  },
  stopCodes: { id: 'configurations.delete.codes.stop', defaultMessage: 'Stop these codes' },
  codesAsk: {
    id: 'configurations.delete.codes.ask',
    defaultMessage: 'Someone who can enroll devices can stop them on Enroll.',
  },
  devicesLink: { id: 'configurations.delete.devices.link', defaultMessage: 'Show them on Devices' },
  deleting: { id: 'configurations.delete.deleting', defaultMessage: 'Deleting' },
});

const codesText = defineMessages<{ codes: { codes: number; until: string } }>({
  codes: {
    id: 'configurations.delete.codes',
    defaultMessage:
      '{codes, plural, one {# enrollment code} other {# enrollment codes}} for this configuration still {codes, plural, one {works} other {work}}, until {until}.',
  },
});

/**
 * Delete confirmation. It asks the server what still uses the configuration (devices, the configuration for new
 * devices, enrollment codes that still work) and says so above a disabled Delete, with the fix where the user may make
 * it: another configuration for new devices, or stopping the codes. Without that answer (an older server, a failed
 * read) it warns with the devices the page counted, and the server decides.
 */
export function DeleteConfigModal({
  target,
  deviceCount,
  wipedCount = 0,
  onClose,
  onDeleted,
}: {
  target: Configuration | null;
  /** Devices using it, wiped ones included, from the sync summary (undefined = unknown). */
  deviceCount?: number;
  /** Of deviceCount: the wiped ones, which the Devices list only shows under its Wiped filter. */
  wipedCount?: number;
  onClose: () => void;
  onDeleted: (c: Configuration) => void;
}) {
  const intl = useIntl();
  const toast = useToast();
  const canSetNewDevices = usePermission(CORE_ACTION_ACCESS.setNewDevices);
  const canStopCodes = usePermission(CORE_ACTION_ACCESS.editDevices);
  const [busy, setBusy] = useState(false);
  const [moving, setMoving] = useState(false);
  const [usage, setUsage] = useState<ConfigurationUsage | null>(null);
  const [others, setOthers] = useState<{ id: number; name: string }[]>([]);
  const [stopCodes, setStopCodes] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Moving new devices away drops their choice from the dialog: focus then moves on to its next control.
  const moveFocus = useRefocusAfterRemove();
  // Kept mounted with what it last showed, so it plays its exit (useStickyValue).
  const shown = useStickyValue(target);
  const id = target?.id;

  // One load at a time: a newer one, another configuration's dialog or closing it drops an older answer.
  const loading = useRef<AbortController | null>(null);
  const load = useCallback(() => {
    loading.current?.abort();
    if (id == null) return;
    const ctl = new AbortController();
    loading.current = ctl;
    getConfigurationUsage(id, ctl.signal)
      .then(async (u) => {
        const known = u && typeof u.devices === 'number' ? u : null;
        // The configurations it could hand new devices to.
        const rest = known?.newDevices ? ((await listConfigurationNames()) ?? []).filter((c) => c.id !== id) : [];
        if (ctl.signal.aborted) return;
        setOthers(rest);
        setUsage(known);
      })
      .catch(() => !ctl.signal.aborted && setUsage(null));
  }, [id]);

  useEffect(() => {
    setUsage(null);
    setStopCodes(false);
    setError(null);
    load();
    return () => loading.current?.abort();
  }, [load]);

  async function moveNewDevices(value: string) {
    if (moving) return;
    setMoving(true);
    setError(null);
    try {
      await setNewDevicesConfiguration(value ? Number(value) : null);
      // Taken once it is saved, when focus is back on the choice from its listbox; the reload then drops the choice.
      moveFocus.remember();
    } catch (e) {
      setError(errMessage(e));
    } finally {
      setMoving(false);
      load();
    }
  }

  async function go() {
    if (!target || target.id == null) return;
    setBusy(true);
    setError(null);
    try {
      await deleteConfiguration(target.id, stopCodes && !!usage?.codes);
      toast.push('ok', 'Configuration deleted', target.name);
      onDeleted(target);
    } catch (e) {
      // Something started using it meanwhile: the dialog stays open and says what.
      // The server's key, looked up before apiErrorText puts an unknown key into words.
      const key = e instanceof Error ? e.message : '';
      const refusal = Object.prototype.hasOwnProperty.call(deleteRefusals, key)
        ? deleteRefusals[key as keyof typeof deleteRefusals]
        : null;
      setError(refusal ? intl.formatMessage(refusal) : errMessage(e));
      if (refusal) load();
    } finally {
      setBusy(false);
    }
  }

  const devices = usage ? usage.devices : (deviceCount ?? 0);
  const wiped = usage ? usage.wiped : wipedCount;
  const blocked = !!usage && (usage.devices > 0 || usage.newDevices || (usage.codes > 0 && !stopCodes));

  return (
    <Modal
      open={target != null}
      onClose={busy || moving ? () => undefined : onClose}
      role="alertdialog"
      size="sm"
      title="Delete configuration?"
      description={shown ? `“${shown.name}” and its settings are deleted for good.` : undefined}
      footer={
        <>
          <Button size="lg" onClick={onClose} disabled={busy || moving}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="danger-primary"
            onClick={() => void go()}
            disabled={blocked || moving}
            pending={busy}
            pendingLabel={intl.formatMessage(deleteText.deleting)}
          >
            Delete configuration
          </Button>
        </>
      }
    >
      {devices ? (
        <p className="v2-configs-modalnote">
          {plural(devices, 'device')} still {devices === 1 ? 'uses' : 'use'} this configuration, so the server
          will refuse to delete it. Move {devices === 1 ? 'it' : 'them'} to another configuration first.
          {wiped > 0 ? ` That includes ${plural(wiped, 'wiped device')}, listed under the Wiped filter on Devices.` : null}
          {usage && shown?.id != null ? (
            <>
              {' '}
              <Link to={`${paths.devices}?${wiped === devices ? 'status=wiped&' : ''}config=${shown.id}`}>{intl.formatMessage(deleteText.devicesLink)}</Link>
            </>
          ) : null}
        </p>
      ) : null}
      {usage?.newDevices ? (
        <div className="v2-configs-modalnote">
          <p>{intl.formatMessage(deleteText.newDevices)}</p>
          {others.length === 0 ? <p>{intl.formatMessage(deleteText.onlyOne)}</p> : null}
          {canSetNewDevices ? (
            <Field label={intl.formatMessage(deleteText.newDevicesChoose)}>
              {/* Not disabled while it saves (aria-busy): focus must stay on it to move on from it. */}
              <Select
                value={String(id)}
                disabled={busy}
                aria-busy={moving || undefined}
                onChange={(e) => void moveNewDevices(e.target.value)}
              >
                <option value={String(id)} disabled>
                  {shown?.name}
                </option>
                {others.map((c) => (
                  <option key={c.id} value={String(c.id)}>
                    {c.name}
                  </option>
                ))}
                <option value="">{intl.formatMessage(deleteText.none)}</option>
              </Select>
            </Field>
          ) : (
            <p>{intl.formatMessage(deleteText.newDevicesAsk)}</p>
          )}
        </div>
      ) : null}
      {usage?.codes ? (
        <div className="v2-configs-modalnote">
          <p>
            {intl.formatMessage(codesText.codes, {
              codes: usage.codes,
              until: intl.formatDate(usage.codesUntil ?? undefined, { dateStyle: 'medium', timeStyle: 'short' }),
            })}
          </p>
          {canStopCodes ? (
            <Checkbox
              label={intl.formatMessage(deleteText.stopCodes)}
              checked={stopCodes}
              disabled={busy}
              onChange={(e) => setStopCodes(e.target.checked)}
            />
          ) : (
            <p>{intl.formatMessage(deleteText.codesAsk)}</p>
          )}
        </div>
      ) : null}
      {error ? (
        <p className="v2-configs-modalnote" role="alert">
          {error}
        </p>
      ) : null}
    </Modal>
  );
}

/**
 * "New configuration": blank, or based on one of the built-in templates (classic NewChooser). The page opens it only
 * when there is a template to offer; with none, New configuration creates a blank one directly.
 */
export function NewConfigChooser({
  open,
  templates,
  onClose,
  onPick,
}: {
  open: boolean;
  templates: Configuration[];
  onClose: () => void;
  onPick: (base: Configuration | null) => void;
}) {
  // The choice: "blank" or a template id. Starts on Blank each time it opens.
  const [choice, setChoice] = useState('blank');
  const [wasOpen, setWasOpen] = useState(open);
  if (wasOpen !== open) {
    setWasOpen(open);
    if (open) setChoice('blank');
  }
  const options = [
    { value: 'blank', name: 'Blank configuration', sub: 'Set everything yourself.' },
    ...templates.map((t) => ({
      value: String(t.id),
      name: `Based on “${t.name}”`,
      sub: 'Its settings and apps, ready to change.',
    })),
  ];
  const create = (e: FormEvent) => {
    e.preventDefault();
    onPick(choice === 'blank' ? null : (templates.find((t) => String(t.id) === choice) ?? null));
  };
  return (
    <Modal
      open={open}
      onClose={onClose}
      title="New configuration"
      size="sm"
      footer={
        <>
          <Button size="lg" onClick={onClose}>
            Cancel
          </Button>
          <Button size="lg" variant="primary" type="submit" form="v2-configs-chooser">
            Create
          </Button>
        </>
      }
    >
      <form id="v2-configs-chooser" onSubmit={create}>
        <fieldset className="v2-configs-chooser">
          <legend className="v2-visually-hidden">Start from</legend>
          {options.map((o) => (
            <label key={o.value} className={choice === o.value ? 'v2-configs-chooser__opt is-on' : 'v2-configs-chooser__opt'}>
              <input
                type="radio"
                name="v2-configs-chooser"
                className="v2-visually-hidden"
                value={o.value}
                checked={choice === o.value}
                onChange={() => setChoice(o.value)}
              />
              <span className="v2-configs-chooser__text">
                <span className="v2-configs-chooser__name">{o.name}</span>
                <span className="v2-configs-chooser__sub">{o.sub}</span>
              </span>
              <span className="v2-configs-chooser__mark" aria-hidden="true">
                {choice === o.value ? <IconCheckSmall /> : null}
              </span>
            </label>
          ))}
        </fieldset>
      </form>
    </Modal>
  );
}

const FIELD_LABEL: Record<string, string> = Object.fromEntries(CONFIG_FIELDS.map((f) => [f.key, f.label]));
FIELD_LABEL.applications = 'Apps';
FIELD_LABEL.backgroundImageFileId = 'Background image';

/** Kiosk-change confirmation (classic KioskChangeConfirm). `count` null = unknown: still confirm, without a number. */
export function KioskConfirmModal({
  keys,
  count,
  saveDisabled = false,
  saveDisabledReason,
  onCancel,
  onConfirm,
}: {
  keys: string[] | null;
  count: number | null;
  saveDisabled?: boolean;
  saveDisabledReason?: ReactNode;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const shown = useStickyValue(keys);
  return (
    <Modal
      open={keys != null}
      onClose={onCancel}
      title={count == null ? 'Change kiosk on its devices?' : `Change kiosk on ${plural(count, 'device')}?`}
      footer={
        <>
          <Button size="lg" onClick={onCancel}>
            Keep editing
          </Button>
          <Button size="lg" variant="primary" onClick={onConfirm} disabled={saveDisabled} disabledReason={saveDisabledReason}>
            Save and apply
          </Button>
        </>
      }
    >
      <p className="v2-configs-modalnote">
        This edit changes kiosk settings ({(shown ?? []).map((k) => FIELD_LABEL[k] ?? k).join(', ')}). Every device
        assigned to this configuration will re-apply kiosk at its next check-in, usually within seconds. Turning kiosk
        off lifts it only on devices that entered kiosk through this configuration.
      </p>
    </Modal>
  );
}

// The Apps library's sources, then System. Web apps are not offered: configurations assign installable apps only (the
// editor leaves them out of the library).
const CAT_ORDER: AppSource[] = ['uploaded', 'link', 'bundle', 'fdroid', 'system'];

/** Searchable, multi-select app picker by source (classic AppPicker). Opens on the first source that has apps. */
export function AppPickerModal({
  open,
  apps,
  excludeIds,
  onAdd,
  onClose,
}: {
  open: boolean;
  apps: Application[];
  excludeIds: Set<number>;
  onAdd: (apps: Application[]) => void;
  onClose: () => void;
}) {
  // A fresh picker (no search, nothing ticked) each time it opens; kept mounted while it closes, for its exit.
  const [session, setSession] = useState(0);
  const [wasOpen, setWasOpen] = useState(open);
  if (wasOpen !== open) {
    setWasOpen(open);
    if (open) setSession((n) => n + 1);
  }
  // Read once with the editor, so the sources are known by the time it opens.
  const baseUrl = useServerBaseUrl() ?? null;
  return (
    <Modal open={open} onClose={onClose} title="Add apps" size="lg">
      <PickerBody key={session} apps={apps} baseUrl={baseUrl} excludeIds={excludeIds} onAdd={onAdd} onClose={onClose} />
    </Modal>
  );
}

function PickerBody({
  apps,
  baseUrl,
  excludeIds,
  onAdd,
  onClose,
}: {
  apps: Application[];
  baseUrl: string | null;
  excludeIds: Set<number>;
  onAdd: (apps: Application[]) => void;
  onClose: () => void;
}) {
  const [q, setQ] = useState('');
  const [picked, setPicked] = useState<Set<number>>(new Set());
  const available = useMemo(
    () => apps.filter((a) => !excludeIds.has(a.id)).map((a) => ({ a, source: appSourceOf(a, baseUrl) })),
    [apps, excludeIds, baseUrl],
  );
  const counts = useMemo(() => {
    const c: Partial<Record<AppSource, number>> = {};
    for (const { source } of available) c[source] = (c[source] ?? 0) + 1;
    return c;
  }, [available]);
  const tabs = CAT_ORDER.filter((c) => counts[c]);
  const [chosen, setChosen] = useState<AppSource | null>(null);
  const cat = chosen && tabs.includes(chosen) ? chosen : tabs[0];

  const shown = useMemo(() => {
    const needle = q.trim().toLowerCase();
    return available
      .filter(({ source }) => source === cat)
      .map(({ a }) => a)
      .filter((a) => !needle || `${a.name} ${a.pkg}`.toLowerCase().includes(needle))
      .sort((a, b) => a.name.localeCompare(b.name));
  }, [available, cat, q]);

  const toggle = (id: number) =>
    setPicked((p) => {
      const n = new Set(p);
      if (n.has(id)) n.delete(id);
      else n.add(id);
      return n;
    });

  return (
    <div className="v2-configs-picker">
      <div className="v2-configs-picker__top">
        <SearchInput
          className="v2-configs-picker__search"
          value={q}
          onChange={setQ}
          placeholder="Search apps"
          aria-label="Search apps"
          autoFocus
        />
        {tabs.length > 0 ? (
          <Segmented
            aria-label="Source"
            value={cat}
            onChange={setChosen}
            options={tabs.map((c) => ({ value: c, label: APP_SOURCE_LABEL[c], count: counts[c] }))}
          />
        ) : null}
      </div>
      <div className="v2-configs-picker__list" role="group" aria-label="Apps">
        {shown.length === 0 ? (
          <EmptyState
            bare
            title={apps.length === 0 ? 'The app library is empty' : available.length === 0 ? 'Every app is already added' : 'No apps here'}
          />
        ) : (
          shown.map((a) => (
            <label key={a.id} className={picked.has(a.id) ? 'v2-configs-picker__row is-on' : 'v2-configs-picker__row'}>
              <Checkbox checked={picked.has(a.id)} onChange={() => toggle(a.id)} />
              <AppTile name={a.name} size={32} />
              <span className="v2-configs-picker__meta">
                <span className="v2-configs-picker__name">{a.name}</span>
                <span className="v2-configs-picker__pkg">{a.pkg}</span>
              </span>
              {a.version ? <span className="v2-configs-picker__ver">{a.version}</span> : null}
            </label>
          ))
        )}
      </div>
      <div className="v2-configs-modalform__actions">
        <Button size="lg" onClick={onClose}>
          Cancel
        </Button>
        <Button
          size="lg"
          variant="primary"
          disabled={picked.size === 0}
          disabledReason={<FormattedMessage id="configs.appPicker.blocked.noApp" defaultMessage="Pick at least one app." />}
          onClick={() => {
            const chosen = apps.filter((a) => picked.has(a.id));
            if (chosen.length) onAdd(chosen);
            onClose();
          }}
        >
          {picked.size ? `Add ${picked.size}` : 'Add'}
        </Button>
      </div>
    </div>
  );
}
