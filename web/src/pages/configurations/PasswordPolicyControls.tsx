import { useEffect, useId, useState } from 'react';
import { defineMessage, defineMessages, useIntl } from 'react-intl';
import {
  validatePasswordPolicyInput,
  type PasswordComplexity,
  type PasswordPolicyConfig,
} from '../../data/passwordPolicy';
import {
  Callout,
  ChangedChip,
  FieldRow,
  IconWarning,
  Input,
  Segmented,
} from '../../ui';
import { ConfigBandHeader } from './ConfigBandHeader';
import { AgentTag, FieldMore, MinApiTag } from './controls';

type ComplexitySelection = 'unmanaged' | PasswordComplexity;

const messages = defineMessages({
  groupHeading: { id: 'configEditor.passwordPolicy.group', defaultMessage: 'Passcode and auto-lock' },
  complexityLabel: { id: 'configEditor.passwordPolicy.complexity.label', defaultMessage: 'Passcode complexity' },
  complexityHelp: {
    id: 'configEditor.passwordPolicy.complexity.help',
    defaultMessage: 'Minimum screen-lock complexity required on Device Owner devices.',
  },
  complexityMore: {
    id: 'configEditor.passwordPolicy.complexity.more',
    defaultMessage:
      'Low allows a pattern or 4-digit PIN. Medium requires a non-repeating 4-digit PIN or 4-character password. High requires an 8-digit PIN or 6-character password. Not managed clears any complexity rule MDMesh set.',
  },
  optUnmanaged: { id: 'configEditor.passwordPolicy.complexity.unmanaged', defaultMessage: 'Not managed' },
  optNone: { id: 'configEditor.passwordPolicy.complexity.none', defaultMessage: 'None' },
  optLow: { id: 'configEditor.passwordPolicy.complexity.low', defaultMessage: 'Low' },
  optMedium: { id: 'configEditor.passwordPolicy.complexity.medium', defaultMessage: 'Medium' },
  optHigh: { id: 'configEditor.passwordPolicy.complexity.high', defaultMessage: 'High' },
  keyguardConflict: {
    id: 'configEditor.passwordPolicy.conflictWithKeyguard',
    defaultMessage:
      'Passcode complexity cannot be required while Device lock screen is blocked. Set Device lock screen to Allow or Not managed, or set Passcode complexity to None or Not managed.',
  },
  timeoutLabel: { id: 'configEditor.passwordPolicy.maxTimeToLock.label', defaultMessage: 'Auto-lock timeout (seconds)' },
  timeoutHelp: {
    id: 'configEditor.passwordPolicy.maxTimeToLock.help',
    defaultMessage: 'Maximum idle time before the screen locks (15 to 86,400 seconds). Leave blank or 0 for no limit.',
  },
  timeoutMore: {
    id: 'configEditor.passwordPolicy.maxTimeToLock.more',
    defaultMessage:
      'Applies on Android 7 or later (devices on Android 7–11 still apply the timeout and report Not supported when Passcode complexity is also set). Leaving this blank or entering 0 removes any auto-lock limit MDMesh previously set.',
  },
  timeoutPlaceholder: { id: 'configEditor.passwordPolicy.maxTimeToLock.placeholder', defaultMessage: 'No limit' },
  timeoutError: {
    id: 'configEditor.passwordPolicy.maxTimeToLock.error',
    defaultMessage: 'Enter 0 (no limit) or a whole number between 15 and 86,400 seconds.',
  },
});
const enforcedCountMsg = defineMessage<{ count: number }>({
  id: 'configEditor.passwordPolicy.enforcedCount',
  defaultMessage: '{count} enforced',
});

export interface PasswordPolicyControlsProps {
  idPrefix?: string;
  bandId?: string;
  value: PasswordPolicyConfig | null;
  rawValue: unknown;
  changed: boolean;
  keyguardConflict: boolean;
  readOnly: boolean;
  resetKey: number;
  onChange: (next: PasswordPolicyConfig | null) => void;
}

function formatTimeout(n: number | undefined): string {
  if (n === undefined || Number.isNaN(n)) return '';
  return String(n);
}

