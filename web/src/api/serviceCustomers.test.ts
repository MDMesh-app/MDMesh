import { describe, expect, it } from 'vitest';
import { stubApi } from '../test/console';
import { createServiceCustomer, deleteServiceCustomer, resumeServiceCustomer, suspendServiceCustomer, updateServiceCustomerLimits, updateSharedOperatingProfile } from './serviceCustomers';

const CURRENT_PASSWORD = 'my-own-secret';
const CURRENT_PASSWORD_MD5 = 'CE92A62EEF7AC5BD657D8E82E613F1C7';

function body(fetch: ReturnType<typeof stubApi>, suffix: string, method: string) {
  const call = fetch.mock.calls.find(([url, init]) => String(url).endsWith(suffix) && init?.method === method);
  expect(call).toBeTruthy();
  return JSON.parse(String(call?.[1]?.body));
}

describe('Service customer lifecycle API', () => {
  it('sends the caller password as the legacy wire-compatible MD5 value for every protected action', async () => {
    const fetch = stubApi(() => 'one-time-credential');
    await createServiceCustomer({
      name: 'Addison Family', description: 'test', email: 'parent@example.test', administratorName: 'Parent', oldPassword: CURRENT_PASSWORD,
    });
    await suspendServiceCustomer(7, CURRENT_PASSWORD);
    await resumeServiceCustomer(7, CURRENT_PASSWORD);
    await deleteServiceCustomer(7, CURRENT_PASSWORD, true);
    await updateServiceCustomerLimits(7, { deviceLimit: 2, userLimit: 3, applicationLimit: 4, sizeLimit: 512, oldPassword: CURRENT_PASSWORD });
    await updateSharedOperatingProfile('service-provider', CURRENT_PASSWORD, 'PROMOTE');

    expect(body(fetch, '/private/service/customers', 'POST')).toMatchObject({
      name: 'Addison Family', oldPassword: CURRENT_PASSWORD_MD5,
    });
    expect(body(fetch, '/private/service/customers/7/suspend', 'POST')).toEqual({ oldPassword: CURRENT_PASSWORD_MD5 });
    expect(body(fetch, '/private/service/customers/7/resume', 'POST')).toEqual({ oldPassword: CURRENT_PASSWORD_MD5 });
    expect(body(fetch, '/private/service/customers/7', 'DELETE')).toEqual({
      oldPassword: CURRENT_PASSWORD_MD5, terminateDevices: true,
    });
    expect(body(fetch, '/private/service/customers/7/limits', 'POST')).toEqual({
      deviceLimit: 2, userLimit: 3, applicationLimit: 4, sizeLimit: 512, oldPassword: CURRENT_PASSWORD_MD5,
    });
    expect(body(fetch, '/private/service/customers/profile', 'POST')).toEqual({
      profile: 'service-provider', confirmation: 'PROMOTE', oldPassword: CURRENT_PASSWORD_MD5,
    });
  });
});
