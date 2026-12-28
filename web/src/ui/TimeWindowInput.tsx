import { useId } from 'react';
import { defineMessage, defineMessages, useIntl } from 'react-intl';
import {
  formatMinute,
  ISO_WEEKDAYS,
  parseTimeValue,
  type DailyTimeWindow,
} from '../data/timeWindow';
import { cx } from './cx';
import { Input } from './Input';
import './TimeWindowInput.css';

const overnightHintMessage = defineMessage<{ start: string; end: string }>({
  id: 'ui.timeWindow.overnightHint',
  defaultMessage: 'Overnight window: runs from {start} until {end} the next day.',
});

const messages = defineMessages({
  start: { id: 'ui.timeWindow.start', defaultMessage: 'Start' },
  end: { id: 'ui.timeWindow.end', defaultMessage: 'End' },
  daysGroup: { id: 'ui.timeWindow.days', defaultMessage: 'Days of week' },
  everyDay: { id: 'ui.timeWindow.everyDay', defaultMessage: 'Applies every day' },
  sameTimeError: {
    id: 'ui.timeWindow.sameTimeError',
    defaultMessage: 'Start and end times must be different.',
  },
  day1Short: { id: 'ui.timeWindow.day.1.short', defaultMessage: 'Mon' },
  day1Full: { id: 'ui.timeWindow.day.1.full', defaultMessage: 'Monday' },
  day2Short: { id: 'ui.timeWindow.day.2.short', defaultMessage: 'Tue' },
  day2Full: { id: 'ui.timeWindow.day.2.full', defaultMessage: 'Tuesday' },
  day3Short: { id: 'ui.timeWindow.day.3.short', defaultMessage: 'Wed' },
  day3Full: { id: 'ui.timeWindow.day.3.full', defaultMessage: 'Wednesday' },
  day4Short: { id: 'ui.timeWindow.day.4.short', defaultMessage: 'Thu' },
  day4Full: { id: 'ui.timeWindow.day.4.full', defaultMessage: 'Thursday' },
  day5Short: { id: 'ui.timeWindow.day.5.short', defaultMessage: 'Fri' },
  day5Full: { id: 'ui.timeWindow.day.5.full', defaultMessage: 'Friday' },
  day6Short: { id: 'ui.timeWindow.day.6.short', defaultMessage: 'Sat' },
  day6Full: { id: 'ui.timeWindow.day.6.full', defaultMessage: 'Saturday' },
  day7Short: { id: 'ui.timeWindow.day.7.short', defaultMessage: 'Sun' },
  day7Full: { id: 'ui.timeWindow.day.7.full', defaultMessage: 'Sunday' },
});

const DAY_MESSAGES = {
  1: { short: messages.day1Short, full: messages.day1Full },
  2: { short: messages.day2Short, full: messages.day2Full },
  3: { short: messages.day3Short, full: messages.day3Full },
  4: { short: messages.day4Short, full: messages.day4Full },
  5: { short: messages.day5Short, full: messages.day5Full },
  6: { short: messages.day6Short, full: messages.day6Full },
  7: { short: messages.day7Short, full: messages.day7Full },
} as const;

export interface TimeWindowInputProps {
  value: DailyTimeWindow;
  onChange: (next: DailyTimeWindow) => void;
  /** Show the Mon..Sun weekday toggle group. Defaults to true. */
  showDays?: boolean;
  disabled?: boolean;
  id?: string;
  'aria-labelledby'?: string;
  'aria-describedby'?: string;
  className?: string;
}

/**
 * Daily time-window control: start/end time inputs, optional ISO weekday toggles (Mon..Sun),
 * overnight wrap-around hint when end < start, and inline validation when start === end.
 */