/** Editor controls for `policies.passwordPolicy` inside the Security card (#153). */
export function PasswordPolicyControls({
  idPrefix,
  bandId,
  value,
  rawValue,
  changed,
  keyguardConflict,
  readOnly,
  resetKey,
  onChange,
}: PasswordPolicyControlsProps) {
  const intl = useIntl();
  const autoIds = useId();
  const ids = idPrefix ?? autoIds;
  const [timeoutText, setTimeoutText] = useState<string>(() => formatTimeout(value?.maxTimeToLockSec));

  useEffect(() => {
    setTimeoutText(formatTimeout(value?.maxTimeToLockSec));
  }, [resetKey]);

  const selection: ComplexitySelection = value?.complexity ?? 'unmanaged';
  const validation = validatePasswordPolicyInput(rawValue);
  const timeoutError = !readOnly && validation.maxTimeToLockError === true;
  const timeoutErrorId = `${ids}-timeout-error`;

  function emit(nextComplexity: ComplexitySelection, nextTimeout: number | undefined) {
    const out: PasswordPolicyConfig = {};
    if (nextComplexity !== 'unmanaged') out.complexity = nextComplexity;
    if (nextTimeout !== undefined) out.maxTimeToLockSec = nextTimeout;
    if (out.complexity === undefined && out.maxTimeToLockSec === undefined) {
      onChange(null);
    } else {
      onChange(out);
    }
  }

  function handleComplexityChange(next: ComplexitySelection) {
    if (readOnly) return;
    emit(next, value?.maxTimeToLockSec);
  }

  function handleTimeoutChange(raw: string) {
    if (readOnly) return;
    setTimeoutText(raw);
    const trimmed = raw.trim();
    if (trimmed === '') {
      emit(selection, undefined);
      return;
    }
    if (!/^-?\d+$/.test(trimmed)) {
      emit(selection, Number.NaN);
      return;
    }
    const parsed = Number(trimmed);
    emit(selection, parsed);
  }

  const complexityLabel = intl.formatMessage(messages.complexityLabel);
  const timeoutLabel = intl.formatMessage(messages.timeoutLabel);
  const activeCount =
    (selection !== 'unmanaged' ? 1 : 0) +
    (value?.maxTimeToLockSec !== undefined && !Number.isNaN(value.maxTimeToLockSec) ? 1 : 0);

  return (
    <>
      <ConfigBandHeader
        id={bandId}
        title={intl.formatMessage(messages.groupHeading)}
        meta={activeCount > 0 ? intl.formatMessage(enforcedCountMsg, { count: activeCount }) : undefined}
      />

      <FieldRow
        id={`${ids}-passwordPolicy-complexity`}
        label={complexityLabel}
        help={intl.formatMessage(messages.complexityHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={complexityLabel} more={intl.formatMessage(messages.complexityMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={31} />
            {changed && !readOnly ? <ChangedChip /> : null}
          </>
        }
        below={
          keyguardConflict ? (
            <Callout tone="alert" icon={<IconWarning size={16} />}>
              {intl.formatMessage(messages.keyguardConflict)}
            </Callout>
          ) : undefined
        }
      >
        {({ labelId, helpId }) => (
          <Segmented<ComplexitySelection>
            aria-labelledby={labelId}
            aria-describedby={helpId}
            value={selection}
            disabled={readOnly}
            onChange={handleComplexityChange}
            options={[
              { value: 'unmanaged', label: intl.formatMessage(messages.optUnmanaged) },
              { value: 'none', label: intl.formatMessage(messages.optNone) },
              { value: 'low', label: intl.formatMessage(messages.optLow) },
              { value: 'medium', label: intl.formatMessage(messages.optMedium) },
              { value: 'high', label: intl.formatMessage(messages.optHigh) },
            ]}
          />
        )}
      </FieldRow>

      <FieldRow
        id={`${ids}-passwordPolicy-maxTimeToLockSec`}
        label={timeoutLabel}
        help={intl.formatMessage(messages.timeoutHelp)}
        adornment={
          <>
            <FieldMore label={timeoutLabel} more={intl.formatMessage(messages.timeoutMore)} />
            <AgentTag version="0.7.0" />
          </>
        }
        below={
          timeoutError ? (
            <p id={timeoutErrorId} className="v2-cfged-freeze__error" role="alert">
              {intl.formatMessage(messages.timeoutError)}
            </p>
          ) : undefined
        }
      >
        {({ labelId, helpId }) => (
          <Input
            type="text"
            inputMode="numeric"
            aria-labelledby={labelId}
            aria-describedby={timeoutError ? `${helpId} ${timeoutErrorId}` : helpId}
            aria-invalid={timeoutError || undefined}
            tone={timeoutError ? 'invalid' : undefined}
            disabled={readOnly}
            value={timeoutText}
            placeholder={intl.formatMessage(messages.timeoutPlaceholder)}
            onChange={(e) => handleTimeoutChange(e.target.value)}
            className="v2-cfged-ctl v2-cfged-ctl--num"
          />
        )}
      </FieldRow>
    </>
  );
}
