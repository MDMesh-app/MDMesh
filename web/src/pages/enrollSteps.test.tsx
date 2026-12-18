// Enroll's two cards say which step they are on a wide screen. On a phone the QR card comes first, so neither says.
import { screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { MOBILE_QUERY } from '../ui/useMediaQuery';

const LOAD = { timeout: 10_000 };
const REAL_MATCH_MEDIA = Object.getOwnPropertyDescriptor(window, 'matchMedia')!;

afterEach(() => Object.defineProperty(window, 'matchMedia', REAL_MATCH_MEDIA));

async function openEnroll() {
  stubApi((path: string, init?: RequestInit): unknown => {
    const p = new URL(path, 'http://console').pathname.replace('/rest/private', '');
    if (p === '/configurations/search') return [];
    if (p === '/agent/v1/token' && init?.method === 'POST') return { token: 'tok-1', expiresAt: Date.now() + 3600_000 };
    return null;
  });
  renderInConsole(<AppRoutes />, { path: '/enroll' });
  const main = within(await screen.findByRole('main', undefined, LOAD));
  await main.findByRole('heading', { name: 'Enroll the device' }, LOAD);
  return main;
}

describe('Enroll: step eyebrows', () => {
  it('says "Step 1 of 2" and "Step 2 of 2" above the cards, in order', async () => {
    const main = await openEnroll();
    const steps = main.getAllByText(/^Step \d of 2$/).map((el) => el.textContent);
    expect(steps).toEqual(['Step 1 of 2', 'Step 2 of 2']);
    await settled();
  });

  it('shows no step numbers on a phone, where the QR card comes first', async () => {
    const real = REAL_MATCH_MEDIA.value as typeof window.matchMedia;
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      value: (q: string) => (q === MOBILE_QUERY ? { ...real(q), matches: true } : real(q)),
    });
    const main = await openEnroll();
    expect(main.queryByText(/^Step \d of 2$/)).toBeNull();
    await settled();
  });
});
