import { useId } from 'react';
import { defineMessage, defineMessages, useIntl } from 'react-intl';
import type {
  SystemUpdateFreezePeriod,
  SystemUpdatePolicyConfig,
  SystemUpdatePolicyMode,
} from '../../api/configurations';
import {
  DEFAULT_UPDATE_WINDOW_END,
  DEFAULT_UPDATE_WINDOW_START,
  MAX_FREEZE_PERIODS,
  validateSystemUpdatePolicy,
} from '../../data/systemUpdatePolicy';
import {
  Button,
  ChangedChip,
  FieldRow,
  IconPlus,
  IconTrash,
  Input,
  Segmented,
  TimeWindowInput,
} from '../../ui';
import { AgentTag, FieldMore, PolicyGroup } from './controls';

type PolicySelection = 'unmanaged' | SystemUpdatePolicyMode;

const messages = defineMessages({
  sectionTitle: { id: 'configEditor.updates.title', defaultMessage: 'Updates' },
  sectionSubtitle: {
    id: 'configEditor.updates.subtitle',
    defaultMessage: 'Control when Android installs OS system updates and when updates are frozen.',
  },
  policyLabel: { id: 'configEditor.updates.policy.label', defaultMessage: 'OS update policy' },
  policyHelp: {
    id: 'configEditor.updates.policy.help',
    defaultMessage: 'Sets how Android handles over-the-air OS updates on Device Owner devices.',
  },
  policyMore: {
    id: 'configEditor.updates.policy.more',
    defaultMessage:
      'Automatic installs updates as soon as they arrive. Windowed installs during a daily maintenance window (overnight windows are supported). Postpone delays updates for up to 30 days. Not managed clears any update policy MDMesh previously set.',
  },
  optUnmanaged: { id: 'configEditor.updates.policy.unmanaged', defaultMessage: 'Not managed' },
  optAutomatic: { id: 'configEditor.updates.policy.automatic', defaultMessage: 'Automatic' },
  optWindowed: { id: 'configEditor.updates.policy.windowed', defaultMessage: 'Windowed' },
  optPostpone: { id: 'configEditor.updates.policy.postpone', defaultMessage: 'Postpone (30 days)' },
  windowLabel: { id: 'configEditor.updates.window.label', defaultMessage: 'Install window' },
  windowHelp: {
    id: 'configEditor.updates.window.help',
    defaultMessage: 'Daily local time window when Android may install pending OS updates.',
  },
  freezeLabel: { id: 'configEditor.updates.freeze.label', defaultMessage: 'Freeze periods' },
  freezeHelp: {
    id: 'configEditor.updates.freeze.help',
    defaultMessage:
      'Calendar dates (MM-DD) when OS updates are blocked. Requires Android 9 or later; up to 10 periods, each at most 90 days and at least 60 days apart.',
  },
  freezeStartLabel: { id: 'configEditor.updates.freeze.start', defaultMessage: 'Start' },
  freezeEndLabel: { id: 'configEditor.updates.freeze.end', defaultMessage: 'End' },
  freezePlaceholder: { id: 'configEditor.updates.freeze.placeholder', defaultMessage: 'MM-DD' },
  freezeAdd: { id: 'configEditor.updates.freeze.add', defaultMessage: 'Add freeze period' },
  freezeRemove: { id: 'configEditor.updates.freeze.remove', defaultMessage: 'Remove' },
  freezeEmpty: {
    id: 'configEditor.updates.freeze.empty',
    defaultMessage: 'No freeze periods configured.',
  },
  freezeInvalidError: {
    id: 'configEditor.updates.freeze.invalidError',
    defaultMessage: 'Enter valid start and end dates in MM-DD format (for example, 11-20 to 12-31).',
  },
  freezeTooLongError: {
    id: 'configEditor.updates.freeze.tooLongError',
    defaultMessage: 'Each freeze period can be at most 90 days long.',
  },
  freezeSeparationError: {
    id: 'configEditor.updates.freeze.separationError',
    defaultMessage: 'Freeze periods must be separated by at least 60 days, including across year end.',
  },
  freezeCountError: {
    id: 'configEditor.updates.freeze.countError',
    defaultMessage: 'You can add at most 10 freeze periods.',
  },
});

const freezeRemoveAria = defineMessage<{ index: number }>({
  id: 'configEditor.updates.freeze.removeAria',
  defaultMessage: 'Remove freeze period {index}',
});

