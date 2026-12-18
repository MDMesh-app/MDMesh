// The configuration editor's Wi-Fi networks: whether the configuration manages them, and the list it keeps on devices.
import { defineMessages, useIntl } from 'react-intl';
import {
  Button,
  ChangedChip,
  Checkbox,
  EmptyState,
  FieldRow,
  IconButton,
  IconClose,
  IconPlus,
  Input,
  Segmented,
  Select,
  Table,
  type Column,
} from '../../ui';
import { SecretInput } from './controls';

export interface WifiNetwork {
  ssid: string;
  security: string;
  password?: string | null;
  hidden?: boolean;
}

const SECURITY = ['wpa2', 'wpa3', 'open'] as const;

const msg = defineMessages({
  label: { id: 'configEditor.wifiNetworks.label', defaultMessage: 'Wi-Fi networks' },
  help: {
    id: 'configEditor.wifiNetworks.help',
    defaultMessage: 'Networks the agent keeps on the device. Not managed leaves its Wi-Fi alone.',
  },
  notManaged: { id: 'configEditor.wifiNetworks.notManaged', defaultMessage: 'Not managed' },
  managed: { id: 'configEditor.wifiNetworks.managed', defaultMessage: 'Managed' },
  name: { id: 'configEditor.wifiNetworks.name', defaultMessage: 'Name (SSID)' },
  table: { id: 'configEditor.wifiNetworks.table', defaultMessage: 'Wi-Fi networks' },
  hiddenHeader: { id: 'configEditor.wifiNetworks.hiddenHeader', defaultMessage: 'Hidden' },
  security: { id: 'configEditor.wifiNetworks.security', defaultMessage: 'Security' },
  password: { id: 'configEditor.wifiNetworks.password', defaultMessage: 'Password' },
  hidden: { id: 'configEditor.wifiNetworks.hidden', defaultMessage: 'Hidden network' },
  add: { id: 'configEditor.wifiNetworks.add', defaultMessage: 'Add network' },
  remove: { id: 'configEditor.wifiNetworks.remove', defaultMessage: 'Remove network' },
  wpa2: { id: 'configEditor.wifiNetworks.wpa2', defaultMessage: 'WPA / WPA2' },
  wpa3: { id: 'configEditor.wifiNetworks.wpa3', defaultMessage: 'WPA3' },
  open: { id: 'configEditor.wifiNetworks.open', defaultMessage: 'Open' },
  emptyTitle: { id: 'configEditor.wifiNetworks.emptyTitle', defaultMessage: 'No networks yet' },
  empty: {
    id: 'configEditor.wifiNetworks.empty',
    defaultMessage: 'Saving removes the networks the agent added.',
  },
});

/** Order-free, and blind to the list while it isn't managed: the change count never counts what isn't sent. */
export function wifiNetworksSignature(managed: unknown, networks: unknown): string {
  if (managed !== true) return 'off';
  const list = Array.isArray(networks) ? (networks as WifiNetwork[]) : [];
  return JSON.stringify(list.map((n) => [n.ssid, n.security, n.password ?? '', n.hidden === true]).sort());
}

export function WifiNetworks({
  id,
  managed,
  networks,
  changed,
  disabled,
  onChange,
}: {
  id: string;
  managed: boolean;
  networks: WifiNetwork[];
  changed: boolean;
  disabled?: boolean;
  onChange: (managed: boolean, networks: WifiNetwork[]) => void;
}) {
  const intl = useIntl();
  const update = (i: number, patch: Partial<WifiNetwork>) =>
    onChange(true, networks.map((n, j) => (j === i ? { ...n, ...patch } : n)));
  const columns: Column<WifiNetwork & { i: number }>[] = [
    {
      key: 'ssid',
      header: intl.formatMessage(msg.name),
      cell: (n) => (
        <Input
          size="sm"
          aria-label={intl.formatMessage(msg.name)}
          value={n.ssid}
          disabled={disabled}
          onChange={(e) => update(n.i, { ssid: e.target.value })}
        />
      ),
    },
    {
      key: 'security',
      header: intl.formatMessage(msg.security),
      shrink: true,
      cell: (n) => (
        <Select
          size="sm"
          aria-label={intl.formatMessage(msg.security)}
          value={n.security}
          disabled={disabled}
          onChange={(e) => update(n.i, { security: e.target.value })}
        >
          {SECURITY.map((sec) => (
            <option key={sec} value={sec}>
              {intl.formatMessage(msg[sec])}
            </option>
          ))}
        </Select>
      ),
    },
    {
      key: 'password',
      header: intl.formatMessage(msg.password),
      cell: (n) =>
        n.security === 'open' ? null : (
          <SecretInput
            label={intl.formatMessage(msg.password)}
            value={n.password}
            disabled={disabled}
            onChange={(v) => update(n.i, { password: v })}
          />
        ),
    },
    {
      key: 'hidden',
      header: intl.formatMessage(msg.hiddenHeader),
      shrink: true,
      cell: (n) => (
        <Checkbox
          aria-label={intl.formatMessage(msg.hidden)}
          checked={n.hidden === true}
          disabled={disabled}
          onChange={(e) => update(n.i, { hidden: e.target.checked })}
        />
      ),
    },
    {
      key: 'rm',
      header: intl.formatMessage(msg.remove),
      headerHidden: true,
      shrink: true,
      cell: (n) =>
        disabled ? null : (
          <div className="v2-rowactions">
            <IconButton size="xs" label={intl.formatMessage(msg.remove)} onClick={() => onChange(true, networks.filter((_, j) => j !== n.i))}>
              <IconClose />
            </IconButton>
          </div>
        ),
    },
  ];
  return (
    <FieldRow
      id={id}
      label={intl.formatMessage(msg.label)}
      help={intl.formatMessage(msg.help)}
      adornment={changed && !disabled ? <ChangedChip /> : undefined}
      below={
        managed ? (
          <div className="v2-cfged-wifinets">
            <Table<WifiNetwork & { i: number }>
              aria-label={intl.formatMessage(msg.table)}
              columns={columns}
              rows={networks.map((n, i) => ({ ...n, i }))}
              rowKey={(n) => n.i}
              edge={0}
              rowPad={10}
              empty={
                <EmptyState bare title={intl.formatMessage(msg.emptyTitle)}>
                  {intl.formatMessage(msg.empty)}
                </EmptyState>
              }
            />
            {disabled ? null : (
              <Button
                size="sm"
                icon={<IconPlus />}
                onClick={() => onChange(true, [...networks, { ssid: '', security: 'wpa2', password: '', hidden: false }])}
              >
                {intl.formatMessage(msg.add)}
              </Button>
            )}
          </div>
        ) : undefined
      }
    >
      {({ labelId, helpId }) => (
        <Segmented<boolean>
          aria-labelledby={labelId}
          aria-describedby={helpId}
          options={[
            { value: false, label: intl.formatMessage(msg.notManaged) },
            { value: true, label: intl.formatMessage(msg.managed) },
          ]}
          value={managed}
          disabled={disabled}
          onChange={(v) => onChange(v, networks)}
        />
      )}
    </FieldRow>
  );
}
