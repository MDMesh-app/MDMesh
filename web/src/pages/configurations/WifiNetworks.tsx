import { useId, useState } from 'react';
import { defineMessage, defineMessages, FormattedMessage, useIntl } from 'react-intl';
import {
  MAX_WIFI_NETWORKS,
  WIFI_NETWORKS_AGENT,
  wifiNetworkProblem,
  type ConfigWifiNetwork,
  type ConfigWifiProblem,
  type ConfigWifiSecurity,
} from '../../data/configWifiNetworks';
import {
  Badge,
  Button,
  ChangedChip,
  Checkbox,
  Field,
  FieldRow,
  IconButton,
  IconPlus,
  IconTrash,
  Input,
  Modal,
  PasswordInput,
  Select,
} from '../../ui';
import { AgentTag } from './controls';
import './modals.css';

const messages = defineMessages({
  label: { id: 'config.wifiNetworks.label', defaultMessage: 'Wi-Fi networks' },
  help: {
    id: 'config.wifiNetworks.help',
    defaultMessage:
      'Saved on every device, which joins them when in range. Taken off this list, a network is removed from the devices; networks people saved themselves stay, unless this list had one with the same name and security.',
  },
  empty: { id: 'config.wifiNetworks.empty', defaultMessage: 'None. Networks people saved on a device stay.' },
  add: { id: 'config.wifiNetworks.add', defaultMessage: 'Add network' },
  edit: { id: 'config.wifiNetworks.edit', defaultMessage: 'Edit' },
  view: { id: 'config.wifiNetworks.view', defaultMessage: 'View' },
  hiddenBadge: { id: 'config.wifiNetworks.hiddenBadge', defaultMessage: 'Hidden' },
  noName: { id: 'config.wifiNetworks.noName', defaultMessage: '(no name)' },
  addTitle: { id: 'config.wifiNetworks.addTitle', defaultMessage: 'Add a Wi-Fi network' },
  editTitle: { id: 'config.wifiNetworks.editTitle', defaultMessage: 'Edit the Wi-Fi network' },
  viewTitle: { id: 'config.wifiNetworks.viewTitle', defaultMessage: 'Wi-Fi network' },
  description: {
    id: 'config.wifiNetworks.description',
    defaultMessage: 'The configuration’s devices save the network once you save the configuration.',
  },
  ssid: { id: 'config.wifiNetworks.ssid', defaultMessage: 'Network name (SSID)' },
  security: { id: 'config.wifiNetworks.security', defaultMessage: 'Security' },
  password: { id: 'config.wifiNetworks.password', defaultMessage: 'Password' },
  passwordHelp: {
    id: 'config.wifiNetworks.passwordHelp',
    defaultMessage: 'Kept with the configuration, so it can be shown here again.',
  },
  open: { id: 'config.wifiNetworks.security.open', defaultMessage: 'Open (no password)' },
  wpa: { id: 'config.wifiNetworks.security.wpa', defaultMessage: 'WPA/WPA2 Personal' },
  wpa3: { id: 'config.wifiNetworks.security.wpa3', defaultMessage: 'WPA3 Personal (Android 11 or later)' },
  wep: { id: 'config.wifiNetworks.security.wep', defaultMessage: 'WEP (not secure)' },
  hidden: { id: 'config.wifiNetworks.hidden', defaultMessage: 'Hidden network (doesn’t broadcast its name)' },
  cancel: { id: 'config.wifiNetworks.cancel', defaultMessage: 'Cancel' },
  close: { id: 'config.wifiNetworks.close', defaultMessage: 'Close' },
  done: { id: 'config.wifiNetworks.done', defaultMessage: 'Done' },
});

const editLabel = defineMessage<{ name: string }>({ id: 'config.wifiNetworks.editNamed', defaultMessage: 'Edit {name}' });
const viewLabel = defineMessage<{ name: string }>({ id: 'config.wifiNetworks.viewNamed', defaultMessage: 'View {name}' });
const removeLabel = defineMessage<{ name: string }>({ id: 'config.wifiNetworks.removeNamed', defaultMessage: 'Remove {name}' });

const problemMessages = defineMessages<ConfigWifiProblem>({
  ssid: { id: 'config.wifiNetworks.problem.ssid', defaultMessage: 'Enter a name of 1 to 32 bytes.' },
  duplicate: { id: 'config.wifiNetworks.problem.duplicate', defaultMessage: 'Another network has this name.' },
  openPassword: { id: 'config.wifiNetworks.problem.openPassword', defaultMessage: 'An open network takes no password.' },
  wepKey: { id: 'config.wifiNetworks.problem.wepKey', defaultMessage: 'Enter 5 or 13 characters, or 10 or 26 hex digits.' },
  wpaPassword: {
    id: 'config.wifiNetworks.problem.wpaPassword',
    defaultMessage: 'Enter a password of 8 to 63 characters (letters, digits and symbols, no accents), or 64 hex digits.',
  },
  wpa3Password: {
    id: 'config.wifiNetworks.problem.wpa3Password',
    defaultMessage: 'Enter a password of 8 to 63 characters (letters, digits and symbols, no accents).',
  },
});

