import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { SystemUpdatePolicyConfig } from '../../api/configurations';
import { render } from '../../test/render';
import { SystemUpdateSection } from './SystemUpdateSection';

function Harness({
  initial = null,
  readOnly = false,
  onLatest,
}: {
  initial?: SystemUpdatePolicyConfig | null;
  readOnly?: boolean;
  onLatest?: (v: SystemUpdatePolicyConfig | null) => void;
}) {
  const [value, setValue] = useState<SystemUpdatePolicyConfig | null>(initial);
  return (
    <SystemUpdateSection
      value={value}
      changed={value !== initial}
      readOnly={readOnly}
      onChange={(next) => {
        setValue(next);
        onLatest?.(next);
      }}
    />
  );
}

describe('SystemUpdateSection', () => {
  it('switches between Not managed, Automatic, Windowed, and Postpone, showing TimeWindowInput without weekday toggles', () => {
    let latest: SystemUpdatePolicyConfig | null = null;
    render(<Harness onLatest={(v) => { latest = v; }} />);

    expect(screen.queryByText('Install window')).toBeNull();
    expect(screen.queryByText('Freeze periods')).toBeNull();

    fireEvent.click(screen.getByRole('radio', { name: 'Windowed' }));
    expect(latest).toEqual({ policy: 'windowed', windowStart: 120, windowEnd: 300 });
    expect(screen.getByText('Install window')).toBeTruthy();
    expect(screen.queryByRole('group', { name: 'Days of week' })).toBeNull();

    fireEvent.change(screen.getByLabelText('Start'), { target: { value: '23:00' } });
    fireEvent.change(screen.getByLabelText('End'), { target: { value: '02:00' } });
    expect(latest).toEqual({ policy: 'windowed', windowStart: 1380, windowEnd: 120 });

    fireEvent.click(screen.getByRole('radio', { name: 'Postpone (30 days)' }));
    expect(latest).toEqual({ policy: 'postpone' });
    expect(screen.queryByText('Install window')).toBeNull();

    fireEvent.click(screen.getByRole('radio', { name: 'Not managed' }));
    expect(latest).toBeNull();
    expect(screen.queryByText('Freeze periods')).toBeNull();
  });

  it('adds, validates, and removes freeze periods inline', () => {
    let latest: SystemUpdatePolicyConfig | null = { policy: 'automatic' };
    render(<Harness initial={latest} onLatest={(v) => { latest = v; }} />);

    fireEvent.click(screen.getByRole('button', { name: 'Add freeze period' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Enter valid start and end dates/);

    fireEvent.change(screen.getByLabelText('Freeze period 1 start date (MM-DD)'), { target: { value: '01-01' } });
    fireEvent.change(screen.getByLabelText('Freeze period 1 end date (MM-DD)'), { target: { value: '04-05' } });
    expect(screen.getByRole('alert').textContent).toMatch(/at most 90 days/);

    fireEvent.change(screen.getByLabelText('Freeze period 1 end date (MM-DD)'), { target: { value: '01-15' } });
    expect(screen.queryByRole('alert')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Add freeze period' }));
    fireEvent.change(screen.getByLabelText('Freeze period 2 start date (MM-DD)'), { target: { value: '02-01' } });
    fireEvent.change(screen.getByLabelText('Freeze period 2 end date (MM-DD)'), { target: { value: '02-10' } });
    expect(screen.getByRole('alert').textContent).toMatch(/separated by at least 60 days/);

    fireEvent.click(screen.getByRole('button', { name: 'Remove freeze period 2' }));
    expect(screen.queryByRole('alert')).toBeNull();
    expect(latest).toEqual({ policy: 'automatic', freezePeriods: [{ start: '01-01', end: '01-15' }] });
  });

  it('hides mutation controls in read-only mode', () => {
    render(
      <Harness
        readOnly
        initial={{
          policy: 'windowed',
          windowStart: 120,
          windowEnd: 300,
          freezePeriods: [{ start: '11-20', end: '12-31' }],
        }}
      />,
    );
    expect(screen.queryByRole('button', { name: 'Add freeze period' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Remove freeze period/ })).toBeNull();
  });
});
