// The configuration editor's app access list: any app by package name, set to Allowed, Hidden or Suspended on the
// device. Not tied to the assigned apps, so preinstalled system apps (Chrome, YouTube) are listed too.
import { useState, type KeyboardEvent } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import {
  Button,
  Callout,
  Eyebrow,
  Field,
  IconButton,
  IconClose,
  IconWarning,
  Input,
  Select,
  Table,
  type Column,
} from '../../ui';

export type AppAccessState = 'allowed' | 'hidden' | 'suspended';
export interface AppAccessRule {
  packageName: string;
  state: AppAccessState;
}

/** The Play Store: hiding or suspending it has effects the admin is warned about. */
const PLAY_STORE = 'com.android.vending';

/** What the server accepts (`ConfigurationResource.validateManagedAppAccess`). */
const PACKAGE_NAME = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$/;
const MAX_PACKAGE_LENGTH = 255;

/** A package name, as the example in the field: technical text, not translated. */
const EXAMPLE_PACKAGE = 'com.android.chrome';

const STATES: AppAccessState[] = ['allowed', 'hidden', 'suspended'];

const messages = defineMessages({
  title: { id: 'configuration.appAccess.title', defaultMessage: 'App access' },
  intro: {
    id: 'configuration.appAccess.intro',
    defaultMessage:
      'Hide or suspend apps on the device, including preinstalled ones. Add any app by its package name, such as com.android.chrome.',
  },
  hidden: {
    id: 'configuration.appAccess.hidden',
    defaultMessage: "Hidden: the app disappears and can't be opened. Its data stays.",
  },
  suspended: {
    id: 'configuration.appAccess.suspended',
    defaultMessage: 'Suspended: the icon stays, greyed out, and opening it shows that the admin paused it.',
  },
  allowed: {
    id: 'configuration.appAccess.allowed',
    defaultMessage:
      'Allowed: not restricted by this list, the same as removing it. An app hidden during enrollment stays hidden.',
  },
  note: {
    id: 'configuration.appAccess.note',
    defaultMessage:
      'Apps the device needs, such as Settings, the keyboard and the launcher, and apps of an active kiosk stay available. Needs agent 0.7.0 or later, running as the device owner.',
  },
  playHidden: {
    id: 'configuration.appAccess.playHidden',
    defaultMessage:
      'With the Play Store hidden, apps from it stop updating and Google Play Protect may not check new installs. Apps with purchases may stop working.',
  },
  playSuspended: {
    id: 'configuration.appAccess.playSuspended',
    defaultMessage:
      'Most devices with Google Play refuse to suspend the Play Store. It then stays usable, and the device page says so. Choose Hidden instead.',
  },
  errorInvalid: {
    id: 'configuration.appAccess.errorInvalid',
    defaultMessage: 'Enter a package name, such as com.android.chrome.',
  },
  errorDuplicate: {
    id: 'configuration.appAccess.errorDuplicate',
    defaultMessage: 'This app is already on the list.',
  },
  empty: { id: 'configuration.appAccess.empty', defaultMessage: 'No apps are listed.' },
  tableLabel: { id: 'configuration.appAccess.tableLabel', defaultMessage: 'App access' },
  colApp: { id: 'configuration.appAccess.column.app', defaultMessage: 'App' },
  colAccess: { id: 'configuration.appAccess.column.access', defaultMessage: 'On devices' },
  colRemove: { id: 'configuration.appAccess.column.remove', defaultMessage: 'Remove' },
  addLabel: { id: 'configuration.appAccess.addLabel', defaultMessage: 'Package name' },
  add: { id: 'configuration.appAccess.add', defaultMessage: 'Add' },
  stateAllowed: { id: 'configuration.appAccess.state.allowed', defaultMessage: 'Allowed' },
  stateHidden: { id: 'configuration.appAccess.state.hidden', defaultMessage: 'Hidden' },
  stateSuspended: { id: 'configuration.appAccess.state.suspended', defaultMessage: 'Suspended' },
});

const appMessages = defineMessages<{ accessFor: { app: string }; remove: { app: string } }>({
  accessFor: { id: 'configuration.appAccess.accessFor', defaultMessage: 'Access for {app}' },
  remove: { id: 'configuration.appAccess.remove', defaultMessage: 'Remove {app} from the list' },
});

const STATE_LABEL = {
  allowed: messages.stateAllowed,
  hidden: messages.stateHidden,
  suspended: messages.stateSuspended,
};

export interface AppAccessProps {
  rules: AppAccessRule[];
  /** App names by package name, from the assigned apps. */
  names: ReadonlyMap<string, string>;
  readOnly: boolean;
  onChange: (rules: AppAccessRule[]) => void;
}

