import { useId } from 'react';
import { defineMessages, useIntl, type IntlShape, type NoMessageValues } from 'react-intl';
import {
  CHECK_IN_SCHEDULE_ERRORS,
  checkInScheduleDurationMinutes,
  DEFAULT_CHECK_IN_SCHEDULE,
  hasStoredCheckInSchedule,
  isMalformedCheckInSchedule,
  isOvernightWindow,
  MINUTES_PER_DAY,
  scheduleTimelineSegments,
  splitDurationMinutes,
  validateCheckInScheduleOptional,
  type CheckInScheduleDraft,
} from '../../data/checkInSchedulePolicy';
import { formatMinute, ISO_WEEKDAYS, parseTimeValue } from '../../data/timeWindow';
import { Badge, Button, Callout, ChangedChip, Eyebrow, FieldRow, IconWarning, Input, Toggle } from '../../ui';
import { AgentTag, FieldMore } from './controls';
import './ConnectivityScheduleControls.css';

type PlainKey =
  | 'groupHeading'
  | 'activeBadge'
  | 'enableLabel'
  | 'enableHelp'
  | 'enableMore'
  | 'offNote'
  | 'clearButton'
  | 'replaceDefaultButton'
  | 'malformedAlert'
  | 'malformedReadOnly'
  | 'daysLabel'
  | 'daysHelp'
  | 'dayMonShort'
  | 'dayTueShort'
  | 'dayWedShort'
  | 'dayThuShort'
  | 'dayFriShort'
  | 'daySatShort'
  | 'daySunShort'
  | 'dayMonFull'
  | 'dayTueFull'
  | 'dayWedFull'
  | 'dayThuFull'
  | 'dayFriFull'
  | 'daySatFull'
  | 'daySunFull'
  | 'opensLabel'
  | 'closesLabel'
  | 'overnightBadge'
  | 'timelineTitle'
  | 'legendActive'
  | 'legendQuiet'
  | 'staggerNote'
  | 'enrolledWarningUnknown'
  | 'errDaysRequired'
  | 'errDuration'
  | 'errWindowInvalid'
  | 'errInvalid';

const messages = defineMessages<
  Record<PlainKey, NoMessageValues> & {
    timelineAria: { opens: string; closes: string };
    durationReadout: { active: string; quiet: string };
    durationHoursMinutes: { hours: number; minutes: number };
    durationHoursOnly: { hours: number };
    durationMinutesOnly: { minutes: number };
    enrolledWarningCount: { count: number };
  }
