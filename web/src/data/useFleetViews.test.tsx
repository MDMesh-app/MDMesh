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
          {v.name}:{v.filter.q}:{v.filter.status}:{v.filter.type}:{v.filter.agentVersion}:{String(v.filter.lowBatteryOnly)}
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
          filter: { q: 123, status: 'bogus', type: 42, configFilter: null, android: {}, agentVersion: 99, lowBatteryOnly: 'yes' },
        },
        {
          id: 'custom:legacy',
          name: 'Legacy',
          filter: { q: '', status: 'all', type: 'all', configFilter: 'all', android: 'all', lowBatteryOnly: false },
        },
        {
          id: 'custom:good',
          name: 'Kiosks',
          filter: { q: 'lobby', status: 'offline', type: 'kiosk', configFilter: '4', android: '14', agentVersion: '0.6.5', lowBatteryOnly: true },
        },
      ]),
    );

    render(
      <IntlRoot>
        <ViewsProbe />
      </IntlRoot>,
    );

    const items = screen.getAllByRole('listitem');
    expect(items).toHaveLength(3);
    expect(items[0].textContent).toBe('Corrupt::all:all:all:false');
    expect(items[0].getAttribute('data-same-empty')).toBe('true');
    expect(items[1].textContent).toBe('Legacy::all:all:all:false');
    expect(items[1].getAttribute('data-same-empty')).toBe('true');
    expect(items[2].textContent).toBe('Kiosks:lobby:offline:kiosk:0.6.5:true');
    expect(sameViewFilter({ ...EMPTY_VIEW_FILTER, agentVersion: '0.6.5' }, EMPTY_VIEW_FILTER)).toBe(false);
    expect(sameViewFilter({ ...EMPTY_VIEW_FILTER, agentVersion: '__none__' }, { ...EMPTY_VIEW_FILTER, agentVersion: '__none__' })).toBe(true);
  });
});