/** The save bar's toast when a network would be refused. */
export const wifiSaveProblem = defineMessages({
  title: { id: 'config.wifiNetworks.saveProblem.title', defaultMessage: 'Check the Wi-Fi networks' },
  text: { id: 'config.wifiNetworks.saveProblem.text', defaultMessage: 'A network in the Network section needs a valid name or password.' },
});

/** A network's security on its line in the list. */
const SHORT = defineMessages<ConfigWifiSecurity>({
  open: { id: 'config.wifiNetworks.short.open', defaultMessage: 'Open' },
  wep: { id: 'config.wifiNetworks.short.wep', defaultMessage: 'WEP' },
  wpa: { id: 'config.wifiNetworks.short.wpa', defaultMessage: 'WPA/WPA2' },
  wpa3: { id: 'config.wifiNetworks.short.wpa3', defaultMessage: 'WPA3' },
});

const BLANK: ConfigWifiNetwork = { ssid: '', security: 'wpa', password: '', hidden: false };

/** The network the dialog shows: a new one (index null), or the one at `index`. */
type Editing = { index: number | null } | null;

/**
 * The configuration's Wi-Fi networks: one line each (name, security, Hidden), with Edit and Remove. Add network and
 * Edit open [NetworkDialog]. Remove takes the network off at once; like any edit here, it waits for the save. A
 * network's problem shows under its line once a save was refused ([showProblems]).
 */
export function WifiNetworksEditor({
  networks,
  onChange,
  disabled,
  showProblems,
}: {
  networks: ConfigWifiNetwork[];
  onChange: (next: ConfigWifiNetwork[]) => void;
  disabled?: boolean;
  showProblems?: boolean;
}) {
  const intl = useIntl();
  const [editing, setEditing] = useState<Editing>(null);

  return (
    <div className="v2-cfged-wifi">
      {networks.length === 0 ? (
        <p className="v2-cfged-wifi__empty">
          <FormattedMessage {...messages.empty} />
        </p>
      ) : (
        <ul className="v2-cfged-wifi__list">
          {networks.map((n, i) => {
            const problem = showProblems ? wifiNetworkProblem(networks, i) : null;
            const name = n.ssid || intl.formatMessage(messages.noName);
            return (
              <li key={i} className="v2-cfged-wifi__row">
                <span className="v2-cfged-wifi__text">
                  <span className="v2-cfged-wifi__name">{name}</span>
                  <span className="v2-cfged-wifi__meta">
                    <FormattedMessage {...SHORT[n.security]} />
                    {n.hidden ? (
                      <Badge tone="outline" size="xs">
                        <FormattedMessage {...messages.hiddenBadge} />
                      </Badge>
                    ) : null}
                  </span>
                </span>
                <span className="v2-cfged-wifi__actions">
                  <Button
                    size="sm"
                    variant="ghost"
                    aria-label={intl.formatMessage(disabled ? viewLabel : editLabel, { name })}
                    onClick={() => setEditing({ index: i })}
                  >
                    <FormattedMessage {...(disabled ? messages.view : messages.edit)} />
                  </Button>
                  {disabled ? null : (
                    <IconButton
                      size="sm"
                      label={intl.formatMessage(removeLabel, { name })}
                      onClick={() => onChange(networks.filter((_, j) => j !== i))}
                    >
                      <IconTrash />
                    </IconButton>
                  )}
                </span>
                {problem ? (
                  <p className="v2-cfged-wifi__problem" role="alert">
                    <FormattedMessage {...problemMessages[problem]} />
                  </p>
                ) : null}
              </li>
            );
          })}
        </ul>
      )}
      {disabled ? null : (
        <Button
          size="sm"
          icon={<IconPlus />}
          disabled={networks.length >= MAX_WIFI_NETWORKS}
          onClick={() => setEditing({ index: null })}
        >
          <FormattedMessage {...messages.add} />
        </Button>
      )}
      {editing ? (
        <NetworkDialog
          initial={editing.index == null ? BLANK : networks[editing.index]}
          others={networks.filter((_, j) => j !== editing.index)}
          isNew={editing.index == null}
          readOnly={disabled}
          onCancel={() => setEditing(null)}
          onDone={(n) => {
            onChange(editing.index == null ? [...networks, n] : networks.map((o, j) => (j === editing.index ? n : o)));
            setEditing(null);
          }}
        />
      ) : null}
    </div>
  );
}