>({
  groupHeading: { id: 'configEditor.schedule.group', defaultMessage: 'Connectivity schedule' },
  activeBadge: { id: 'configEditor.schedule.activeBadge', defaultMessage: 'Active' },
  enableLabel: { id: 'configEditor.schedule.enable.label', defaultMessage: 'Scheduled connectivity window' },
  enableHelp: {
    id: 'configEditor.schedule.enable.help',
    defaultMessage: 'Limit live connections and routine check-ins to specific days and device-local hours.',
  },
  enableMore: {
    id: 'configEditor.schedule.enable.more',
    defaultMessage:
      'Outside the window, devices pause their live wake connection and routine check-ins. Commands queued during quiet hours wait until the window opens, except reboot, ring, stop ringing and alert which expire after 60 minutes.',
  },
  offNote: {
    id: 'configEditor.schedule.offNote',
    defaultMessage: 'No quiet hours configured. Devices stay reachable on their normal connectivity mode.',
  },
  clearButton: { id: 'configEditor.schedule.clear', defaultMessage: 'Clear schedule' },
  replaceDefaultButton: {
    id: 'configEditor.schedule.replaceDefault',
    defaultMessage: 'Replace with default schedule',
  },
  malformedAlert: {
    id: 'configEditor.schedule.malformedAlert',
    defaultMessage:
      'The stored connectivity schedule is malformed and blocks saving this configuration. Clear it or replace it with the default schedule.',
  },
  malformedReadOnly: {
    id: 'configEditor.schedule.malformedReadOnly',
    defaultMessage: 'The stored connectivity schedule is malformed.',
  },
  daysLabel: { id: 'configEditor.schedule.days.label', defaultMessage: 'Allowed days' },
  daysHelp: {
    id: 'configEditor.schedule.days.help',
    defaultMessage: 'Days when the active window opens (device local time).',
  },
  dayMonShort: { id: 'configEditor.schedule.day.mon.short', defaultMessage: 'Mon' },
  dayTueShort: { id: 'configEditor.schedule.day.tue.short', defaultMessage: 'Tue' },
  dayWedShort: { id: 'configEditor.schedule.day.wed.short', defaultMessage: 'Wed' },
  dayThuShort: { id: 'configEditor.schedule.day.thu.short', defaultMessage: 'Thu' },
  dayFriShort: { id: 'configEditor.schedule.day.fri.short', defaultMessage: 'Fri' },
  daySatShort: { id: 'configEditor.schedule.day.sat.short', defaultMessage: 'Sat' },
  daySunShort: { id: 'configEditor.schedule.day.sun.short', defaultMessage: 'Sun' },
  dayMonFull: { id: 'configEditor.schedule.day.mon.full', defaultMessage: 'Monday' },
  dayTueFull: { id: 'configEditor.schedule.day.tue.full', defaultMessage: 'Tuesday' },
  dayWedFull: { id: 'configEditor.schedule.day.wed.full', defaultMessage: 'Wednesday' },
  dayThuFull: { id: 'configEditor.schedule.day.thu.full', defaultMessage: 'Thursday' },
  dayFriFull: { id: 'configEditor.schedule.day.fri.full', defaultMessage: 'Friday' },
  daySatFull: { id: 'configEditor.schedule.day.sat.full', defaultMessage: 'Saturday' },
  daySunFull: { id: 'configEditor.schedule.day.sun.full', defaultMessage: 'Sunday' },
  opensLabel: { id: 'configEditor.schedule.opens.label', defaultMessage: 'Window opens' },
  closesLabel: { id: 'configEditor.schedule.closes.label', defaultMessage: 'Window closes' },
  overnightBadge: { id: 'configEditor.schedule.overnight', defaultMessage: 'Overnight (crosses midnight)' },
  timelineTitle: { id: 'configEditor.schedule.timeline.title', defaultMessage: 'Daily active and quiet hours' },
  timelineAria: {
    id: 'configEditor.schedule.timeline.aria',
    defaultMessage: '24-hour connectivity window from {opens} to {closes}',
  },
  durationReadout: {
    id: 'configEditor.schedule.timeline.duration',
    defaultMessage: '{active} active · {quiet} quiet',
  },
  durationHoursMinutes: {
    id: 'configEditor.schedule.duration.hm',
    defaultMessage: '{hours}h {minutes}m',
  },
  durationHoursOnly: {
    id: 'configEditor.schedule.duration.h',
    defaultMessage: '{hours}h',
  },
  durationMinutesOnly: {
    id: 'configEditor.schedule.duration.m',
    defaultMessage: '{minutes}m',
  },
  legendActive: { id: 'configEditor.schedule.legend.active', defaultMessage: 'Active window' },
  legendQuiet: { id: 'configEditor.schedule.legend.quiet', defaultMessage: 'Quiet hours' },
  staggerNote: {
    id: 'configEditor.schedule.staggerNote',
    defaultMessage:
      'Devices use their own local time zone, stagger wake-up over 0–5 minutes when the window opens, and still attempt a safety check-in after boot or 24 hours since the last successful server contact.',
  },
  enrolledWarningCount: {
    id: 'configEditor.schedule.enrolledWarningCount',
    defaultMessage:
      '{count, plural, one {# enrolled device uses} other {# enrolled devices use}} this configuration. Quiet hours take effect at the next check-in, and commands sent during quiet hours wait until the window opens.',
  },
  enrolledWarningUnknown: {
    id: 'configEditor.schedule.enrolledWarningUnknown',
    defaultMessage:
      'Devices using this configuration apply the new quiet hours at their next check-in. Commands sent during quiet hours wait until the window opens.',
  },
  errDaysRequired: {
    id: 'configEditor.schedule.error.daysRequired',
    defaultMessage: 'Select at least one day of the week.',
  },
  errDuration: {
    id: 'configEditor.schedule.error.duration',
    defaultMessage: 'The active window must stay open for at least 1 hour and quiet for at least 1 hour.',
  },
  errWindowInvalid: {
    id: 'configEditor.schedule.error.windowInvalid',
    defaultMessage: 'Choose valid opening and closing times that differ by at least 1 hour.',
  },
  errInvalid: {
    id: 'configEditor.schedule.error.invalid',
    defaultMessage: 'Check the selected days and active window times before saving.',
  },
});

