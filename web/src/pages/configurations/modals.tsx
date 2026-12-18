import { useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { defineMessages, FormattedMessage, useIntl, type IntlShape } from 'react-intl';
import {
  copyConfiguration,
  deleteConfiguration,
  getConfigurations,
  type Configuration,
} from '../../api/configurations';
import { appCategory, type AppCategory, type Application } from '../../api/applications';
import { CONFIG_FIELDS } from '../../data/configFields';
import { paths } from '../../routes';
import {
  AppTile,
  Button,
  ButtonLink,
  Checkbox,
  EmptyState,
  Field,
  IconCheckSmall,
  Input,
  Modal,
  SearchInput,
  Segmented,
  useStickyValue,
  useToast,
} from '../../ui';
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
          pendingLabel="Duplicating…"
        >
          Duplicate
        </Button>
      </div>
    </form>
  );
}

/**
 * Delete confirmation (classic: window.confirm). While devices use the configuration the server refuses the delete, so
 * the dialog offers none: it says to move them first and links to them. With the count stale or unknown, the server's
 * refusal comes back as a toast.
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
  const toast = useToast();
  const [busy, setBusy] = useState(false);
  // Kept mounted with what it last showed, so it plays its exit (useStickyValue).
  const shown = useStickyValue(target ? { target, deviceCount, wipedCount } : null);
  const used = shown?.deviceCount ?? 0;

  async function go() {
    if (!target || target.id == null) return;
    setBusy(true);
    try {
      await deleteConfiguration(target.id);
      toast.push('ok', 'Configuration deleted', target.name);
      onDeleted(target);
    } catch (e) {
      // The server refuses with error.configuration.device.use while devices use it.
      const key = e instanceof Error ? e.message : '';
      toast.push('err', 'Delete failed', /device/i.test(key) ? 'Devices still use this configuration.' : errMessage(e));
      onClose();
    } finally {
      setBusy(false);
    }
  }

  if (shown && used > 0) {
    const wiped = shown.wipedCount;
    // The Devices list shows wiped devices only under its Wiped filter.
    const to = `${paths.devices}?${wiped === used ? 'status=wiped&' : ''}config=${shown.target.id}`;
    return (
      <Modal
        open={target != null}
        onClose={onClose}
        size="sm"
        title={`Move ${plural(used, 'device')} first`}
        description={`“${shown.target.name}” can’t be deleted while devices use it. Move them to another configuration, then delete it.`}
        footer={
          <>
            <Button size="lg" onClick={onClose}>
              Close
            </Button>
            <ButtonLink size="lg" variant="primary" to={to}>
              Show the devices
            </ButtonLink>
          </>
        }
      >
        {wiped > 0 ? (
          <p className="v2-configs-modalnote">
            That includes {plural(wiped, 'wiped device')}, listed under the Wiped filter on Devices.
          </p>
        ) : null}
      </Modal>
    );
  }

  return (
    <Modal
      open={target != null}
      onClose={busy ? () => undefined : onClose}
      role="alertdialog"
      size="sm"
      title="Delete configuration?"
      description={shown ? `“${shown.target.name}” and its settings are deleted for good.` : undefined}
      footer={
        <>
          <Button size="lg" onClick={onClose} disabled={busy}>
            Cancel
          </Button>
          <Button size="lg" variant="danger-primary" onClick={() => void go()} pending={busy} pendingLabel="Deleting…">
            Delete configuration
          </Button>
        </>
      }
    />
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

const CAT_LABEL: Record<AppCategory, string> = { uploaded: 'Uploaded', system: 'System', web: 'Web apps' };
// Web apps are not offered: configurations assign installable apps only (the editor leaves them out of the library).
const CAT_ORDER: AppCategory[] = ['uploaded', 'system'];

/** Searchable, categorised, multi-select app picker (classic AppPicker). Defaults to "Uploaded". */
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
  return (
    <Modal open={open} onClose={onClose} title="Add apps" size="lg">
      <PickerBody key={session} apps={apps} excludeIds={excludeIds} onAdd={onAdd} onClose={onClose} />
    </Modal>
  );
}

function PickerBody({
  apps,
  excludeIds,
  onAdd,
  onClose,
}: {
  apps: Application[];
  excludeIds: Set<number>;
  onAdd: (apps: Application[]) => void;
  onClose: () => void;
}) {
  const [q, setQ] = useState('');
  const [picked, setPicked] = useState<Set<number>>(new Set());
  const available = useMemo(() => apps.filter((a) => !excludeIds.has(a.id)), [apps, excludeIds]);
  const counts = useMemo(() => {
    const c: Record<AppCategory, number> = { uploaded: 0, system: 0, web: 0 };
    for (const a of available) c[appCategory(a)]++;
    return c;
  }, [available]);
  const tabs = CAT_ORDER.filter((c) => counts[c] > 0);
  const [cat, setCat] = useState<AppCategory>(counts.uploaded > 0 ? 'uploaded' : (tabs[0] ?? 'uploaded'));

  const shown = useMemo(() => {
    const needle = q.trim().toLowerCase();
    return available
      .filter((a) => appCategory(a) === cat)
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
            aria-label="Category"
            value={cat}
            onChange={setCat}
            options={tabs.map((c) => ({ value: c, label: CAT_LABEL[c], count: counts[c] }))}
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