const freezeStartAria = defineMessage<{ index: number }>({
  id: 'configEditor.updates.freeze.startAria',
  defaultMessage: 'Freeze period {index} start date (MM-DD)',
});

const freezeEndAria = defineMessage<{ index: number }>({
  id: 'configEditor.updates.freeze.endAria',
  defaultMessage: 'Freeze period {index} end date (MM-DD)',
});

export interface SystemUpdateSectionProps {
  value: SystemUpdatePolicyConfig | null;
  changed: boolean;
  readOnly: boolean;
  onChange: (next: SystemUpdatePolicyConfig | null) => void;
}

/** Configuration editor section for `policies.systemUpdate` (protocol 1.14 / agent 0.7.0+). */
export function SystemUpdateSection({ value, changed, readOnly, onChange }: SystemUpdateSectionProps) {
  const intl = useIntl();
  const ids = useId();
  const selection: PolicySelection = value?.policy ?? 'unmanaged';
  const validation = validateSystemUpdatePolicy(value);
  const periods: SystemUpdateFreezePeriod[] = value?.freezePeriods ?? [];

  function selectPolicy(next: PolicySelection) {
    if (readOnly) return;
    if (next === 'unmanaged') {
      onChange(null);
      return;
    }
    const base: SystemUpdatePolicyConfig = { policy: next };
    if (next === 'windowed') {
      base.windowStart = value?.windowStart ?? DEFAULT_UPDATE_WINDOW_START;
      base.windowEnd = value?.windowEnd ?? DEFAULT_UPDATE_WINDOW_END;
    }
    if (periods.length > 0) {
      base.freezePeriods = periods;
    }
    onChange(base);
  }

  function updateFreezePeriods(nextPeriods: SystemUpdateFreezePeriod[]) {
    if (readOnly || !value) return;
    if (nextPeriods.length === 0) {
      const { freezePeriods: _omit, ...rest } = value;
      onChange(rest);
      return;
    }
    onChange({ ...value, freezePeriods: nextPeriods });
  }

  function addFreezePeriod() {
    if (readOnly || !value || periods.length >= MAX_FREEZE_PERIODS) return;
    updateFreezePeriods([...periods, { start: '', end: '' }]);
  }

  function editFreezePeriod(index: number, field: 'start' | 'end', raw: string) {
    if (readOnly || !value) return;
    const next = periods.map((p, i) => (i === index ? { ...p, [field]: raw } : p));
    updateFreezePeriods(next);
  }

  function removeFreezePeriod(index: number) {
    if (readOnly || !value) return;
    updateFreezePeriods(periods.filter((_, i) => i !== index));
  }

  const policyLabel = intl.formatMessage(messages.policyLabel);

  return (
    <section id="updates" aria-labelledby={`${ids}-h`} className="v2-cfged-section">
      <div className="v2-cfged-sec-head">
        <div className="v2-cfged-sec-head__text">
          <h2 id={`${ids}-h`} className="v2-cfged-sec-head__title">
            {intl.formatMessage(messages.sectionTitle)}
          </h2>
          <p className="v2-cfged-sec-head__sub">{intl.formatMessage(messages.sectionSubtitle)}</p>
        </div>
      </div>

      <PolicyGroup>
        <FieldRow
        id={`${ids}-policy`}
        label={policyLabel}
        help={intl.formatMessage(messages.policyHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={policyLabel} more={intl.formatMessage(messages.policyMore)} />
            <AgentTag version="0.7.0" />
            {changed && !readOnly ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <Segmented<PolicySelection>
            aria-labelledby={labelId}
            aria-describedby={helpId}
            value={selection}
            disabled={readOnly}
            onChange={selectPolicy}
            options={[
              { value: 'unmanaged', label: intl.formatMessage(messages.optUnmanaged) },
              { value: 'automatic', label: intl.formatMessage(messages.optAutomatic) },
              { value: 'windowed', label: intl.formatMessage(messages.optWindowed) },
              { value: 'postpone', label: intl.formatMessage(messages.optPostpone) },
            ]}
          />
        )}
      </FieldRow>

      {value?.policy === 'windowed' ? (
        <FieldRow
          id={`${ids}-window`}
          label={intl.formatMessage(messages.windowLabel)}
          help={intl.formatMessage(messages.windowHelp)}
          className="v2-cfged-row--under"
        >
          {({ labelId, helpId }) => (
            <TimeWindowInput
              id={`${ids}-timewindow`}
              aria-labelledby={labelId}
              aria-describedby={helpId}
              showDays={false}
              disabled={readOnly}
              value={{
                startMinute: value.windowStart ?? DEFAULT_UPDATE_WINDOW_START,
                endMinute: value.windowEnd ?? DEFAULT_UPDATE_WINDOW_END,
              }}
              onChange={(w) =>
                onChange({
                  ...value,
                  windowStart: w.startMinute,
                  windowEnd: w.endMinute,
                })
              }
            />
          )}
        </FieldRow>
      ) : null}

      {value != null ? (
        <FieldRow
          id={`${ids}-freeze`}
          label={intl.formatMessage(messages.freezeLabel)}
          help={intl.formatMessage(messages.freezeHelp)}
          className="v2-cfged-row--under"
        >
          {() => (
            <div className="v2-cfged-freeze">
              {periods.length === 0 ? (
                <p className="v2-cfged-freeze__empty">{intl.formatMessage(messages.freezeEmpty)}</p>
              ) : (
                <div className="v2-cfged-freeze__list">
                  {periods.map((period, index) => {
                    const problem = validation.periodProblems[index];
                    const rowErrorId = `${ids}-fp-err-${index}`;
                    return (
                      <div key={index} className="v2-cfged-freeze__item">
                        <div className="v2-cfged-freeze__row">
                          <label className="v2-cfged-freeze__field">
                            <span className="v2-cfged-freeze__lbl">
                              {intl.formatMessage(messages.freezeStartLabel)}
                            </span>
                            <Input
                              size="sm"
                              value={period.start}
                              placeholder={intl.formatMessage(messages.freezePlaceholder)}
                              aria-label={intl.formatMessage(freezeStartAria, { index: index + 1 })}
                              aria-invalid={problem != null || undefined}
                              aria-describedby={problem != null ? rowErrorId : undefined}
                              tone={problem != null ? 'invalid' : undefined}
                              disabled={readOnly}
                              maxLength={5}
                              onChange={(e) => editFreezePeriod(index, 'start', e.target.value)}
                              className="v2-cfged-freeze__input"
                            />
                          </label>
                          <span className="v2-cfged-freeze__sep" aria-hidden="true">
                            –
                          </span>
                          <label className="v2-cfged-freeze__field">
                            <span className="v2-cfged-freeze__lbl">
                              {intl.formatMessage(messages.freezeEndLabel)}
                            </span>
                            <Input
                              size="sm"
                              value={period.end}
                              placeholder={intl.formatMessage(messages.freezePlaceholder)}
                              aria-label={intl.formatMessage(freezeEndAria, { index: index + 1 })}
                              aria-invalid={problem != null || undefined}
                              aria-describedby={problem != null ? rowErrorId : undefined}
                              tone={problem != null ? 'invalid' : undefined}
                              disabled={readOnly}
                              maxLength={5}
                              onChange={(e) => editFreezePeriod(index, 'end', e.target.value)}
                              className="v2-cfged-freeze__input"
                            />
                          </label>
                          {readOnly ? null : (
                            <Button
                              size="sm"
                              icon={<IconTrash />}
                              aria-label={intl.formatMessage(freezeRemoveAria, { index: index + 1 })}
                              onClick={() => removeFreezePeriod(index)}
                            >
                              {intl.formatMessage(messages.freezeRemove)}
                            </Button>
                          )}
                        </div>
                        {problem != null ? (
                          <p id={rowErrorId} role="alert" className="v2-cfged-freeze__error">
                            {intl.formatMessage(
                              problem === 'tooLong' ? messages.freezeTooLongError : messages.freezeInvalidError,
                            )}
                          </p>
                        ) : null}
                      </div>
                    );
                  })}
                </div>
              )}

              {validation.freezeCountExceeded ? (
                <p role="alert" className="v2-cfged-freeze__error">
                  {intl.formatMessage(messages.freezeCountError)}
                </p>
              ) : null}

              {validation.separationProblem ? (
                <p role="alert" className="v2-cfged-freeze__error">
                  {intl.formatMessage(messages.freezeSeparationError)}
                </p>
              ) : null}

              {readOnly ? null : (
                <div className="v2-cfged-freeze__actions">
                  <Button
                    size="sm"
                    icon={<IconPlus />}
                    disabled={periods.length >= MAX_FREEZE_PERIODS}
                    onClick={addFreezePeriod}
                  >
                    {intl.formatMessage(messages.freezeAdd)}
                  </Button>
                </div>
              )}
            </div>
          )}
        </FieldRow>
      ) : null}
      </PolicyGroup>
    </section>
  );
}
