import { fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it } from 'vitest';
import { AppRoutes } from '../App';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';

const customer = { ...ROLES.admin, serviceMode: true, deploymentAdmin: false };
const configurations = [{ id: 1, name: 'Other configuration' }, { id: 2, name: 'Family configuration' }];

function open(path: string, defaultId: number, user = customer) {
  localStorage.setItem('mdmesh-default-config', '1');
  const fetch = stubApi((url) => {
    if (url.endsWith('/users/current')) return user;
    if (url.endsWith('/configurations/search')) return configurations;
    if (url.endsWith('/private/settings')) return { newDeviceConfigurationId: defaultId };
    if (url.endsWith('/agent/v1/token')) return { token: 'example', maxUses: 1 };
    return null;
  });
  renderInConsole(<AppRoutes />, { user, path });
  return fetch;
}

it('preselects the tenant default and mints a bound token without offering the server default', async () => {
  const fetch = open('/enroll', 2);
  const picker = await screen.findByRole('combobox', { name: 'Configuration' });
  await waitFor(() => expect(picker.getAttribute('data-value')).toBe('2'));
  await waitFor(() => expect(fetch.mock.calls.some(([url, init]) =>
    String(url).endsWith('/agent/v1/token') && JSON.parse(String(init?.body)).configurationId === 2)).toBe(true));
  fireEvent.click(picker);
  expect(await screen.findByRole('option', { name: 'Family configuration (default)' })).toBeTruthy();
  expect(screen.queryByRole('option', { name: 'Use the server default' })).toBeNull();
});

it('asks for a configuration before minting if the customer default is outside the accessible list', async () => {
  const fetch = open('/enroll', 999);
  expect(await screen.findByText('Choose a configuration')).toBeTruthy();
  expect(screen.getByRole('combobox', { name: 'Configuration' }).getAttribute('data-value')).toBe('');
  await settled();
  expect(fetch.mock.calls.some(([url]) => String(url).endsWith('/agent/v1/token'))).toBe(false);
});

it('shows the tenant enrollment default in Settings and hides the operating profile link', async () => {
  open('/settings', 2);
  await waitFor(() =>
    expect(screen.getByRole('combobox', { name: 'Default configuration' }).getAttribute('data-value')).toBe('2'));
  expect(screen.queryByRole('link', { name: 'Operating profile' })).toBeNull();
});

it('hides agent rollout from a Trusted Family customer admin with full device access', async () => {
  const fetch = open('/settings', 2);
  await screen.findByRole('heading', { name: 'Enrollment' });
  await settled();

  expect(screen.queryByRole('link', { name: 'Agent rollout' })).toBeNull();
  expect(screen.queryByRole('heading', { name: 'Agent rollout' })).toBeNull();
  expect(fetch.mock.calls.some(([url]) => String(url).includes('/agent/v1/rollout'))).toBe(false);
});

it('shows agent rollout to a Service Provider customer admin when the server grants it', async () => {
  const operator = { ...customer, customerAgentRolloutAllowed: true };
  const fetch = open('/settings', 2, operator);
  expect(await screen.findByRole('link', { name: 'Agent rollout' })).toBeTruthy();
  expect(await screen.findByRole('heading', { name: 'Agent rollout' })).toBeTruthy();
  await settled();
  expect(fetch.mock.calls.some(([url]) => String(url).endsWith('/agent/v1/rollout/active'))).toBe(true);
});

const operator = { ...ROLES.superAdmin, serviceMode: true };

function openTrusted(path: string, platformDeviceCount = 0) {
  const fetch = stubApi((url, init) => {
    if (url.endsWith('/users/current')) return operator;
    if (url.endsWith('/service/customers/profile')) return { profile: 'trusted-family', platformDeviceCount };
    if (url.endsWith('/service/customers')) return [
      { id: 7, name: 'First family', serviceStatus: 'active' },
      { id: 8, name: 'Second family', serviceStatus: 'active' },
    ];
    if (url.endsWith('/configurations/search')) return [
      { id: 3, name: 'First policy', customerId: 7 },
      { id: 4, name: 'Second policy', customerId: 8 },
      { id: 5, name: 'Platform policy', customerId: 1 },
    ];
    if (url.endsWith('/agent/v1/token')) return { token: 'example', maxUses: 1 };
    if (url.endsWith('/private/configurations') && init?.method === 'PUT') return { id: 11 };
    return null;
  });
  renderInConsole(<AppRoutes />, { user: operator, path });
  return fetch;
}

it('requires a customer and offers only its configurations to the trusted operator', async () => {
  const fetch = openTrusted('/enroll');
  const customerPicker = await screen.findByRole('combobox', { name: 'Customer' });
  await waitFor(() => expect(customerPicker.hasAttribute('disabled')).toBe(false));
  expect(fetch.mock.calls.some(([url]) => String(url).endsWith('/agent/v1/token'))).toBe(false);

  fireEvent.click(customerPicker);
  fireEvent.click(await screen.findByRole('option', { name: 'Second family' }));
  fireEvent.click(screen.getByRole('combobox', { name: 'Configuration' }));
  expect(screen.queryByRole('option', { name: 'Platform policy' })).toBeNull();
  expect(screen.queryByRole('option', { name: 'First policy' })).toBeNull();
  fireEvent.click(await screen.findByRole('option', { name: 'Second policy' }));
  await waitFor(() => expect(fetch.mock.calls.some(([url, init]) =>
    String(url).endsWith('/agent/v1/token') && JSON.parse(String(init?.body)).configurationId === 4)).toBe(true));
  await settled();
});

it('requires an owner before a trusted operator can create a configuration', async () => {
  const fetch = openTrusted('/configurations/new');
  const customerPicker = await screen.findByRole('combobox', { name: 'Customer' });
  const create = screen.getByRole('button', { name: 'Create configuration' });
  expect(create.hasAttribute('disabled')).toBe(true);
  await waitFor(() => expect(customerPicker.hasAttribute('disabled')).toBe(false));
  fireEvent.click(customerPicker);
  fireEvent.click(await screen.findByRole('option', { name: 'First family' }));
  fireEvent.change(screen.getByRole('textbox', { name: 'Name' }), { target: { value: 'First policy' } });
  fireEvent.click(create);
  await waitFor(() => expect(fetch.mock.calls.some(([url, init]) =>
    String(url).endsWith('/private/configurations') && init?.method === 'PUT'
      && JSON.parse(String(init.body)).customerId === 7)).toBe(true));
  await settled();
});

it('blocks promotion review when the server reports platform-owned devices', async () => {
  openTrusted('/settings', 2);
  expect(await screen.findByRole('link', { name: 'Agent rollout' })).toBeTruthy();
  fireEvent.click(await screen.findByRole('button', { name: 'Review promotion' }));
  expect(screen.getByText(/Resolve 2 platform-owned device/)).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Continue to final confirmation' }).hasAttribute('disabled')).toBe(true);
  await settled();
});
