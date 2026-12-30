import { useId, useMemo, type ReactNode } from 'react';
import { defineMessage, defineMessages, useIntl } from 'react-intl';
import { DEFAULT_SEGMENTS } from '../../data/configFields';
import {
  MAX_BRIGHTNESS_PERCENT,
  MAX_SCREEN_TIMEOUT_SECONDS,
  MIN_BRIGHTNESS_PERCENT,
  MIN_SCREEN_TIMEOUT_SECONDS,
  supportedTimeZones,
  validateSystemSettingsPolicy,
  type SystemSettingsPolicyConfig,
} from '../../data/systemSettingsPolicy';
import { Button, ChangedChip, FieldRow, Input, TriState } from '../../ui';
import { ConfigBandHeader } from './ConfigBandHeader';
import { AgentTag, FieldMore, MinApiTag } from './controls';

const messages = defineMessages({
  dateTimeGroup: { id: 'configEditor.system.group.dateTime', defaultMessage: 'Date and time' },
  displayGroup: { id: 'configEditor.system.group.display', defaultMessage: 'Display' },
  autoTimeLabel: { id: 'configEditor.system.autoTime.label', defaultMessage: 'Automatic time' },
  autoTimeHelp: {
    id: 'configEditor.system.autoTime.help',
    defaultMessage: 'Keep the device clock synced from the network (NTP).',
  },
  autoTimeMore: {
    id: 'configEditor.system.autoTime.more',
    defaultMessage:
      'Uses Android automatic time on Android 11+ and the global automatic time setting on Android 7.0–10. Switching back to Not managed stops managing the setting without changing its current state.',
  },
  timeZoneLabel: { id: 'configEditor.system.timeZone.label', defaultMessage: 'Time zone' },
  timeZoneHelp: {
    id: 'configEditor.system.timeZone.help',
    defaultMessage: 'IANA time zone ID (for example, UTC or America/New_York). Requires Android 9 or later.',
  },
  timeZoneMore: {
    id: 'configEditor.system.timeZone.more',
    defaultMessage:
      'Sets the device time zone via DevicePolicyManager.setTimeZone on Android 9 (API 28) or later. Clearing this field stops managing the time zone without resetting the device.',
  },
  timeZonePlaceholder: {
    id: 'configEditor.system.timeZone.placeholder',
    defaultMessage: 'Not managed (e.g. UTC)',
  },
  timeZoneError: {
    id: 'configEditor.system.timeZone.error',
    defaultMessage: 'Enter a valid IANA time zone (for example, UTC or America/New_York).',
  },
  screenTimeoutLabel: { id: 'configEditor.system.screenTimeout.label', defaultMessage: 'Screen timeout' },
  screenTimeoutHelp: {
    id: 'configEditor.system.screenTimeout.help',
    defaultMessage: 'Seconds of inactivity before the screen turns off (15–3,600 s). Requires Android 9 or later.',
  },
  screenTimeoutMore: {
    id: 'configEditor.system.screenTimeout.more',
    defaultMessage:
      'Applies Settings.System.SCREEN_OFF_TIMEOUT on Android 9 (API 28) or later. Clearing this field stops managing the timeout without resetting the device.',
  },
  screenTimeoutPlaceholder: { id: 'configEditor.system.screenTimeout.placeholder', defaultMessage: 'Not managed' },
  screenTimeoutError: {
    id: 'configEditor.system.screenTimeout.error',
    defaultMessage: 'Enter a whole number between 15 and 3,600 seconds.',
  },
  keepScreenOnLabel: { id: 'configEditor.system.keepScreenOn.label', defaultMessage: 'Keep screen on while plugged in' },
  keepScreenOnHelp: {
    id: 'configEditor.system.keepScreenOn.help',
    defaultMessage: 'Keep the display awake on AC, USB, or wireless power.',
  },
  keepScreenOnMore: {
    id: 'configEditor.system.keepScreenOn.more',
    defaultMessage:
      'Sets STAY_ON_WHILE_PLUGGED_IN for AC, USB, and wireless chargers. Switching back to Not managed turns stay-awake off if this configuration enabled it.',
  },
  autoBrightnessLabel: { id: 'configEditor.system.autoBrightness.label', defaultMessage: 'Adaptive brightness' },
  autoBrightnessHelp: {
    id: 'configEditor.system.autoBrightness.help',
    defaultMessage: 'Let Android adjust screen brightness automatically. Requires Android 9 or later.',
  },
  autoBrightnessMore: {
    id: 'configEditor.system.autoBrightness.more',
    defaultMessage:
      'Sets Settings.System.SCREEN_BRIGHTNESS_MODE on Android 9 (API 28) or later. Turn Adaptive brightness Off when enforcing a fixed brightness level.',
  },
  brightnessLabel: { id: 'configEditor.system.brightness.label', defaultMessage: 'Screen brightness' },
  brightnessHelp: {
    id: 'configEditor.system.brightness.help',
    defaultMessage: 'Manual brightness level from 0% to 100%. Requires Android 9 or later.',
  },
  brightnessMore: {
    id: 'configEditor.system.brightness.more',
    defaultMessage:
      'Mapped cleanly to Android’s 0–255 screen brightness scale on Android 9 (API 28) or later. Clearing this field stops managing brightness without resetting the device.',
  },
  brightnessPlaceholder: { id: 'configEditor.system.brightness.placeholder', defaultMessage: 'Not managed' },
  brightnessSliderAria: { id: 'configEditor.system.brightness.sliderAria', defaultMessage: 'Screen brightness percentage' },
  brightnessError: {
    id: 'configEditor.system.brightness.error',
    defaultMessage: 'Enter a whole number between 0 and 100.',
  },
  brightnessAutoNote: {
    id: 'configEditor.system.brightness.autoNote',
    defaultMessage: 'Adaptive brightness is On, so Android may adjust this level automatically.',
  },
  clear: { id: 'configEditor.system.clear', defaultMessage: 'Clear' },
  secondsUnit: { id: 'configEditor.system.secondsUnit', defaultMessage: 's' },
  percentUnit: { id: 'configEditor.system.percentUnit', defaultMessage: '%' },
  preset30s: { id: 'configEditor.system.preset.30s', defaultMessage: '30s' },
  preset1m: { id: 'configEditor.system.preset.1m', defaultMessage: '1m' },
  preset5m: { id: 'configEditor.system.preset.5m', defaultMessage: '5m' },
  preset30m: { id: 'configEditor.system.preset.30m', defaultMessage: '30m' },
  optNotManaged: { id: 'configEditor.system.tri.notManaged', defaultMessage: 'Not managed' },
  optOn: { id: 'configEditor.system.tri.on', defaultMessage: 'On' },
  optOff: { id: 'configEditor.system.tri.off', defaultMessage: 'Off' },
});
const enforcedCountMsg = defineMessage<{ count: number }>({
  id: 'configEditor.system.enforcedCount',
  defaultMessage: '{count} enforced',
});

