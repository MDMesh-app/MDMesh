import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Configuration } from '../../api/configurations';
import { AppRoutes } from '../../App';
import { ROLES, renderInConsole, settled, stubApi } from '../../test/console';
import { render } from '../../test/render';
import { ConnectivityScheduleControls } from './ConnectivityScheduleControls';

afterEach(() => vi.restoreAllMocks());

function openEditor(config: Partial<Configuration>, enrolledTotal = 3) {
  const stored: Configuration = { id: 7, name: 'Warehouse', kioskMode: false, extensions: {}, ...config };
  const puts: Record<string, unknown>[] = [];
  stubApi((url, init) => {
    const p = new URL(url, 'http://console').pathname.replace('/rest', '');
    if (p === '/private/configurations' && init?.method === 'PUT') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>;
      puts.push(body);
      return { ...stored, ...body };
    }
    if (p === '/private/configurations/search') return [stored];
    if (p === `/private/configurations/${stored.id}`) return stored;
    if (p === `/private/configurations/applications/${stored.id}`) return [];
    if (p.startsWith('/private/applications/search')) return [];
    if (p === '/private/agent/v1/configurations/syncSummary') {
      return [
        {
          configurationId: stored.id,
          total: enrolledTotal,
          inSync: enrolledTotal,
          outOfSync: 0,
          unsupported: 0,
          neverSeen: 0,
        },
      ];
    }
    return null;
  });
  renderInConsole(<AppRoutes />, { path: `/configurations/${stored.id}#network`, user: ROLES.superAdmin });
  return { puts };
}