export function AppAccess({ rules, names, readOnly, onChange }: AppAccessProps) {
  const intl = useIntl();
  const [value, setValue] = useState('');
  const [error, setError] = useState<string | null>(null);

  const add = () => {
    const packageName = value.trim();
    if (!PACKAGE_NAME.test(packageName) || packageName.length > MAX_PACKAGE_LENGTH) {
      setError(intl.formatMessage(messages.errorInvalid));
    } else if (rules.some((r) => r.packageName === packageName)) {
      setError(intl.formatMessage(messages.errorDuplicate));
    } else {
      onChange([...rules, { packageName, state: 'hidden' }]);
      setValue('');
      setError(null);
    }
  };
  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    add();
  };
  const setState = (packageName: string, state: AppAccessState) =>
    onChange(rules.map((r) => (r.packageName === packageName ? { ...r, state } : r)));

  const label = (r: AppAccessRule) => names.get(r.packageName) ?? r.packageName;
  const columns: Column<AppAccessRule>[] = [
    {
      key: 'app',
      header: intl.formatMessage(messages.colApp),
      className: 'v2-cfged-access__app',
      cell: (r) => (
        <div className="v2-cfged-app__text">
          {names.has(r.packageName) ? <span className="v2-cfged-app__name">{names.get(r.packageName)}</span> : null}
          <span className="v2-cfged-app__pkg">{r.packageName}</span>
        </div>
      ),
    },
    {
      key: 'state',
      header: intl.formatMessage(messages.colAccess),
      shrink: true,
      cell: (r) => (
        <Select
          size="sm"
          aria-label={intl.formatMessage(appMessages.accessFor, { app: label(r) })}
          value={r.state}
          disabled={readOnly}
          onChange={(e) => setState(r.packageName, e.target.value as AppAccessState)}
        >
          {STATES.map((s) => (
            <option key={s} value={s}>
              {intl.formatMessage(STATE_LABEL[s])}
            </option>
          ))}
        </Select>
      ),
    },
    {
      key: 'rm',
      header: intl.formatMessage(messages.colRemove),
      headerHidden: true,
      shrink: true,
      cell: (r) =>
        readOnly ? null : (
          <div className="v2-rowactions">
            <IconButton
              size="xs"
              label={intl.formatMessage(appMessages.remove, { app: label(r) })}
              onClick={() => onChange(rules.filter((x) => x.packageName !== r.packageName))}
            >
              <IconClose />
            </IconButton>
          </div>
        ),
    },
  ];

  const play = rules.find((r) => r.packageName === PLAY_STORE);
  const playWarning =
    play?.state === 'hidden' ? messages.playHidden : play?.state === 'suspended' ? messages.playSuspended : null;

  return (
    <div className="v2-cfged-access">
      <Eyebrow as="h3">{intl.formatMessage(messages.title)}</Eyebrow>
      <p className="v2-cfged-access__help">{intl.formatMessage(messages.intro)}</p>
      <ul className="v2-cfged-access__help">
        <li>{intl.formatMessage(messages.hidden)}</li>
        <li>{intl.formatMessage(messages.suspended)}</li>
        <li>{intl.formatMessage(messages.allowed)}</li>
      </ul>
      <p className="v2-cfged-access__help">{intl.formatMessage(messages.note)}</p>
      <Table<AppAccessRule>
        aria-label={intl.formatMessage(messages.tableLabel)}
        columns={columns}
        rows={rules}
        rowKey={(r) => r.packageName}
        edge={0}
        rowPad={10}
        empty={<p className="v2-cfged-access__empty">{intl.formatMessage(messages.empty)}</p>}
      />
      {playWarning ? (
        <Callout tone="warn" icon={<IconWarning size={16} />}>
          {intl.formatMessage(playWarning)}
        </Callout>
      ) : null}
      {readOnly ? null : (
        <div className="v2-cfged-access__add">
          <Field label={intl.formatMessage(messages.addLabel)} error={error ?? undefined} className="v2-cfged-access__field">
            <Input
              mono
              size="sm"
              value={value}
              placeholder={EXAMPLE_PACKAGE}
              autoComplete="off"
              spellCheck={false}
              onChange={(e) => {
                setValue(e.target.value);
                setError(null);
              }}
              onKeyDown={onKeyDown}
            />
          </Field>
          <Button size="sm" onClick={add}>
            {intl.formatMessage(messages.add)}
          </Button>
        </div>
      )}
    </div>
  );
}
