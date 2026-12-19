import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AppRoutes } from './App';
import demo from './ext/__fixtures__/demo';
import { IconPulse } from './ui/icons';
import { ROLES, registryOf, renderInConsole, settled, stubApi } from './test/console';
import { defineExtension, lazyComponent } from './ext/types';

const fleet = (path: string) => (path.endsWith('/private/devices/search') ? { devices: { totalItemsCount: 248, items: [] } } : null);

function navLinks() {
  const nav = screen.getByRole('navigation', { name: 'Main' });
  return within(nav)
    .getAllByRole('link')
    .slice(1) // the wordmark
    .map((a) => a.textContent);
}

describe('the shell renders core and extension contributions', () => {
  it('shows an extension’s nav item in its ORDER place and its page inside the shell', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { registry: registryOf(demo), path: '/demo' });
    expect(await screen.findByText('Demo page')).toBeTruthy();
    expect(screen.getByText('Signed in as role-1')).toBeTruthy();
    await waitFor(() =>
      expect(navLinks()).toEqual(['Overview', 'Devices248', 'Demo', 'Configurations', 'Apps', 'Enroll', 'Users & roles', 'Settings']),
    );
    expect(screen.getByRole('link', { name: 'Demo' }).className).toContain('is-active');
  });

  it('renders the core sidebar unchanged without extensions: the Devices badge is its badge contribution', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { path: '/demo' });
    await waitFor(() => expect(navLinks()).toEqual(['Overview', 'Devices248', 'Configurations', 'Apps', 'Enroll', 'Users & roles', 'Settings']));
    const devices = screen.getByRole('link', { name: /Devices/ });
    expect(devices.querySelector('.v2-navitem__label')?.textContent).toBe('Devices');
    expect(devices.querySelector('.v2-badge')?.textContent).toBe('248');
    // Items without a badge keep their bare label (no wrapper span), as before.
    expect(screen.getByRole('link', { name: 'Apps' }).querySelector('.v2-navitem__label')).toBeNull();
  });

  it('says an unknown path has no page, inside the shell, with a way home', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { registry: registryOf(demo), path: '/no-such-page' });
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Go to the Overview' }).getAttribute('href')).toBe('/');
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeTruthy();
    await settled();
  });

  it('still moves an old bookmark to its page', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { registry: registryOf(demo), path: '/dashboard' });
    await waitFor(() => expect(screen.getByRole('link', { name: 'Overview' }).className).toContain('is-active'));
    await settled();
  });
});