export function TimeWindowInput({
  value,
  onChange,
  showDays = true,
  disabled = false,
  id,
  'aria-labelledby': labelledBy,
  'aria-describedby': describedBy,
  className,
}: TimeWindowInputProps) {
  const intl = useIntl();
  const autoId = useId();
  const baseId = id ?? autoId;
  const startId = `${baseId}-start`;
  const endId = `${baseId}-end`;
  const errorId = `${baseId}-error`;
  const hintId = `${baseId}-hint`;

  const sameTime = value.startMinute === value.endMinute;
  const overnight = value.startMinute > value.endMinute;
  const activeDays: readonly number[] = value.days == null ? ISO_WEEKDAYS : value.days;
  const activeSet = new Set(activeDays);

  const inputDescribedBy = [
    describedBy,
    sameTime ? errorId : undefined,
    overnight ? hintId : undefined,
  ]
    .filter(Boolean)
    .join(' ') || undefined;

  function handleTimeChange(part: 'startMinute' | 'endMinute', raw: string) {
    if (disabled) return;
    const parsed = parseTimeValue(raw);
    if (parsed == null) return;
    onChange({ ...value, [part]: parsed });
  }

  function toggleDay(day: number) {
    if (disabled) return;
    const next = new Set(activeSet);
    if (next.has(day)) {
      // Keep at least one day active so the window stays valid.
      if (next.size <= 1) return;
      next.delete(day);
    } else {
      next.add(day);
    }
    if (next.size === ISO_WEEKDAYS.length) {
      const { days: _omit, ...rest } = value;
      onChange(rest);
      return;
    }
    const sorted = ISO_WEEKDAYS.filter((d) => next.has(d));
    onChange({ ...value, days: sorted });
  }

  return (
    <div
      id={id}
      role={labelledBy ? 'group' : undefined}
      aria-labelledby={labelledBy}
      aria-describedby={labelledBy ? describedBy : undefined}
      className={cx('v2-timewindow', className)}
    >
      <div className="v2-timewindow__times">
        <div className="v2-timewindow__field">
          <label htmlFor={startId} className="v2-timewindow__label">
            {intl.formatMessage(messages.start)}
          </label>
          <Input
            id={startId}
            type="time"
            size="md"
            tone={sameTime ? 'invalid' : undefined}
            aria-invalid={sameTime || undefined}
            aria-describedby={inputDescribedBy}
            value={formatMinute(value.startMinute)}
            disabled={disabled}
            onChange={(e) => handleTimeChange('startMinute', e.target.value)}
            className="v2-timewindow__input"
          />
        </div>
        <span className="v2-timewindow__sep" aria-hidden="true">
          –
        </span>
        <div className="v2-timewindow__field">
          <label htmlFor={endId} className="v2-timewindow__label">
            {intl.formatMessage(messages.end)}
          </label>
          <Input
            id={endId}
            type="time"
            size="md"
            tone={sameTime ? 'invalid' : undefined}
            aria-invalid={sameTime || undefined}
            aria-describedby={inputDescribedBy}
            value={formatMinute(value.endMinute)}
            disabled={disabled}
            onChange={(e) => handleTimeChange('endMinute', e.target.value)}
            className="v2-timewindow__input"
          />
        </div>
      </div>

      {showDays ? (
        <div className="v2-timewindow__daysrow">
          <div
            role="group"
            aria-label={intl.formatMessage(messages.daysGroup)}
            className="v2-timewindow__days"
          >
            {ISO_WEEKDAYS.map((day) => {
              const pressed = activeSet.has(day);
              const onlySelected = pressed && activeSet.size === 1;
              return (
                <button
                  key={day}
                  type="button"
                  aria-pressed={pressed}
                  aria-disabled={onlySelected || undefined}
                  aria-label={intl.formatMessage(DAY_MESSAGES[day].full)}
                  disabled={disabled}
                  onClick={() => toggleDay(day)}
                  className={cx('v2-timewindow__day', pressed && 'is-selected')}
                >
                  {intl.formatMessage(DAY_MESSAGES[day].short)}
                </button>
              );
            })}
          </div>
          {activeSet.size === ISO_WEEKDAYS.length ? (
            <span className="v2-timewindow__meta">{intl.formatMessage(messages.everyDay)}</span>
          ) : null}
        </div>
      ) : null}

      {sameTime ? (
        <p id={errorId} role="alert" className="v2-timewindow__error">
          {intl.formatMessage(messages.sameTimeError)}
        </p>
      ) : overnight ? (
        <p id={hintId} className="v2-timewindow__hint">
          {intl.formatMessage(overnightHintMessage, {
            start: formatMinute(value.startMinute),
            end: formatMinute(value.endMinute),
          })}
        </p>
      ) : null}
    </div>
  );
}