/**
 * Add or edit one network: name, security, password (shown on request) and hidden. Checked as the server and the agent
 * check it, against [others] for a name used twice. A field's reason shows once it was changed (at once for a stored
 * network), and the save button stays off while there is one. Read only, it shows the network, its password on request.
 */
function NetworkDialog({
  initial,
  others,
  isNew,
  readOnly,
  onCancel,
  onDone,
}: {
  initial: ConfigWifiNetwork;
  others: ConfigWifiNetwork[];
  isNew: boolean;
  readOnly?: boolean;
  onCancel: () => void;
  onDone: (n: ConfigWifiNetwork) => void;
}) {
  const intl = useIntl();
  const formId = useId();
  const [n, setN] = useState<ConfigWifiNetwork>({ ...initial, password: initial.password ?? '' });
  const [touched, setTouched] = useState({ ssid: !isNew, password: !isNew });
  const problem = readOnly ? null : wifiNetworkProblem([...others, n], others.length);
  const ssidProblem = problem === 'ssid' || problem === 'duplicate';
  const error = (field: 'ssid' | 'password') =>
    problem && touched[field] && ssidProblem === (field === 'ssid') ? intl.formatMessage(problemMessages[problem]) : undefined;
  const change = (patch: Partial<ConfigWifiNetwork>, field?: 'ssid' | 'password') => {
    setN({ ...n, ...patch });
    if (field) setTouched({ ...touched, [field]: true });
  };
  const title = readOnly ? messages.viewTitle : isNew ? messages.addTitle : messages.editTitle;

  return (
    <Modal
      open
      size="sm"
      title={intl.formatMessage(title)}
      description={readOnly ? undefined : intl.formatMessage(messages.description)}
      onClose={onCancel}
      dismissOnBackdrop={false}
      footer={
        readOnly ? (
          <Button size="lg" onClick={onCancel}>
            <FormattedMessage {...messages.close} />
          </Button>
        ) : (
          <>
            <Button size="lg" onClick={onCancel}>
              <FormattedMessage {...messages.cancel} />
            </Button>
            <Button size="lg" variant="primary" type="submit" form={formId} disabled={problem != null}>
              <FormattedMessage {...(isNew ? messages.add : messages.done)} />
            </Button>
          </>
        )
      }
    >
      <form
        id={formId}
        className="v2-configs-modalform"
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          if (!readOnly && !problem) onDone({ ...n, password: n.security === 'open' ? '' : n.password });
        }}
      >
        <Field label={intl.formatMessage(messages.ssid)} error={error('ssid')}>
          <Input
            autoComplete="off"
            spellCheck={false}
            value={n.ssid}
            readOnly={readOnly}
            onChange={(e) => change({ ssid: e.target.value }, 'ssid')}
          />
        </Field>
        <Field label={intl.formatMessage(messages.security)}>
          <Select
            value={n.security}
            disabled={readOnly}
            onChange={(e) => change({ security: e.target.value as ConfigWifiSecurity, password: '' })}
          >
            <option value="wpa">{intl.formatMessage(messages.wpa)}</option>
            <option value="wpa3">{intl.formatMessage(messages.wpa3)}</option>
            <option value="wep">{intl.formatMessage(messages.wep)}</option>
            <option value="open">{intl.formatMessage(messages.open)}</option>
          </Select>
        </Field>
        {n.security !== 'open' ? (
          <Field label={intl.formatMessage(messages.password)} help={intl.formatMessage(messages.passwordHelp)} error={error('password')}>
            <PasswordInput
              size="md"
              autoComplete="new-password"
              value={n.password ?? ''}
              readOnly={readOnly}
              onChange={(e) => change({ password: e.target.value }, 'password')}
            />
          </Field>
        ) : null}
        <Checkbox
          label={intl.formatMessage(messages.hidden)}
          checked={n.hidden}
          disabled={readOnly}
          onChange={(e) => change({ hidden: e.target.checked })}
        />
      </form>
    </Modal>
  );
}

/** The Network section's row: [WifiNetworksEditor] under its label, help, agent version and changed mark. */
export function WifiNetworksRow({
  id,
  changed,
  ...editor
}: Parameters<typeof WifiNetworksEditor>[0] & { id: string; changed: boolean }) {
  const intl = useIntl();
  return (
    <FieldRow
      id={id}
      label={intl.formatMessage(messages.label)}
      help={intl.formatMessage(messages.help)}
      adornment={
        <>
          <AgentTag version={WIFI_NETWORKS_AGENT} />
          {changed ? <ChangedChip /> : null}
        </>
      }
      className="v2-cfged-row--block"
    >
      {() => <WifiNetworksEditor {...editor} />}
    </FieldRow>
  );
}
