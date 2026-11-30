import { defineMessage, defineMessages, FormattedMessage, useIntl } from 'react-intl';
import {
  MAX_WIFI_NETWORKS,
  WIFI_NETWORKS_AGENT,
  wifiNetworkProblem,
  type ConfigWifiNetwork,
  type ConfigWifiProblem,
  type ConfigWifiSecurity,
} from '../../data/configWifiNetworks';
import { Button, ChangedChip, Checkbox, FieldRow, IconButton, IconPlus, IconTrash, Input, PasswordInput, Select } from '../../ui';
import { AgentTag } from './controls';

const messages = defineMessages({
  label: { id: 'config.wifiNetworks.label', defaultMessage: 'Wi-Fi networks' },
  help: {
    id: 'config.wifiNetworks.help',
    defaultMessage:
      'Saved on every device, which joins them when in range. Taken off this list, a network is removed from the devices; networks people saved themselves stay.',
  },
  empty: {
    id: 'config.wifiNetworks.empty',
    defaultMessage: 'None. Networks people saved on a device stay.',
  },
  add: { id: 'config.wifiNetworks.add', defaultMessage: 'Add network' },
  open: { id: 'config.wifiNetworks.security.open', defaultMessage: 'Open (no password)' },
  wpa: { id: 'config.wifiNetworks.security.wpa', defaultMessage: 'WPA/WPA2 Personal' },
  wpa3: { id: 'config.wifiNetworks.security.wpa3', defaultMessage: 'WPA3 Personal (Android 11 or later)' },
  hidden: { id: 'config.wifiNetworks.hidden', defaultMessage: 'Hidden' },
});

const ssidLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.ssid', defaultMessage: 'Network {n} name (SSID)' });
const securityLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.security', defaultMessage: 'Network {n} security' });
const passwordLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.password', defaultMessage: 'Network {n} password' });
const showLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.show', defaultMessage: 'Show network {n} password' });
const hiddenLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.hiddenLabel', defaultMessage: 'Network {n} is hidden' });
const removeLabel = defineMessage<{ n: number }>({ id: 'config.wifiNetworks.remove', defaultMessage: 'Remove network {n}' });

const problemMessages = defineMessages<ConfigWifiProblem>({
  ssid: { id: 'config.wifiNetworks.problem.ssid', defaultMessage: 'Enter a name of 1 to 32 bytes.' },
  duplicate: { id: 'config.wifiNetworks.problem.duplicate', defaultMessage: 'Another network has this name.' },
  openPassword: { id: 'config.wifiNetworks.problem.openPassword', defaultMessage: 'An open network takes no password.' },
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

const BLANK: ConfigWifiNetwork = { ssid: '', security: 'wpa', password: '', hidden: false };

/**
 * The configuration's Wi-Fi networks, edited in place: name, security, password (shown on request) and hidden. A
 * network's problem shows once it has a name, or for all of them once a save was refused ([showProblems]).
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
  const update = (i: number, patch: Partial<ConfigWifiNetwork>) =>
    onChange(networks.map((n, j) => (j === i ? { ...n, ...patch } : n)));

  return (
    <div className="v2-cfged-wifi">
      {networks.length === 0 ? (
        <p className="v2-cfged-wifi__empty">
          <FormattedMessage {...messages.empty} />
        </p>
      ) : (
        <ul className="v2-cfged-wifi__list">
          {networks.map((n, i) => {
            const v = { n: i + 1 };
            const problem = showProblems || n.ssid !== '' ? wifiNetworkProblem(networks, i) : null;
            return (
              <li key={i} className="v2-cfged-wifi__row">
                <Input
                  size="md"
                  aria-label={intl.formatMessage(ssidLabel, v)}
                  autoComplete="off"
                  spellCheck={false}
                  value={n.ssid}
                  disabled={disabled}
                  aria-invalid={problem === 'ssid' || problem === 'duplicate' ? true : undefined}
                  onChange={(e) => update(i, { ssid: e.target.value })}
                />
                <Select
                  size="md"
                  aria-label={intl.formatMessage(securityLabel, v)}
                  value={n.security}
                  disabled={disabled}
                  onChange={(e) => update(i, { security: e.target.value as ConfigWifiSecurity, password: '' })}
                >
                  <option value="wpa">{intl.formatMessage(messages.wpa)}</option>
                  <option value="wpa3">{intl.formatMessage(messages.wpa3)}</option>
                  <option value="open">{intl.formatMessage(messages.open)}</option>
                </Select>
                {n.security === 'open' ? (
                  <span />
                ) : (
                  <PasswordInput
                    size="md"
                    aria-label={intl.formatMessage(passwordLabel, v)}
                    toggleLabel={intl.formatMessage(showLabel, v)}
                    autoComplete="new-password"
                    value={n.password ?? ''}
                    disabled={disabled}
                    aria-invalid={problem?.endsWith('Password') ? true : undefined}
                    onChange={(e) => update(i, { password: e.target.value })}
                  />
                )}
                <Checkbox
                  label={intl.formatMessage(messages.hidden)}
                  aria-label={intl.formatMessage(hiddenLabel, v)}
                  checked={n.hidden}
                  disabled={disabled}
                  onChange={(e) => update(i, { hidden: e.target.checked })}
                />
                <IconButton
                  size="sm"
                  label={intl.formatMessage(removeLabel, v)}
                  disabled={disabled}
                  onClick={() => onChange(networks.filter((_, j) => j !== i))}
                >
                  <IconTrash />
                </IconButton>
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
          onClick={() => onChange([...networks, { ...BLANK }])}
        >
          <FormattedMessage {...messages.add} />
        </Button>
      )}
    </div>
  );
}

/** The Network section's row: [WifiNetworksEditor] with its label, help, agent version and changed mark. */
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
      className="v2-cfged-row--wide"
    >
      {() => <WifiNetworksEditor {...editor} />}
    </FieldRow>
  );
}
