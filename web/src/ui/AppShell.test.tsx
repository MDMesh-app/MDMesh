// The signed-in shell: a navigation puts focus on the new page's heading, and keeps it on the heading the page shows
// until the user moves it; the phone drawer has a close button a keyboard or screen reader can reach. Rendered
// through the real routes against a stubbed API. A page change drops the least height a press gave the last page.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, settled, stubApi } from '../test/console';
import { keepInPlace } from './keepInPlace';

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

describe('the page floor', () => {
  it('goes on a page change', async () => {
    empty();
    vi.spyOn(window, 'innerHeight', 'get').mockReturnValue(900);
    vi.spyOn(window, 'scrollY', 'get').mockReturnValue(1000);
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    const heading = await screen.findByRole('heading', { level: 1, name: 'Configurations' });
    await settled();
    const floor = () => document.querySelector<HTMLElement>('.v2-shell')!.style.getPropertyValue('--shell-floor');

    keepInPlace(heading); // a press near the end of a scrolled page
    expect(floor()).toBe('1900px');

    fireEvent.click(within(screen.getByRole('navigation', { name: 'Main' })).getByRole('link', { name: /^Devices/ }));
    await screen.findByRole('heading', { level: 1, name: 'Devices' });
    expect(floor()).toBe('');
    await settled();
  });
});

describe('a page whose heading is replaced as it loads', () => {
  const WAREHOUSE = { id: 7, name: 'Warehouse', kioskMode: false };

  /**
   * From Configurations to Warehouse's editor, with the configuration's answer held: the editor shows a placeholder
   * heading and focus goes to it. Returns that heading and `load`, which answers and waits until the editor has
   * replaced it with Warehouse's.
   */
  async function arrive() {
    let answer = () => {};
    const held = new Promise<void>((r) => (answer = r));
    const fetch = stubApi((path) => {
      const p = new URL(path, 'http://console').pathname.replace('/rest', '');
      if (p === '/private/configurations/search' || p === '/private/configurations/list') return [WAREHOUSE];
      if (p === '/private/configurations/7') return { ...WAREHOUSE, extensions: {} };
      return /\/configurations|\/applications/.test(p) ? [] : null;
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/private/configurations/7')) await held;
      return base(input, init);
    });
    renderInConsole(<AppRoutes />, { path: '/configurations' });
    fireEvent.click(await screen.findByRole('link', { name: 'Warehouse' }));
    await waitFor(() => expect(document.activeElement?.tagName).toBe('H1'));
    const heading = document.activeElement as HTMLElement;
    const load = async () => {
      answer();
      // hidden: a dialog open over the page hides it from the accessibility tree.
      await screen.findByRole('heading', { level: 1, name: 'Warehouse', hidden: true });
      await settled();
      expect(heading.isConnected).toBe(false);
    };
    return { heading, load };
  }

  it('leaves focus on the control the user moved it to', async () => {
    const { load } = await arrive();
    const link = within(screen.getByRole('navigation', { name: 'Main' })).getByRole('link', { name: /^Devices/ });
    link.focus();
    await load();
    expect(document.activeElement).toBe(link);
  });

  it('leaves focus alone once the pointer goes down', async () => {
    const { heading, load } = await arrive();
    // A press on text that takes no focus: the browser moves focus to the body.
    fireEvent.pointerDown(heading);
    heading.blur();
    await load();
    expect(document.activeElement).toBe(document.body);
  });

  it('leaves focus in a dialog that opened meanwhile', async () => {
    const { load } = await arrive();
    fireEvent.click(screen.getByRole('button', { name: /^Account/ }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Change password/ }));
    const dialog = await screen.findByRole('dialog', { name: /Change password/ });
    await waitFor(() => expect(dialog.contains(document.activeElement)).toBe(true));
    // The dialog's focus trap would keep focus in, so what counts is that nothing tried to take it out.
    const focus = vi.spyOn(HTMLElement.prototype, 'focus');
    await load();
    expect(focus.mock.contexts.filter((el) => !dialog.contains(el as Node))).toEqual([]);
    expect(dialog.contains(document.activeElement)).toBe(true);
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