const DAY_META: Record<(typeof ISO_WEEKDAYS)[number], { short: PlainKey; full: PlainKey }> = {
  1: { short: 'dayMonShort', full: 'dayMonFull' },
  2: { short: 'dayTueShort', full: 'dayTueFull' },
  3: { short: 'dayWedShort', full: 'dayWedFull' },
  4: { short: 'dayThuShort', full: 'dayThuFull' },
  5: { short: 'dayFriShort', full: 'dayFriFull' },
  6: { short: 'daySatShort', full: 'daySatFull' },
  7: { short: 'daySunShort', full: 'daySunFull' },
};

const TICKS = ['00:00', '06:00', '12:00', '18:00', '24:00'] as const;

function formatDuration(intl: IntlShape, totalMinutes: number): string {
  const { hours, minutes } = splitDurationMinutes(totalMinutes);
  if (hours > 0 && minutes > 0) return intl.formatMessage(messages.durationHoursMinutes, { hours, minutes });
  if (hours > 0) return intl.formatMessage(messages.durationHoursOnly, { hours });
  return intl.formatMessage(messages.durationMinutesOnly, { minutes });
}

function validationErrorText(intl: IntlShape, errorKey?: string): string {
  switch (errorKey) {
    case CHECK_IN_SCHEDULE_ERRORS.daysRequired:
      return intl.formatMessage(messages.errDaysRequired);
    case CHECK_IN_SCHEDULE_ERRORS.durationInvalid:
      return intl.formatMessage(messages.errDuration);
    case CHECK_IN_SCHEDULE_ERRORS.windowInvalid:
    case CHECK_IN_SCHEDULE_ERRORS.windowRequired:
      return intl.formatMessage(messages.errWindowInvalid);
    default:
      return intl.formatMessage(messages.errInvalid);
  }
}

export interface ConnectivityScheduleControlsProps {
  idPrefix?: string;
  value: CheckInScheduleDraft | null;
  rawValue: unknown;
  changed: boolean;
  readOnly: boolean;
  isNew: boolean;
  enrolledCount: number | null;
  onChange: (next: CheckInScheduleDraft | null) => void;
}

