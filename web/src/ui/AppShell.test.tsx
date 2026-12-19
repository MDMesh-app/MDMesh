// The signed-in shell: a navigation puts focus on the new page's heading, and the phone drawer has a close button a
// keyboard or screen reader can reach. Rendered through the real routes against a stubbed API.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';

/** An empty server: no configurations, no devices. */
const empty = () =>
  stubApi((path) => (path.endsWith('/devices/search') ? { devices: { items: [], totalItemsCount: 0 } } : /\/configurations/.test(path) ? [] : null));

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

describe('a navigation', () => {
  it('moves focus to the new page’s heading, and leaves the first page’s alone', async () => {
    empty();
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    await screen.findByRole('heading', { level: 1, name: 'Configurations' });
    await settled();
    expect(document.activeElement).toBe(document.body);

    const nav = screen.getByRole('navigation', { name: 'Main' });
    const link = within(nav).getByRole('link', { name: /^Devices/ });
    link.focus();
    fireEvent.click(link);
    const heading = await screen.findByRole('heading', { level: 1, name: 'Devices' });
    await waitFor(() => expect(document.activeElement).toBe(heading));
    await settled();
  });
});

describe('the phone drawer', () => {
  it('has a Close navigation button outside the inert page, which closes it and gives focus back to the menu', async () => {
    // A 390px screen: every max-width query of 390 or more matches.
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) =>
        ({
          matches: Number(/max-width: (\d+)px/.exec(q)?.[1] ?? 0) >= 390,
          media: q,
          addEventListener() {},
          removeEventListener() {},
        }) as unknown as MediaQueryList,
    );
    empty();
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    const menu = await screen.findByRole('button', { name: 'Open navigation' });
    await settled();
    fireEvent.click(menu);

    // Opening puts focus on the drawer's first link; the close button is one Shift+Tab before it.
    const nav = screen.getByRole('navigation', { name: 'Main' });
    await waitFor(() => expect(document.activeElement).toBe(within(nav).getAllByRole('link')[0]));
    const close = screen
      .getAllByRole('button', { name: 'Close navigation' })
      .filter((b) => !b.closest('[inert]'));
    expect(close).toHaveLength(1);
    expect(close[0].compareDocumentPosition(nav) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();

    fireEvent.click(close[0]);
    await waitFor(() => expect(document.activeElement).toBe(menu));
    expect(menu.getAttribute('aria-expanded')).toBe('false');
    await settled();
  });
});