describe('ConnectivityScheduleControls', () => {
  it('renders daytime schedule with 1 timeline segment, tabular duration, Active badge, and no interval or jitter knobs', () => {
    const draft = { window: { days: [1, 2, 3, 4, 5], startMinute: 7 * 60 + 15, endMinute: 15 * 60 + 45 } };
    render(
      <ConnectivityScheduleControls
        value={draft}
        rawValue={draft}
        changed={false}
        readOnly={false}
        isNew={false}
        enrolledCount={4}
        onChange={() => undefined}
      />,
    );

    expect(screen.getByText('Active')).toBeTruthy();
    expect(screen.getByTestId('schedule-duration').textContent).toBe('8h 30m active · 15h 30m quiet');
    expect(screen.getAllByTestId('schedule-timeline-segment')).toHaveLength(1);
    expect(screen.queryByText(/Overnight/)).toBeNull();
    // V1 locked cuts: NO interval selector and NO jitter knob.
    expect(screen.queryByLabelText(/interval/i)).toBeNull();
    expect(screen.queryByLabelText(/jitter/i)).toBeNull();
    expect(screen.getByText(/stagger wake-up over 0–5 minutes/)).toBeTruthy();
    expect(screen.getByText(/after boot or 24 hours since the last successful server contact/)).toBeTruthy();
  });

  it('renders overnight window (22:00–06:00) with 2 split timeline segments and Overnight badge', () => {
    const draft = { window: { days: [1, 2, 3, 4, 5], startMinute: 22 * 60, endMinute: 6 * 60 } };
    render(
      <ConnectivityScheduleControls
        value={draft}
        rawValue={draft}
        changed={true}
        readOnly={false}
        isNew={false}
        enrolledCount={4}
        onChange={() => undefined}
      />,
    );

    expect(screen.getByText('Overnight (crosses midnight)')).toBeTruthy();
    expect(screen.getAllByTestId('schedule-timeline-segment')).toHaveLength(2);
    expect(screen.getByTestId('schedule-duration').textContent).toBe('8h active · 16h quiet');
    // Enrolled device warning appears when changed on a config with enrolled devices
    expect(screen.getByText(/4 enrolled devices use this configuration/)).toBeTruthy();
  });

  it('hides the Active badge and shows an inline alert when days are empty or duration is invalid', () => {
    const noDays = { window: { days: [], startMinute: 7 * 60 + 15, endMinute: 15 * 60 + 45 } };
    const { rerender } = render(
      <ConnectivityScheduleControls
        value={noDays}
        rawValue={noDays}
        changed={true}
        readOnly={false}
        isNew={false}
        enrolledCount={4}
        onChange={() => undefined}
      />,
    );

    expect(screen.queryByText('Active')).toBeNull();
    expect(screen.getByRole('alert').textContent).toContain('Select at least one day of the week.');

    const tooShort = { window: { days: [1], startMinute: 8 * 60, endMinute: 8 * 60 + 30 } };
    rerender(
      <ConnectivityScheduleControls
        value={tooShort}
        rawValue={tooShort}
        changed={true}
        readOnly={false}
        isNew={false}
        enrolledCount={4}
        onChange={() => undefined}
      />,
    );
    expect(screen.queryByText('Active')).toBeNull();
    expect(screen.getByRole('alert').textContent).toContain('at least 1 hour and quiet for at least 1 hour');
  });

  it('enforces forced-colors active/focus distinctness, >=44px mobile touch targets, and zero hardcoded colors in CSS', () => {
    const css = readFileSync(resolve(import.meta.dirname, 'ConnectivityScheduleControls.css'), 'utf8');
    const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, '');
    // Zero hex or rgb/rgba literals
    expect(withoutComments).not.toMatch(/#[0-9a-fA-F]{3,8}\b/);
    expect(withoutComments).not.toMatch(/\brgba?\s*\(/i);
    // Touch target >= 44px via var(--touch) on narrow/coarse screens
    expect(css).toContain('min-width: var(--touch);');
    expect(css).toContain('min-height: var(--touch);');
    // Forced-colors active state uses Highlight while :focus-visible uses CanvasText outer outline
    expect(css).toContain('@media (forced-colors: active)');
    expect(css).toMatch(/\.v2-sched-day\.is-selected\s*\{[^}]*Highlight/);
    expect(css).toMatch(/\.v2-sched-day:focus-visible\s*\{[^}]*outline:[^;]*CanvasText/);
  });
});

describe('ConfigEditorPage connectivity schedule integration', () => {
  it('blocks Save on invalid schedule, hides Active badge, and sends sorted days when valid', async () => {
    const { puts } = openEditor({
      id: 7,
      name: 'Warehouse',
      policies: {
        checkInSchedule: { window: { days: [1], startMinute: 8 * 60, endMinute: 16 * 60 } },
      },
    });

    const netHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const netSection = within(netHeading.closest('section')!);
    expect(netSection.getByText('Active')).toBeTruthy();

    // Unselect Monday -> 0 days selected -> invalid: Active badge disappears and Save is blocked.
    fireEvent.click(netSection.getByRole('button', { name: 'Monday' }));
    expect(netSection.queryByText('Active')).toBeNull();
    expect(netSection.getByRole('alert').textContent).toContain('Select at least one day of the week.');

    const saveBar = screen.getByRole('region', { name: 'Unsaved changes' });
    const saveBtn = within(saveBar).getByRole<HTMLButtonElement>('button', { name: 'Save and apply' });
    fireEvent.click(saveBtn);
    await settled();
    expect(puts).toHaveLength(0);

    // Select Friday then Tuesday -> valid, Active badge returns, Save sends sorted days [2, 5].
    fireEvent.click(netSection.getByRole('button', { name: 'Friday' }));
    fireEvent.click(netSection.getByRole('button', { name: 'Tuesday' }));
    expect(netSection.getByText('Active')).toBeTruthy();

    fireEvent.click(within(screen.getByRole('region', { name: 'Unsaved changes' })).getByRole('button', { name: 'Save and apply' }));
    await waitFor(() => expect(puts).toHaveLength(1));
    expect((puts[0].policies as Record<string, unknown>).checkInSchedule).toEqual({
      window: { days: [2, 5], startMinute: 8 * 60, endMinute: 16 * 60 },
    });
    await settled();
  });

  it('sends policies: {} (never omitting policies) when clearing checkInSchedule removes the last policy key (M3)', async () => {
    const { puts } = openEditor({
      id: 7,
      name: 'Warehouse',
      policies: {
        checkInSchedule: { window: { days: [1, 2, 3, 4, 5], startMinute: 435, endMinute: 945 } },
      },
    });

    const netHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const netSection = within(netHeading.closest('section')!);
    fireEvent.click(netSection.getByRole('button', { name: 'Clear schedule' }));

    const saveBar = screen.getByRole('region', { name: 'Unsaved changes' });
    fireEvent.click(within(saveBar).getByRole('button', { name: 'Save and apply' }));

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(Object.prototype.hasOwnProperty.call(puts[0], 'policies')).toBe(true);
    expect(puts[0].policies).toEqual({});
    await settled();
  });

  it('surfaces a malformed stored schedule (policies.checkInSchedule: 42) with alert, Invalid nav badge, and one-click Clear/Replace recovery', async () => {
    const { puts } = openEditor({
      id: 7,
      name: 'Warehouse',
      policies: {
        checkInSchedule: 42 as unknown as Record<string, unknown>,
      },
    });

    const netHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const netSection = within(netHeading.closest('section')!);

    // Malformed alert renders, Active badge stays hidden, and Network nav shows Invalid.
    const malformedAlert = netSection.getByTestId('connectivity-schedule-malformed');
    expect(within(malformedAlert).getByRole('alert').textContent).toContain('malformed');
    expect(netSection.queryByText('Active')).toBeNull();
    const nav = screen.getByRole('navigation', { name: 'Sections' });
    expect(within(nav).getByText('Invalid')).toBeTruthy();

    // Unrelated edit (renaming configuration on Identity tab) is blocked until malformed schedule is cleared or replaced.
    fireEvent.click(within(nav).getByRole('link', { name: /^Identity/ }));
    const nameInput = screen.getByRole('textbox', { name: /^Name$/i });
    fireEvent.change(nameInput, { target: { value: 'Warehouse West' } });
    fireEvent.click(within(screen.getByRole('region', { name: 'Unsaved changes' })).getByRole('button', { name: 'Save and apply' }));
    await settled();
    expect(puts).toHaveLength(0);
    // Validation auto-switched back to the Network tab so the malformed recovery alert is visible right away.
    expect(netSection.getByTestId('connectivity-schedule-malformed')).toBeTruthy();

    // One-click Clear schedule removes the malformed key, hides the alert, and unlocks Save with policies: {}.
    fireEvent.click(within(malformedAlert).getByRole('button', { name: 'Clear schedule' }));
    expect(netSection.queryByTestId('connectivity-schedule-malformed')).toBeNull();
    fireEvent.click(within(screen.getByRole('region', { name: 'Unsaved changes' })).getByRole('button', { name: 'Save and apply' }));

    await waitFor(() => expect(puts).toHaveLength(1));
    expect(puts[0].name).toBe('Warehouse West');
    expect(Object.prototype.hasOwnProperty.call(puts[0], 'policies')).toBe(true);
    expect(puts[0].policies).toEqual({});
    await settled();
  });

  it('replaces a malformed stored schedule with the default schedule in one click and saves valid canonical output', async () => {
    const { puts } = openEditor({
      id: 7,
      name: 'Warehouse',
      policies: {
        checkInSchedule: { window: 123 } as unknown as Record<string, unknown>,
      },
    });

    const netHeading = await screen.findByRole('heading', { name: 'Network', level: 2 });
    await settled();
    const netSection = within(netHeading.closest('section')!);
    const malformedAlert = netSection.getByTestId('connectivity-schedule-malformed');
    fireEvent.click(within(malformedAlert).getByRole('button', { name: 'Replace with default schedule' }));

    expect(netSection.queryByTestId('connectivity-schedule-malformed')).toBeNull();
    expect(netSection.getByText('Active')).toBeTruthy();

    fireEvent.click(within(screen.getByRole('region', { name: 'Unsaved changes' })).getByRole('button', { name: 'Save and apply' }));
    await waitFor(() => expect(puts).toHaveLength(1));
    expect((puts[0].policies as Record<string, unknown>).checkInSchedule).toEqual({
      window: { days: [1, 2, 3, 4, 5], startMinute: 435, endMinute: 945 },
    });
    await settled();
  });
});
