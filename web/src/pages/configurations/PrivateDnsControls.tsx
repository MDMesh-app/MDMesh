import { useId } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import {
  validatePrivateDnsPolicy,
  type PrivateDnsMode,
  type PrivateDnsPolicyConfig,
} from '../../data/privateDnsPolicy';
import {
  ChangedChip,
  FieldRow,
  Input,
  Segmented,
  Toggle,
} from '../../ui';
import { ConfigBandHeader } from './ConfigBandHeader';
import { AgentTag, FieldMore, MinApiTag } from './controls';

type ModeSelection = 'unmanaged' | PrivateDnsMode;

const messages = defineMessages({
  groupHeading: { id: 'configEditor.privateDns.group', defaultMessage: 'Private DNS' },
  modeLabel: { id: 'configEditor.privateDns.mode.label', defaultMessage: 'Private DNS' },
  modeHelp: {
    id: 'configEditor.privateDns.mode.help',
    defaultMessage: 'Configures system-wide DNS-over-TLS on Device Owner devices.',
  },
  modeMore: {
    id: 'configEditor.privateDns.mode.more',
    defaultMessage:
      'Automatic uses DNS-over-TLS when the network supports it. Custom hostname enforces DNS-over-TLS to one resolver FQDN; if unreachable, the agent retries every 30 minutes. Not managed lifts any settings lock and resets to Automatic.',
  },
  optUnmanaged: { id: 'configEditor.privateDns.mode.unmanaged', defaultMessage: 'Not managed' },
  optOpportunistic: { id: 'configEditor.privateDns.mode.opportunistic', defaultMessage: 'Automatic' },
  optHostname: { id: 'configEditor.privateDns.mode.hostname', defaultMessage: 'Custom hostname' },
  hostLabel: { id: 'configEditor.privateDns.host.label', defaultMessage: 'DNS-over-TLS hostname' },
  hostHelp: {
    id: 'configEditor.privateDns.host.help',
    defaultMessage: 'Fully qualified domain name of the DNS-over-TLS resolver (no scheme, port, or IP address).',
  },
  hostPlaceholder: { id: 'configEditor.privateDns.host.placeholder', defaultMessage: 'dns.quad9.net' },
  hostRequiredError: {
    id: 'configEditor.privateDns.host.requiredError',
    defaultMessage: 'Enter a DNS-over-TLS hostname (for example, dns.quad9.net).',
  },
  hostInvalidError: {
    id: 'configEditor.privateDns.host.invalidError',
    defaultMessage: 'Enter a valid DNS hostname without a scheme, port, spaces, or IP address.',
  },
  lockLabel: { id: 'configEditor.privateDns.lock.label', defaultMessage: 'Lock Private DNS settings' },
  lockHelp: {
    id: 'configEditor.privateDns.lock.help',
    defaultMessage: 'Prevents users from changing or disabling Private DNS in Android Settings.',
  },
  activeBadge: {
    id: 'configEditor.privateDns.activeBadge',
    defaultMessage: 'Active',
  },
});

export interface PrivateDnsControlsProps {
  idPrefix?: string;
  bandId?: string;
  value: PrivateDnsPolicyConfig | null;
  rawValue: unknown;
  changed: boolean;
  readOnly: boolean;
  onChange: (next: PrivateDnsPolicyConfig | null) => void;
}

/** Editor controls for `policies.privateDns` inside the Network card (#191). */
export function PrivateDnsControls({
  idPrefix,
  bandId,
  value,
  rawValue,
  changed,
  readOnly,
  onChange,
}: PrivateDnsControlsProps) {
  const intl = useIntl();
  const autoIds = useId();
  const ids = idPrefix ?? autoIds;
  const selection: ModeSelection = value?.mode ?? 'unmanaged';
  const validation = validatePrivateDnsPolicy(rawValue);
  const hostError =
    !readOnly && value?.mode === 'hostname' && !validation.valid
      ? validation.errorKey === 'error.policies.privateDns.host.required'
        ? intl.formatMessage(messages.hostRequiredError)
        : intl.formatMessage(messages.hostInvalidError)
      : null;
  const hostErrorId = `${ids}-host-error`;

  function selectMode(next: ModeSelection) {
    if (readOnly) return;
    if (next === 'unmanaged') {
      onChange(null);
      return;
    }
    const base: PrivateDnsPolicyConfig = { mode: next };
    if (next === 'hostname') {
      base.host = value?.host ?? '';
    }
    if (value?.lock === true) {
      base.lock = true;
    }
    onChange(base);
  }

  function setHost(nextHost: string) {
    if (readOnly || !value || value.mode !== 'hostname') return;
    onChange({ ...value, host: nextHost });
  }

  function setLock(locked: boolean) {
    if (readOnly || !value) return;
    if (locked) {
      onChange({ ...value, lock: true });
    } else {
      const { lock: _omit, ...rest } = value;
      onChange(rest);
    }
  }

  const modeLabel = intl.formatMessage(messages.modeLabel);
  const isActive = validation.valid && validation.normalized != null;

  return (
    <>
      <ConfigBandHeader
        id={bandId}
        title={intl.formatMessage(messages.groupHeading)}
        meta={isActive ? intl.formatMessage(messages.activeBadge) : undefined}
        metaTone={isActive ? 'ok' : 'neutral'}
      />

      <FieldRow
        id={`${ids}-privateDns-mode`}
        label={modeLabel}
        help={intl.formatMessage(messages.modeHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={modeLabel} more={intl.formatMessage(messages.modeMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={29} />
            {changed && !readOnly ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <Segmented<ModeSelection>
            aria-labelledby={labelId}
            aria-describedby={helpId}
            value={selection}
            disabled={readOnly}
            onChange={selectMode}
            options={[
              { value: 'unmanaged', label: intl.formatMessage(messages.optUnmanaged) },
              { value: 'opportunistic', label: intl.formatMessage(messages.optOpportunistic) },
              { value: 'hostname', label: intl.formatMessage(messages.optHostname) },
            ]}
          />
        )}
      </FieldRow>

      {value?.mode === 'hostname' ? (
        <FieldRow
          id={`${ids}-privateDns-host`}
          label={intl.formatMessage(messages.hostLabel)}
          help={intl.formatMessage(messages.hostHelp)}
          below={
            hostError ? (
              <p id={hostErrorId} className="v2-cfged-freeze__error" role="alert">
                {hostError}
              </p>
            ) : undefined
          }
        >
          {({ labelId, helpId }) => (
            <Input
              type="text"
              aria-labelledby={labelId}
              aria-describedby={hostError ? `${helpId} ${hostErrorId}` : helpId}
              aria-invalid={hostError != null || undefined}
              tone={hostError != null ? 'invalid' : undefined}
              disabled={readOnly}
              value={value.host ?? ''}
              placeholder={intl.formatMessage(messages.hostPlaceholder)}
              spellCheck={false}
              autoCapitalize="none"
              autoCorrect="off"
              onChange={(e) => setHost(e.target.value)}
              className="v2-cfged-ctl v2-cfged-ctl--wide"
            />
          )}
        </FieldRow>
      ) : null}

      {value != null ? (
        <FieldRow
          id={`${ids}-privateDns-lock`}
          label={intl.formatMessage(messages.lockLabel)}
          help={intl.formatMessage(messages.lockHelp)}
        >
          {({ labelId, helpId }) => (
            <Toggle
              aria-labelledby={labelId}
              aria-describedby={helpId}
              checked={value.lock === true}
              disabled={readOnly}
              onChange={setLock}
            />
          )}
        </FieldRow>
      ) : null}
    </>
  );
}
