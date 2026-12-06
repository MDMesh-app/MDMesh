import { fireEvent, screen, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';

const platform = { ...ROLES.superAdmin, serviceMode: true, platformOnly: true };
const operations = /\/(devices|configurations|applications|summary|agent\/v1)(\/|\?|$)/;

function open(path: string, reloadAuthorization = false) {
  const fetch = stubApi((url) => {
    if (url.endsWith('/users/current')) return platform;
    if (url.endsWith('/service/customers/profile')) return { profile: 'service-provider', platformDeviceCount: 0 };
    if (url.endsWith('/service/customers')) return [
      { id: 7, name: 'First family', serviceStatus: 'active', deviceCount: 2 },
      { id: 8, name: 'Second family', serviceStatus: 'suspended', deviceCount: 1 },
    ];
    if (url.endsWith('/users/management')) return { users: true, roles: false };
    if (url.endsWith('/users/all')) return [];
    if (url.endsWith('/users/roles')) return [{ id: 1, name: 'Superadmin' }];
    return null;
  });
  renderInConsole(<AppRoutes />, {
    path, user: reloadAuthorization ? { ...platform, platformOnly: undefined } : platform,
  });
  return fetch;
}

it('shows a platform overview, with only platform navigation and no fleet requests', async () => {
  const fetch = open('/', true);
  expect(await screen.findByText('Enrolled devices across customers')).toBeTruthy();
  expect(screen.getByText('Active customers')).toBeTruthy();
  expect(screen.getByText('Suspended customers')).toBeTruthy();
  const nav = within(screen.getByRole('navigation', { name: 'Main' }));
  for (const title of ['Overview', 'Customers', 'Settings']) expect(nav.getByRole('link', { name: title })).toBeTruthy();
  for (const title of ['Devices', 'Configurations', 'Enroll', 'Apps']) expect(nav.queryByRole('link', { name: title })).toBeNull();
  await settled();
  expect(fetch.mock.calls.some(([url]) => operations.test(String(url)))).toBe(false);
});

it.each(['/devices', '/devices/old-device', '/configurations', '/configurations/3', '/configurations/new', '/apps', '/enroll'])(
  'denies %s before any operational requests start',
  async (path) => {
    const fetch = open(path);
    expect(await screen.findByText('You don’t have access to this page')).toBeTruthy();
    await settled();
    expect(fetch.mock.calls.some(([url]) => operations.test(String(url)))).toBe(false);
  },
);

it('keeps platform account and update settings without presenting enrollment or agent rollout', async () => {
  const fetch = open('/settings');
  expect(await screen.findByRole('heading', { name: 'Operating profile' })).toBeTruthy();
  const nav = within(screen.getByRole('navigation', { name: 'Settings sections' }));
  expect(nav.getByRole('link', { name: 'Updates' })).toBeTruthy();
  expect(nav.queryByRole('link', { name: 'Enrollment' })).toBeNull();
  expect(nav.queryByRole('link', { name: 'Agent rollout' })).toBeNull();
  fireEvent.click(await screen.findByRole('button', { name: 'New user' }));
  const dialog = within(await screen.findByRole('dialog'));
  expect(await dialog.findByRole('textbox', { name: 'Login' })).toBeTruthy();
  expect(dialog.queryByText('Device groups')).toBeNull();
  await settled();
  expect(fetch.mock.calls.some(([url]) => operations.test(String(url)))).toBe(false);
});