const TIMEOUT_PRESETS: ReadonlyArray<{ seconds: number; msg: keyof typeof messages }> = [
  { seconds: 30, msg: 'preset30s' },
  { seconds: 60, msg: 'preset1m' },
  { seconds: 300, msg: 'preset5m' },
  { seconds: 1800, msg: 'preset30m' },
];

export interface SystemSettingsControlsProps {
  value: SystemSettingsPolicyConfig | null;
  baseline: SystemSettingsPolicyConfig | null;
  readOnly: boolean;
  dateTimeRow: ReactNode;
  dateTimeBandId?: string;
  displayBandId?: string;
  dateTimeManaged?: boolean;
  onChange: (next: SystemSettingsPolicyConfig | null) => void;
}

/** Date/time and display policy controls stored in `configurations.policies.system` (agent 0.7.0+). */
export function SystemSettingsControls({
  value,
  baseline,
  readOnly,
  dateTimeRow,
  dateTimeBandId,
  displayBandId,
  dateTimeManaged = false,
  onChange,
}: SystemSettingsControlsProps) {
  const intl = useIntl();
  const ids = useId();
  const zones = useMemo(() => supportedTimeZones(), []);
  const validation = useMemo(() => validateSystemSettingsPolicy(value), [value]);

  const triSegments = useMemo(
    () =>
      DEFAULT_SEGMENTS.map((s) => ({
        value: s.value,
        label:
          s.value === null
            ? intl.formatMessage(messages.optNotManaged)
            : s.value
              ? intl.formatMessage(messages.optOn)
              : intl.formatMessage(messages.optOff),
      })),
    [intl],
  );

  function update<K extends keyof SystemSettingsPolicyConfig>(
    key: K,
    nextValue: SystemSettingsPolicyConfig[K] | undefined,
  ) {
    if (readOnly) return;
    const next: SystemSettingsPolicyConfig = { ...(value ?? {}) };
    if (nextValue === undefined) {
      delete next[key];
    } else {
      next[key] = nextValue;
    }
    onChange(Object.keys(next).length > 0 ? next : null);
  }

  function isChanged<K extends keyof SystemSettingsPolicyConfig>(key: K): boolean {
    if (readOnly) return false;
    return (value?.[key] ?? null) !== (baseline?.[key] ?? null);
  }

  const autoTimeLabel = intl.formatMessage(messages.autoTimeLabel);
  const timeZoneLabel = intl.formatMessage(messages.timeZoneLabel);
  const screenTimeoutLabel = intl.formatMessage(messages.screenTimeoutLabel);
  const keepScreenOnLabel = intl.formatMessage(messages.keepScreenOnLabel);
  const autoBrightnessLabel = intl.formatMessage(messages.autoBrightnessLabel);
  const brightnessLabel = intl.formatMessage(messages.brightnessLabel);

  const tzListId = `${ids}-tz-list`;
  const tzErrId = `${ids}-tz-err`;
  const timeoutErrId = `${ids}-timeout-err`;
  const brightnessErrId = `${ids}-brightness-err`;

  const brightnessNum = typeof value?.brightness === 'number' && Number.isFinite(value.brightness)
    ? value.brightness
    : null;
  const sliderVal =
    brightnessNum != null
      ? Math.max(MIN_BRIGHTNESS_PERCENT, Math.min(MAX_BRIGHTNESS_PERCENT, Math.round(brightnessNum)))
      : 50;

  const dateTimeActive =
    (dateTimeManaged ? 1 : 0) +
    (value?.autoTime !== undefined ? 1 : 0) +
    (value?.timeZone !== undefined ? 1 : 0);
  const displayActive =
    (value?.screenTimeout !== undefined ? 1 : 0) +
    (value?.keepScreenOn !== undefined ? 1 : 0) +
    (value?.autoBrightness !== undefined ? 1 : 0) +
    (value?.brightness !== undefined ? 1 : 0);

  return (
    <>
      <ConfigBandHeader
        id={dateTimeBandId}
        title={intl.formatMessage(messages.dateTimeGroup)}
        meta={dateTimeActive > 0 ? intl.formatMessage(enforcedCountMsg, { count: dateTimeActive }) : undefined}
      />

      {dateTimeRow}

      <FieldRow
        id={`${ids}-autoTime`}
        label={autoTimeLabel}
        help={intl.formatMessage(messages.autoTimeHelp)}
        adornment={
          <>
            <FieldMore label={autoTimeLabel} more={intl.formatMessage(messages.autoTimeMore)} />
            <AgentTag version="0.7.0" />
            {isChanged('autoTime') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <TriState
            aria-labelledby={labelId}
            aria-describedby={helpId}
            segments={triSegments}
            value={value?.autoTime ?? null}
            disabled={readOnly}
            onChange={(v) => update('autoTime', v === null ? undefined : v)}
          />
        )}
      </FieldRow>

      <FieldRow
        id={`${ids}-timeZone`}
        label={timeZoneLabel}
        help={intl.formatMessage(messages.timeZoneHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={timeZoneLabel} more={intl.formatMessage(messages.timeZoneMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={28} />
            {isChanged('timeZone') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <div className="v2-cfged-sys">
            <div className="v2-cfged-sys__row">
              <Input
                aria-labelledby={labelId}
                aria-describedby={validation.problems.timeZone ? `${helpId} ${tzErrId}` : helpId}
                aria-invalid={validation.problems.timeZone || undefined}
                tone={validation.problems.timeZone ? 'invalid' : undefined}
                list={tzListId}
                className="v2-cfged-ctl v2-cfged-ctl--wide"
                placeholder={intl.formatMessage(messages.timeZonePlaceholder)}
                value={value?.timeZone ?? ''}
                disabled={readOnly}
                spellCheck={false}
                onChange={(e) => {
                  const raw = e.target.value;
                  update('timeZone', raw === '' ? undefined : raw);
                }}
              />
              <datalist id={tzListId}>
                {zones.map((z) => (
                  <option key={z} value={z} />
                ))}
              </datalist>
              {!readOnly && value?.timeZone !== undefined ? (
                <Button size="sm" onClick={() => update('timeZone', undefined)}>
                  {intl.formatMessage(messages.clear)}
                </Button>
              ) : null}
            </div>
            {validation.problems.timeZone ? (
              <p id={tzErrId} role="alert" className="v2-cfged-sys__error">
                {intl.formatMessage(messages.timeZoneError)}
              </p>
            ) : null}
          </div>
        )}
      </FieldRow>

      <ConfigBandHeader
        id={displayBandId}
        title={intl.formatMessage(messages.displayGroup)}
        meta={displayActive > 0 ? intl.formatMessage(enforcedCountMsg, { count: displayActive }) : undefined}
      />

      <FieldRow
        id={`${ids}-screenTimeout`}
        label={screenTimeoutLabel}
        help={intl.formatMessage(messages.screenTimeoutHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={screenTimeoutLabel} more={intl.formatMessage(messages.screenTimeoutMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={28} />
            {isChanged('screenTimeout') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <div className="v2-cfged-sys">
            <div className="v2-cfged-sys__row">
              <Input
                aria-labelledby={labelId}
                aria-describedby={validation.problems.screenTimeout ? `${helpId} ${timeoutErrId}` : helpId}
                aria-invalid={validation.problems.screenTimeout || undefined}
                tone={validation.problems.screenTimeout ? 'invalid' : undefined}
                type="number"
                min={MIN_SCREEN_TIMEOUT_SECONDS}
                max={MAX_SCREEN_TIMEOUT_SECONDS}
                step={1}
                className="v2-cfged-ctl v2-cfged-ctl--num"
                placeholder={intl.formatMessage(messages.screenTimeoutPlaceholder)}
                value={value?.screenTimeout == null ? '' : String(value.screenTimeout)}
                disabled={readOnly}
                onChange={(e) => {
                  const raw = e.target.value;
                  if (raw === '') {
                    update('screenTimeout', undefined);
                    return;
                  }
                  const parsed = Number(raw);
                  update('screenTimeout', Number.isNaN(parsed) ? undefined : parsed);
                }}
              />
              <span className="v2-cfged-sys__unit" aria-hidden="true">
                {intl.formatMessage(messages.secondsUnit)}
              </span>
              {!readOnly ? (
                <div className="v2-cfged-sys__presets">
                  {TIMEOUT_PRESETS.map((p) => (
                    <Button
                      key={p.seconds}
                      size="sm"
                      variant={value?.screenTimeout === p.seconds ? 'primary' : 'subtle'}
                      onClick={() => update('screenTimeout', p.seconds)}
                    >
                      {intl.formatMessage(messages[p.msg])}
                    </Button>
                  ))}
                  {value?.screenTimeout !== undefined ? (
                    <Button size="sm" onClick={() => update('screenTimeout', undefined)}>
                      {intl.formatMessage(messages.clear)}
                    </Button>
                  ) : null}
                </div>
              ) : null}
            </div>
            {validation.problems.screenTimeout ? (
              <p id={timeoutErrId} role="alert" className="v2-cfged-sys__error">
                {intl.formatMessage(messages.screenTimeoutError)}
              </p>
            ) : null}
          </div>
        )}
      </FieldRow>

      <FieldRow
        id={`${ids}-keepScreenOn`}
        label={keepScreenOnLabel}
        help={intl.formatMessage(messages.keepScreenOnHelp)}
        adornment={
          <>
            <FieldMore label={keepScreenOnLabel} more={intl.formatMessage(messages.keepScreenOnMore)} />
            <AgentTag version="0.7.0" />
            {isChanged('keepScreenOn') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <TriState
            aria-labelledby={labelId}
            aria-describedby={helpId}
            segments={triSegments}
            value={value?.keepScreenOn ?? null}
            disabled={readOnly}
            onChange={(v) => update('keepScreenOn', v === null ? undefined : v)}
          />
        )}
      </FieldRow>

      <FieldRow
        id={`${ids}-autoBrightness`}
        label={autoBrightnessLabel}
        help={intl.formatMessage(messages.autoBrightnessHelp)}
        adornment={
          <>
            <FieldMore label={autoBrightnessLabel} more={intl.formatMessage(messages.autoBrightnessMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={28} />
            {isChanged('autoBrightness') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <TriState
            aria-labelledby={labelId}
            aria-describedby={helpId}
            segments={triSegments}
            value={value?.autoBrightness ?? null}
            disabled={readOnly}
            onChange={(v) => update('autoBrightness', v === null ? undefined : v)}
          />
        )}
      </FieldRow>

      <FieldRow
        id={`${ids}-brightness`}
        label={brightnessLabel}
        help={intl.formatMessage(messages.brightnessHelp)}
        className="v2-cfged-row--under"
        adornment={
          <>
            <FieldMore label={brightnessLabel} more={intl.formatMessage(messages.brightnessMore)} />
            <AgentTag version="0.7.0" />
            <MinApiTag api={28} />
            {isChanged('brightness') ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <div className="v2-cfged-sys">
            <div className="v2-cfged-sys__row">
              <input
                type="range"
                min={MIN_BRIGHTNESS_PERCENT}
                max={MAX_BRIGHTNESS_PERCENT}
                step={1}
                aria-label={intl.formatMessage(messages.brightnessSliderAria)}
                aria-valuetext={
                  brightnessNum != null
                    ? intl.formatNumber(brightnessNum / 100, { style: 'percent' })
                    : intl.formatMessage(messages.brightnessPlaceholder)
                }
                className="v2-cfged-sys__slider"
                value={sliderVal}
                disabled={readOnly}
                onChange={(e) => update('brightness', Number(e.target.value))}
              />
              <Input
                aria-labelledby={labelId}
                aria-describedby={validation.problems.brightness ? `${helpId} ${brightnessErrId}` : helpId}
                aria-invalid={validation.problems.brightness || undefined}
                tone={validation.problems.brightness ? 'invalid' : undefined}
                type="number"
                min={MIN_BRIGHTNESS_PERCENT}
                max={MAX_BRIGHTNESS_PERCENT}
                step={1}
                className="v2-cfged-ctl v2-cfged-ctl--num"
                placeholder={intl.formatMessage(messages.brightnessPlaceholder)}
                value={value?.brightness == null ? '' : String(value.brightness)}
                disabled={readOnly}
                onChange={(e) => {
                  const raw = e.target.value;
                  if (raw === '') {
                    update('brightness', undefined);
                    return;
                  }
                  const parsed = Number(raw);
                  update('brightness', Number.isNaN(parsed) ? undefined : parsed);
                }}
              />
              <span className="v2-cfged-sys__unit" aria-hidden="true">
                {intl.formatMessage(messages.percentUnit)}
              </span>
              {!readOnly && value?.brightness !== undefined ? (
                <Button size="sm" onClick={() => update('brightness', undefined)}>
                  {intl.formatMessage(messages.clear)}
                </Button>
              ) : null}
            </div>
            {validation.problems.brightness ? (
              <p id={brightnessErrId} role="alert" className="v2-cfged-sys__error">
                {intl.formatMessage(messages.brightnessError)}
              </p>
            ) : value?.brightness !== undefined && value?.autoBrightness === true ? (
              <p className="v2-cfged-sys__note">{intl.formatMessage(messages.brightnessAutoNote)}</p>
            ) : null}
          </div>
        )}
      </FieldRow>
    </>
  );
}
