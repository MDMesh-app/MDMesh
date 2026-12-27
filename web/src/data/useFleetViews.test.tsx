import { render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { IntlRoot } from '../i18n/IntlRoot';
import { EMPTY_VIEW_FILTER, sameViewFilter, useFleetViews } from './useFleetViews';

const STORAGE_KEY = 'mdmesh-v2-saved-fleet-views';

afterEach(() => {
  localStorage.removeItem(STORAGE_KEY);
});

function ViewsProbe() {
  const { views } = useFleetViews();
  const custom = views.filter((v) => !v.builtin);
  return (
    <ul>
      {custom.map((v) => (
        <li key={v.id} data-same-empty={String(sameViewFilter(v.filter, EMPTY_VIEW_FILTER))}>
          {v.name}:{v.filter.q}:{v.filter.status}:{v.filter.type}:{String(v.filter.lowBatteryOnly)}
        </li>
      ))}
    </ul>
  );
}

describe('useFleetViews', () => {
  it('coerces corrupted localStorage filter fields so sameViewFilter never throws', () => {
    localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify([
        {
          id: 'custom:bad',
          name: 'Corrupt',
          filter: { q: 123, status: 'bogus', type: 42, configFilter: null, android: {}, lowBatteryOnly: 'yes' },
        },
        {
          id: 'custom:good',
          name: 'Kiosks',
          filter: { q: 'lobby', status: 'offline', type: 'kiosk', configFilter: '4', android: '14', lowBatteryOnly: true },
        },
      ]),
    );

    render(
      <IntlRoot>
        <ViewsProbe />
      </IntlRoot>,
    );

    const items = screen.getAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(items[0].textContent).toBe('Corrupt::all:all:false');
    expect(items[0].getAttribute('data-same-empty')).toBe('true');
    expect(items[1].textContent).toBe('Kiosks:lobby:offline:kiosk:true');
  });
});
