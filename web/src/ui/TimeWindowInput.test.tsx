import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { DailyTimeWindow } from '../data/timeWindow';
import { render } from '../test/render';
import { TimeWindowInput } from './TimeWindowInput';

describe('TimeWindowInput', () => {
  it('renders labelled start/end time inputs and emits parsed minute updates', () => {
    const onChange = vi.fn();
    render(<TimeWindowInput value={{ startMinute: 480, endMinute: 1020 }} onChange={onChange} />);

    const start = screen.getByLabelText<HTMLInputElement>('Start');
    const end = screen.getByLabelText<HTMLInputElement>('End');
    expect(start.value).toBe('08:00');
    expect(end.value).toBe('17:00');
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByText('Applies every day')).toBeTruthy();

    fireEvent.change(start, { target: { value: '09:30' } });
    expect(onChange).toHaveBeenCalledWith({ startMinute: 570, endMinute: 1020 });

    fireEvent.change(end, { target: { value: '18:15' } });
    expect(onChange).toHaveBeenCalledWith({ startMinute: 480, endMinute: 1095 });
  });

  it('shows an overnight wrap-around hint when endMinute < startMinute', () => {
    render(<TimeWindowInput value={{ startMinute: 1320, endMinute: 240, days: [1, 2, 3, 4, 5] }} onChange={() => {}} />);

    expect(screen.getByText('Overnight window: runs from 22:00 until 04:00 the next day.')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows inline validation feedback and marks inputs invalid when startMinute === endMinute', () => {
    render(<TimeWindowInput value={{ startMinute: 600, endMinute: 600 }} onChange={() => {}} />);

    const alert = screen.getByRole('alert');
    expect(alert.textContent).toBe('Start and end times must be different.');
    expect(screen.getByLabelText('Start').getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByLabelText('End').getAttribute('aria-invalid')).toBe('true');
  });

  it('toggles weekdays with accessible aria-pressed buttons, normalizes all-7 to omitted days, and keeps at least one day', () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <TimeWindowInput value={{ startMinute: 540, endMinute: 1020 }} onChange={onChange} />,
    );

    const monday = screen.getByRole('button', { name: 'Monday' });
    const sunday = screen.getByRole('button', { name: 'Sunday' });
    expect(monday.getAttribute('aria-pressed')).toBe('true');
    expect(sunday.getAttribute('aria-pressed')).toBe('true');

    // Deselecting Sunday from every-day selects Mon..Sat.
    fireEvent.click(sunday);
    expect(onChange).toHaveBeenLastCalledWith({ startMinute: 540, endMinute: 1020, days: [1, 2, 3, 4, 5, 6] });

    // Re-selecting Sunday when Mon..Sat are active normalizes back to omitted days (every day).
    rerender(
      <TimeWindowInput
        value={{ startMinute: 540, endMinute: 1020, days: [1, 2, 3, 4, 5, 6] }}
        onChange={onChange}
      />,
    );
    expect(screen.getByRole('button', { name: 'Sunday' }).getAttribute('aria-pressed')).toBe('false');
    fireEvent.click(screen.getByRole('button', { name: 'Sunday' }));
    const normalizedCall = onChange.mock.calls[onChange.mock.calls.length - 1]?.[0] as DailyTimeWindow;
    expect(normalizedCall).toEqual({ startMinute: 540, endMinute: 1020 });
    expect('days' in normalizedCall).toBe(false);

    // Deselecting the sole remaining day is marked aria-disabled (focusable) and ignored so days never becomes empty.
    onChange.mockClear();
    rerender(<TimeWindowInput value={{ startMinute: 540, endMinute: 1020, days: [1] }} onChange={onChange} />);
    const soleMonday = screen.getByRole<HTMLButtonElement>('button', { name: 'Monday' });
    expect(soleMonday.getAttribute('aria-disabled')).toBe('true');
    expect(soleMonday.disabled).toBe(false);
    fireEvent.click(soleMonday);
    expect(onChange).not.toHaveBeenCalled();

    // Explicit all-7-days array also displays the every-day label.
    rerender(
      <TimeWindowInput
        value={{ startMinute: 540, endMinute: 1020, days: [1, 2, 3, 4, 5, 6, 7] }}
        onChange={onChange}
      />,
    );
    expect(screen.getByText('Applies every day')).toBeTruthy();
  });

  it('only sets aria-describedby on the wrapper when aria-labelledby gives it role=group', () => {
    const { container, rerender } = render(
      <TimeWindowInput
        value={{ startMinute: 480, endMinute: 1020 }}
        onChange={() => {}}
        aria-describedby="ext-help"
      />,
    );
    const wrapper = container.querySelector('.v2-timewindow')!;
    expect(wrapper.getAttribute('role')).toBeNull();
    expect(wrapper.getAttribute('aria-describedby')).toBeNull();

    rerender(
      <TimeWindowInput
        value={{ startMinute: 480, endMinute: 1020 }}
        onChange={() => {}}
        aria-labelledby="ext-label"
        aria-describedby="ext-help"
      />,
    );
    expect(wrapper.getAttribute('role')).toBe('group');
    expect(wrapper.getAttribute('aria-describedby')).toBe('ext-help');
  });

  it('hides the weekday group when showDays is false and disables all controls when disabled', () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <TimeWindowInput value={{ startMinute: 480, endMinute: 1020 }} onChange={onChange} showDays={false} />,
    );
    expect(screen.queryByRole('group', { name: 'Days of week' })).toBeNull();

    rerender(<TimeWindowInput value={{ startMinute: 480, endMinute: 1020 }} onChange={onChange} disabled />);
    const start = screen.getByLabelText<HTMLInputElement>('Start');
    const end = screen.getByLabelText<HTMLInputElement>('End');
    expect(start.disabled).toBe(true);
    expect(end.disabled).toBe(true);
    fireEvent.change(start, { target: { value: '09:00' } });
    const monday = screen.getByRole<HTMLButtonElement>('button', { name: 'Monday' });
    expect(monday.disabled).toBe(true);
    fireEvent.click(monday);
    expect(onChange).not.toHaveBeenCalled();
  });
});
