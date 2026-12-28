import { screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { render } from '../test/render';
import { TelemetryTab } from './DeviceDetailTabs';

function rowCell(container: HTMLElement, label: string): HTMLElement | null {
  const dt = within(container).queryByText(label, { selector: 'dt' });
  return (dt?.nextElementSibling as HTMLElement | null) ?? null;
}

describe('Security telemetry: pending system update and patch staleness', () => {
  it('shows Current, Stale, and Overdue badges on Patch age', () => {
    const cases: Array<[number, string, string]> = [
      [30, 'Current', 'v2-badge--ok'],
      [90, 'Stale', 'v2-badge--warn'],
      [180, 'Overdue', 'v2-badge--alert'],
    ];

    for (const [days, label, toneClass] of cases) {
      const { unmount } = render(<TelemetryTab loaded telemetry={{ security: { patchAgeDays: days } }} />);
      const security = screen.getByRole('region', { name: 'Security' });
      const cell = rowCell(security, 'Patch age');
      expect(cell?.textContent).toContain(`${days} days`);
      const badge = within(cell!).getByText(label);
      expect(badge.classList.contains(toneClass)).toBe(true);
      expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
      unmount();
    }
  });

  it('renders pending OS update telemetry with security patch hint and never leaks to Other', () => {
    const receivedAt = Date.now() - 2 * 3600 * 1000;
    const { unmount } = render(
      <TelemetryTab
        loaded
        telemetry={{
          security: {
            isDeviceOwner: true,
            pendingSystemUpdateAt: receivedAt,
            pendingSystemUpdateSecurityPatch: true,
          },
        }}
      />,
    );
    const security = screen.getByRole('region', { name: 'Security' });
    const cell = rowCell(security, 'System update');
    expect(cell?.textContent).toContain('Pending, received');
    expect(cell?.textContent).toContain('(security patch)');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
    unmount();

    const { unmount: unmountNonSec } = render(
      <TelemetryTab
        loaded
        telemetry={{
          security: {
            pendingSystemUpdateAt: receivedAt,
            pendingSystemUpdateSecurityPatch: false,
          },
        }}
      />,
    );
    const sec2 = screen.getByRole('region', { name: 'Security' });
    const cell2 = rowCell(sec2, 'System update');
    expect(cell2?.textContent).toContain('Pending, received');
    expect(cell2?.textContent).not.toContain('(security patch)');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
    unmountNonSec();

    render(
      <TelemetryTab
        loaded
        telemetry={{
          security: {
            pendingSystemUpdateAt: null,
            pendingSystemUpdateSecurityPatch: null,
          },
        }}
      />,
    );
    const sec3 = screen.getByRole('region', { name: 'Security' });
    expect(rowCell(sec3, 'System update')?.textContent).toBe('None reported');
    expect(screen.queryByRole('region', { name: 'Other' })).toBeNull();
  });
});
