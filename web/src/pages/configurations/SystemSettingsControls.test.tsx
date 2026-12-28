import { useState } from 'react';
import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { SystemSettingsPolicyConfig } from '../../data/systemSettingsPolicy';
import { render } from '../../test/render';
import { PolicyHazardBanner } from '../../ui';
import { SystemSettingsControls } from './SystemSettingsControls';

function Harness({
  initial = null,
  readOnly = false,
  showClockHazard = false,
  onLatest,
}: {
  initial?: SystemSettingsPolicyConfig | null;
  readOnly?: boolean;
  showClockHazard?: boolean;
  onLatest?: (v: SystemSettingsPolicyConfig | null) => void;
}) {
  const [value, setValue] = useState<SystemSettingsPolicyConfig | null>(initial);
  return (
    <SystemSettingsControls
      value={value}
      baseline={initial}
      readOnly={readOnly}
      dateTimeRow={showClockHazard ? <PolicyHazardBanner hazard="clock" /> : <div data-testid="date-time-row" />}
      onChange={(next) => {
        setValue(next);
        onLatest?.(next);
      }}
    />
  );
}

describe('SystemSettingsControls', () => {
  it('updates and clears all six system and display controls, collapsing empty object to null', () => {
    let latest: SystemSettingsPolicyConfig | null = null;
    render(<Harness onLatest={(v) => { latest = v; }} />);

    // Automatic time
    const autoTimeGroup = screen.getByRole('radiogroup', { name: 'Automatic time' });
    fireEvent.click(within(autoTimeGroup).getByRole('radio', { name: 'On' }));
    expect(latest).toEqual({ autoTime: true });

    // Time zone
    const tzInput = screen.getByRole('combobox', { name: 'Time zone' });
    fireEvent.change(tzInput, { target: { value: 'America/New_York' } });
    expect(latest).toEqual({ autoTime: true, timeZone: 'America/New_York' });

    // Screen timeout via preset
    fireEvent.click(screen.getByRole('button', { name: '5m' }));
    expect(latest).toEqual({ autoTime: true, timeZone: 'America/New_York', screenTimeout: 300 });

    // Keep screen on
    const keepGroup = screen.getByRole('radiogroup', { name: 'Keep screen on while plugged in' });
    fireEvent.click(within(keepGroup).getByRole('radio', { name: 'On' }));
    expect(latest).toEqual({
      autoTime: true,
      timeZone: 'America/New_York',
      screenTimeout: 300,
      keepScreenOn: true,
    });

    // Adaptive brightness + Screen brightness slider
    const autoBrightGroup = screen.getByRole('radiogroup', { name: 'Adaptive brightness' });
    fireEvent.click(within(autoBrightGroup).getByRole('radio', { name: 'On' }));
    fireEvent.change(screen.getByRole('slider', { name: 'Screen brightness percentage' }), {
      target: { value: '75' },
    });
    expect(latest).toEqual({
      autoTime: true,
      timeZone: 'America/New_York',
      screenTimeout: 300,
      keepScreenOn: true,
      autoBrightness: true,
      brightness: 75,
    });
    expect(screen.getByText(/Adaptive brightness is On/)).toBeTruthy();

    // Clear all back to unmanaged -> collapses to null
    fireEvent.click(within(autoTimeGroup).getByRole('radio', { name: 'Not managed' }));
    fireEvent.click(within(keepGroup).getByRole('radio', { name: 'Not managed' }));
    fireEvent.click(within(autoBrightGroup).getByRole('radio', { name: 'Not managed' }));
    for (const btn of screen.getAllByRole('button', { name: 'Clear' })) {
      fireEvent.click(btn);
    }
    expect(latest).toBeNull();
  });

  it('shows inline validation alerts for invalid timezone, screen timeout, and brightness', () => {
    render(<Harness initial={{ timeZone: 'Mars/Olympus', screenTimeout: 5, brightness: 120 }} />);

    const alerts = screen.getAllByRole('alert').map((el) => el.textContent ?? '');
    expect(alerts.some((t) => /valid IANA time zone/i.test(t))).toBe(true);
    expect(alerts.some((t) => /between 15 and 3,600 seconds/i.test(t))).toBe(true);
    expect(alerts.some((t) => /between 0 and 100/i.test(t))).toBe(true);
  });

  it('renders the clock hazard warning banner when dateTime is blocked', () => {
    const { container } = render(<Harness showClockHazard />);
    expect(screen.getByText(/HTTPS certificates and TLS connections/i)).toBeTruthy();
    expect(container.querySelector('.v2-callout--warn')).not.toBeNull();
  });

  it('hides preset and clear buttons in read-only mode', () => {
    render(
      <Harness
        readOnly
        initial={{ timeZone: 'UTC', screenTimeout: 60, brightness: 50, autoTime: true }}
      />,
    );
    expect(screen.queryByRole('button', { name: 'Clear' })).toBeNull();
    expect(screen.queryByRole('button', { name: '5m' })).toBeNull();
  });
});