/** Purpose-built connectivity schedule editor inside the Network card (#534). */
export function ConnectivityScheduleControls({
  idPrefix,
  value,
  rawValue,
  changed,
  readOnly,
  isNew,
  enrolledCount,
  onChange,
}: ConnectivityScheduleControlsProps) {
  const intl = useIntl();
  const autoIds = useId();
  const ids = idPrefix ?? autoIds;

  const hasStored = hasStoredCheckInSchedule(rawValue);
  const malformed = isMalformedCheckInSchedule(rawValue);
  const enabled = value != null && !malformed;
  const validation = validateCheckInScheduleOptional(rawValue);
  const isValid = validation.valid;
  const errorText = enabled && !readOnly && !isValid ? validationErrorText(intl, validation.errorKey) : null;
  const daysError = errorText != null && validation.errorKey === CHECK_IN_SCHEDULE_ERRORS.daysRequired;
  const timeError = errorText != null && !daysError;

  const startMinute = value?.window.startMinute ?? DEFAULT_CHECK_IN_SCHEDULE.window.startMinute;
  const endMinute = value?.window.endMinute ?? DEFAULT_CHECK_IN_SCHEDULE.window.endMinute;
  const days = value?.window.days ?? [];

  const segments = enabled ? scheduleTimelineSegments(startMinute, endMinute) : [];
  const durationValid =
    enabled &&
    Number.isInteger(startMinute) &&
    Number.isInteger(endMinute) &&
    startMinute !== endMinute;
  const activeMinutes = durationValid ? checkInScheduleDurationMinutes(startMinute, endMinute) : 0;
  const quietMinutes = durationValid ? MINUTES_PER_DAY - activeMinutes : 0;
  const overnight = enabled && durationValid && isOvernightWindow(startMinute, endMinute);

  const showActiveBadge = enabled && isValid;
  const showEnrolledWarning =
    changed && !readOnly && !isNew && enrolledCount !== 0 && enabled && isValid;

  const errorId = `${ids}-schedule-error`;
  const daysLabelId = `${ids}-schedule-days-lbl`;
  const opensId = `${ids}-schedule-opens`;
  const closesId = `${ids}-schedule-closes`;

  function setEnabled(next: boolean) {
    if (readOnly) return;
    if (!next) {
      onChange(null);
      return;
    }
    onChange({
      window: {
        days: [...DEFAULT_CHECK_IN_SCHEDULE.window.days],
        startMinute: DEFAULT_CHECK_IN_SCHEDULE.window.startMinute,
        endMinute: DEFAULT_CHECK_IN_SCHEDULE.window.endMinute,
      },
    });
  }

  function toggleDay(day: number) {
    if (readOnly || !value) return;
    const has = value.window.days.includes(day);
    const nextDays = has
      ? value.window.days.filter((d) => d !== day)
      : [...value.window.days, day].sort((a, b) => a - b);
    onChange({
      window: {
        ...value.window,
        days: nextDays,
      },
    });
  }

  function setTime(field: 'startMinute' | 'endMinute', rawTime: string) {
    if (readOnly || !value) return;
    const parsed = parseTimeValue(rawTime);
    if (parsed == null) return;
    onChange({
      window: {
        ...value.window,
        [field]: parsed,
      },
    });
  }

  const enableLabel = intl.formatMessage(messages.enableLabel);

  return (
    <>
      <div className="v2-cfged-eyebrow">
        <div className="v2-sched-head">
          <Eyebrow as="h3">{intl.formatMessage(messages.groupHeading)}</Eyebrow>
          {showActiveBadge ? (
            <Badge tone="ok">{intl.formatMessage(messages.activeBadge)}</Badge>
          ) : null}
        </div>
      </div>

      <FieldRow
        id={`${ids}-checkInSchedule`}
        label={enableLabel}
        help={enabled ? intl.formatMessage(messages.enableHelp) : intl.formatMessage(messages.offNote)}
        adornment={
          <>
            <FieldMore label={enableLabel} more={intl.formatMessage(messages.enableMore)} />
            <AgentTag version="0.7.1" />
            {changed && !readOnly ? <ChangedChip /> : null}
          </>
        }
      >
        {({ labelId, helpId }) => (
          <div className="v2-sched-actions">
            <Toggle
              aria-labelledby={labelId}
              aria-describedby={helpId}
              checked={enabled}
              disabled={readOnly}
              onChange={setEnabled}
            />
            {(enabled || hasStored) && !readOnly ? (
              <Button size="sm" variant="ghost" onClick={() => setEnabled(false)}>
                {intl.formatMessage(messages.clearButton)}
              </Button>
            ) : null}
          </div>
        )}
      </FieldRow>

      {malformed ? (
        <div className="v2-sched-body" data-testid="connectivity-schedule-malformed">
          <Callout tone="alert" role="alert" icon={<IconWarning size={16} />}>
            <div className="v2-sched-malformed">
              <p className="v2-sched-malformed__text">
                {intl.formatMessage(readOnly ? messages.malformedReadOnly : messages.malformedAlert)}
              </p>
              {!readOnly ? (
                <div className="v2-sched-actions">
                  <Button size="sm" onClick={() => setEnabled(false)}>
                    {intl.formatMessage(messages.clearButton)}
                  </Button>
                  <Button size="sm" variant="primary" onClick={() => setEnabled(true)}>
                    {intl.formatMessage(messages.replaceDefaultButton)}
                  </Button>
                </div>
              ) : null}
            </div>
          </Callout>
        </div>
      ) : null}

      {enabled ? (
        <div className="v2-sched-body" data-testid="connectivity-schedule-editor">
          <div className="v2-sched-block">
            <div className="v2-sched-label-row">
              <span id={daysLabelId} className="v2-sched-label">
                {intl.formatMessage(messages.daysLabel)}
              </span>
              <span className="v2-sched-meta">{intl.formatMessage(messages.daysHelp)}</span>
            </div>
            <div
              className="v2-sched-days"
              role="group"
              aria-labelledby={daysLabelId}
              aria-describedby={daysError ? errorId : undefined}
            >
              {ISO_WEEKDAYS.map((day) => {
                const selected = days.includes(day);
                const meta = DAY_META[day];
                return (
                  <button
                    key={day}
                    type="button"
                    aria-pressed={selected}
                    aria-label={intl.formatMessage(messages[meta.full])}
                    disabled={readOnly}
                    className={`v2-sched-day${selected ? ' is-selected' : ''}${daysError ? ' is-invalid' : ''}`}
                    onClick={() => toggleDay(day)}
                  >
                    {intl.formatMessage(messages[meta.short])}
                  </button>
                );
              })}
            </div>
          </div>

          <div className="v2-sched-times">
            <div className="v2-sched-time-field">
              <label htmlFor={opensId} className="v2-sched-time-lbl">
                {intl.formatMessage(messages.opensLabel)}
              </label>
              <Input
                id={opensId}
                type="time"
                value={formatMinute(startMinute)}
                disabled={readOnly}
                tone={timeError ? 'invalid' : undefined}
                aria-invalid={timeError || undefined}
                aria-describedby={timeError ? errorId : undefined}
                className="v2-sched-time-input"
                onChange={(e) => setTime('startMinute', e.target.value)}
              />
            </div>

            <div className="v2-sched-time-field">
              <label htmlFor={closesId} className="v2-sched-time-lbl">
                {intl.formatMessage(messages.closesLabel)}
              </label>
              <Input
                id={closesId}
                type="time"
                value={formatMinute(endMinute)}
                disabled={readOnly}
                tone={timeError ? 'invalid' : undefined}
                aria-invalid={timeError || undefined}
                aria-describedby={timeError ? errorId : undefined}
                className="v2-sched-time-input"
                onChange={(e) => setTime('endMinute', e.target.value)}
              />
            </div>

            {overnight ? (
              <div className="v2-sched-overnight">
                <Badge tone="neutral">{intl.formatMessage(messages.overnightBadge)}</Badge>
              </div>
            ) : null}
          </div>

          <div
            className="v2-sched-timeline"
            aria-label={intl.formatMessage(messages.timelineAria, {
              opens: formatMinute(startMinute) || '--:--',
              closes: formatMinute(endMinute) || '--:--',
            })}
          >
            <div className="v2-sched-timeline__head">
              <span className="v2-sched-timeline__title">
                {intl.formatMessage(messages.timelineTitle)}
              </span>
              {durationValid ? (
                <span className="v2-sched-timeline__dur v2-num" data-testid="schedule-duration">
                  {intl.formatMessage(messages.durationReadout, {
                    active: formatDuration(intl, activeMinutes),
                    quiet: formatDuration(intl, quietMinutes),
                  })}
                </span>
              ) : null}
            </div>

            <div className="v2-sched-track" data-testid="schedule-timeline-track">
              {segments.map((seg, idx) => (
                <span
                  key={idx}
                  data-testid="schedule-timeline-segment"
                  className={`v2-sched-track__seg${timeError ? ' is-invalid' : ''}`}
                  style={{ left: `${seg.startPct}%`, width: `${seg.widthPct}%` }}
                />
              ))}
            </div>

            <div className="v2-sched-ticks v2-num" aria-hidden="true">
              {TICKS.map((t) => (
                <span key={t}>{t}</span>
              ))}
            </div>

            <div className="v2-sched-legend" aria-hidden="true">
              <span className="v2-sched-legend__item">
                <span className="v2-sched-legend__swatch v2-sched-legend__swatch--active" />
                {intl.formatMessage(messages.legendActive)}
              </span>
              <span className="v2-sched-legend__item">
                <span className="v2-sched-legend__swatch v2-sched-legend__swatch--quiet" />
                {intl.formatMessage(messages.legendQuiet)}
              </span>
            </div>
          </div>

          {errorText ? (
            <p id={errorId} className="v2-sched-error" role="alert">
              {errorText}
            </p>
          ) : null}

          <p className="v2-sched-note">{intl.formatMessage(messages.staggerNote)}</p>

          {showEnrolledWarning ? (
            <Callout tone="warn" icon={<IconWarning size={16} />}>
              {enrolledCount != null
                ? intl.formatMessage(messages.enrolledWarningCount, { count: enrolledCount })
                : intl.formatMessage(messages.enrolledWarningUnknown)}
            </Callout>
          ) : null}
        </div>
      ) : null}
    </>
  );
}
