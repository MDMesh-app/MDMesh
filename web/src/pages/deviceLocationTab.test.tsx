// The Location tab (note 10a and the map's key, note 9): no Refresh, the count under the title, the map's tiles
// switched under the range and saved per user, and every fix as text beside the map.
import { cleanup, fireEvent, screen, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { LocationFix } from '../api/deviceLocations';
import { savedViewKey } from '../data/useSavedView';
import { ROLES, renderInConsole } from '../test/console';
import { LocationTab } from './DeviceDetailTabs';

const NOW = Date.now();
const FIXES: LocationFix[] = [
  { id: 3, lat: 37.78, lon: -122.42, accuracy: 18.4, provider: 'gps', capturedAt: NOW - 240_000 },
  { id: 2, lat: 37.77, lon: -122.41, accuracy: 9, capturedAt: NOW - 900_000 },
  { id: 1, lat: 37.76, lon: -122.4, capturedAt: NOW - 1_800_000 },
];
const KEY = savedViewKey(ROLES.admin.id, 'device-location');

function tab(fixes: LocationFix[] | null = FIXES) {
  return renderInConsole(
    <LocationTab fixes={fixes} error={null} doNotTrack={false} onRefresh={() => {}} refreshing={false} range={0} onRangeChange={() => {}} />,
    { user: ROLES.admin },
  );
}
const tiles = () => screen.queryByRole('radiogroup', { name: 'Map tiles' });
const wrap = () => document.querySelector('.v2-locmap-wrap')!;

afterEach(() => {
  cleanup();
  localStorage.clear();
});

describe('Location tab', () => {
  it('has no Refresh, and counts the fixes under its title', () => {
    tab();
    expect(screen.queryByRole('button', { name: /refresh/i })).toBeNull();
    expect(document.querySelector('.v2-cardhead__sub')?.textContent).toMatch(/^3 fixes · latest 4m ago$/);
  });

  it('greys the tiles by default, and keeps Standard for this user once picked', () => {
    tab();
    expect(within(tiles()!).getByRole('radio', { name: 'Muted' }).getAttribute('aria-checked')).toBe('true');
    expect(wrap().classList.contains('v2-locmap-wrap--muted')).toBe(true);

    fireEvent.click(within(tiles()!).getByRole('radio', { name: 'Standard' }));
    expect(wrap().classList.contains('v2-locmap-wrap--muted')).toBe(false);
    expect(JSON.parse(localStorage.getItem(KEY)!)).toEqual({ base: 'standard' });

    cleanup();
    tab();
    expect(within(tiles()!).getByRole('radio', { name: 'Standard' }).getAttribute('aria-checked')).toBe('true');
    expect(wrap().classList.contains('v2-locmap-wrap--muted')).toBe(false);
  });

  it('reads a broken saved look as Muted', () => {
    localStorage.setItem(KEY, '{"base":"satellite"}');
    tab();
    expect(wrap().classList.contains('v2-locmap-wrap--muted')).toBe(true);
  });

  it('lists every fix beside the map, newest first, with its accuracy, source and which end it is', () => {
    tab();
    const list = screen.getByRole('list', { name: 'Locations (3)' });
    const rows = within(list).getAllByRole('listitem').map((li) => li.querySelector('.v2-device-loclist__meta')?.textContent);
    expect(rows).toEqual(['±18 m · gps · Latest', '±9 m', 'Oldest']);
    // It scrolls on a long range, so a keyboard can reach it.
    expect(list.getAttribute('tabindex')).toBe('0');
  });

  it('shows the coordinates of the fix picked in the list, one at a time', () => {
    tab();
    const [latest, , oldest] = within(screen.getByRole('list', { name: 'Locations (3)' })).getAllByRole('button');
    expect(document.body.textContent).not.toContain('37.76000');
    fireEvent.click(oldest);
    expect(oldest.getAttribute('aria-expanded')).toBe('true');
    expect(oldest.closest('li')!.textContent).toContain('Coordinates 37.76000, -122.40000');
    fireEvent.click(latest);
    expect(oldest.closest('li')!.textContent).not.toContain('37.76000');
    expect(latest.closest('li')!.textContent).toContain('37.78000, -122.42000');
    fireEvent.click(latest);
    expect(document.body.textContent).not.toContain('37.78000');
  });

  it('gives the rows one tab stop, and moves between them with the arrow keys, Home and End', () => {
    tab();
    const rows = within(screen.getByRole('list', { name: 'Locations (3)' })).getAllByRole('button');
    const stops = () => rows.map((r) => r.tabIndex);
    expect(stops()).toEqual([0, -1, -1]);
    rows[0].focus();
    const press = (key: string) => fireEvent.keyDown(document.activeElement!, { key });
    press('ArrowDown');
    expect(document.activeElement).toBe(rows[1]);
    expect(stops()).toEqual([-1, 0, -1]);
    press('End');
    expect(document.activeElement).toBe(rows[2]);
    press('ArrowDown');
    expect(document.activeElement).toBe(rows[2]);
    press('Home');
    expect(document.activeElement).toBe(rows[0]);
    press('ArrowUp');
    expect(document.activeElement).toBe(rows[0]);
  });

  it('shows no tiles switch while there is no map', () => {
    tab(null);
    expect(tiles()).toBeNull();
    cleanup();
    tab([]);
    expect(tiles()).toBeNull();
    expect(screen.getByRole('radiogroup', { name: 'Time range' })).toBeTruthy();
  });

  it('passes each time range label’s hour value to onRangeChange', () => {
    const onRangeChange = vi.fn();
    function Harness() {
      const [range, setRange] = useState(0);
      return (
        <LocationTab
          fixes={FIXES}
          error={null}
          doNotTrack={false}
          onRefresh={() => {}}
          refreshing={false}
          range={range}
          onRangeChange={(hours) => {
            onRangeChange(hours);
            setRange(hours);
          }}
        />
      );
    }
    renderInConsole(<Harness />, { user: ROLES.admin });
    const picker = screen.getByRole('radiogroup', { name: 'Time range' });
    const expected: Array<[string, number]> = [
      ['30m', 0.5],
      ['1h', 1],
      ['6h', 6],
      ['12h', 12],
      ['24h', 24],
      ['3d', 72],
      ['7d', 168],
      ['All', 0],
    ];
    expect(within(picker).getAllByRole('radio').map((r) => r.textContent)).toEqual(expected.map(([label]) => label));
    for (const [label, hours] of expected) {
      onRangeChange.mockClear();
      fireEvent.click(within(picker).getByRole('radio', { name: label }));
      expect(onRangeChange).toHaveBeenCalledWith(hours);
    }
  });
});