describe('server plugin gating', () => {
  const plugged = defineExtension({
    id: 'plug',
    apiVersion: 1,
    title: 'Plugged',
    requires: { serverPlugin: 'plug' },
    contributions: [
      { slot: 'route.page', id: 'plug', path: '/plug', component: lazyComponent(async () => ({ Plug: () => <p>Plug page</p> }), 'Plug') },
      { slot: 'nav.item', id: 'plug', order: 1, label: 'Plug', icon: IconPulse, to: '/plug' },
    ],
  });
  const active = (ids: string[]) => (path: string) =>
    path.endsWith('/plugin/main/private/available') ? ids.map((identifier) => ({ identifier })) : fleet(path);

  it('shows neither the page nor "no access" while the active plugins load, then the page', async () => {
    stubApi(active(['plug']));
    renderInConsole(<AppRoutes />, { registry: registryOf(plugged), path: '/plug' });
    expect(screen.queryByText('You don’t have access to this page')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Plug' })).toBeNull();
    expect(await screen.findByText('Plug page')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Plug' })).toBeTruthy();
  });

  it('explains the page when the plugin is not active for the customer', async () => {
    stubApi(active(['other']));
    renderInConsole(<AppRoutes />, { registry: registryOf(plugged), path: '/plug' });
    expect(await screen.findByText('You don’t have access to this page')).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Plug' })).toBeNull();
  });
});

describe('permission gating: the console hides what the role cannot use', () => {
  it('hides from an Observer the core items its role cannot use', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { user: ROLES.observer, registry: registryOf(demo), path: '/demo' });
    await screen.findByText('Demo page');
    await waitFor(() => expect(navLinks()).toEqual(['Overview', 'Devices248', 'Demo', 'Apps', 'Settings']));
  });

  it('explains a page the role cannot use instead of redirecting (core page)', async () => {
    stubApi(fleet);
    renderInConsole(<AppRoutes />, { user: ROLES.observer, path: '/configurations' });
    expect(await screen.findByText('You don’t have access to this page')).toBeTruthy();
    await settled();
  });

  it('never loads a denied page, so none of its requests go out', async () => {
    const fetch = stubApi((path) => (path.endsWith('/configurations/search') ? [] : fleet(path)));
    const pageCalls = () =>
      fetch.mock.calls.map(([input]) => new URL(String(input), 'http://console').pathname).filter((p) => p.includes('/configurations'));
    const { unmount } = renderInConsole(<AppRoutes />, { user: ROLES.observer, path: '/configurations' });
    await screen.findByText('You don’t have access to this page');
    await waitFor(() => expect(navLinks()).toEqual(['Overview', 'Devices248', 'Apps', 'Settings'])); // the shell has loaded
    expect(pageCalls()).toEqual([]);
    unmount();
    localStorage.clear();

    // The check can see them: a role that may open the page loads its list.
    renderInConsole(<AppRoutes />, { user: ROLES.user, path: '/configurations' });
    await waitFor(() => expect(pageCalls()).toContain('/rest/private/configurations/search'));
    await settled();
  });

  it('explains a page the role cannot use (extension page), and shows it to a role that can', async () => {
    stubApi(fleet);
    const { unmount } = renderInConsole(<AppRoutes />, { user: ROLES.user, registry: registryOf(demo), path: '/demo/admin' });
    expect(await screen.findByText('You don’t have access to this page')).toBeTruthy();
    unmount();
    localStorage.clear();

    renderInConsole(<AppRoutes />, { user: ROLES.admin, registry: registryOf(demo), path: '/demo/admin' });
    expect(await screen.findByText('Demo page')).toBeTruthy();
  });
});

describe('moving between pages', () => {
  it('keeps the previous page on screen while the next page’s chunk loads, never an empty page', async () => {
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    const two = defineExtension({
      id: 'two',
      apiVersion: 1,
      title: 'Two pages',
      contributions: [
        { slot: 'route.page', id: 'one', path: '/one', component: lazyComponent(async () => ({ One: () => <h1>Page one</h1> }), 'One') },
        {
          slot: 'route.page',
          id: 'two',
          path: '/two',
          component: lazyComponent(async () => {
            await held;
            return { Two: () => <h1>Page two</h1> };
          }, 'Two'),
        },
        { slot: 'nav.item', id: 'two', order: 1, label: 'Two', icon: IconPulse, to: '/two' },
      ],
    });
    stubApi(fleet);
    const { container } = renderInConsole(<AppRoutes />, { registry: registryOf(two), path: '/one' });
    expect(await screen.findByRole('heading', { name: 'Page one' })).toBeTruthy();
    await settled();

    // Every DOM change from the click on: the page area is never left empty.
    const empty: string[] = [];
    const watch = new MutationObserver(() => {
      const route = container.querySelector('.v2-route');
      if (!route?.textContent) empty.push(route ? 'empty .v2-route' : 'no .v2-route');
    });
    watch.observe(container, { childList: true, subtree: true, characterData: true });
    fireEvent.click(screen.getByRole('link', { name: 'Two' }));
    await act(() => new Promise((r) => setTimeout(r, 50)));
    expect(screen.getByRole('heading', { name: 'Page one' })).toBeTruthy();

    release();
    expect(await screen.findByRole('heading', { name: 'Page two' })).toBeTruthy();
    watch.disconnect();
    expect(empty).toEqual([]);
    expect(screen.queryByRole('heading', { name: 'Page one' })).toBeNull();
    await settled();
  });
});
