import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  AUTH_VERSION_V1,
  AUTH_VERSION_V2,
  changeOwnPassword,
  fetchAuthOptions,
  getNegotiatedAuthVersion,
  hashPassword,
  login,
  resetAuthVersionForTests,
  submitForcedPasswordReset,
} from './auth';
import { deleteUser, saveUser, type ManagedUser } from './users';

function stubFetch(data: unknown = null) {
  const fetch = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
    new Response(JSON.stringify({ status: 'OK', message: null, data }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    }),
  );
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

const sampleUser: ManagedUser = {
  id: 8,
  login: 'op',
  name: 'Operator',
  email: 'op@example.org',
  userRole: { id: 2, name: 'Operators', permissions: [] },
  allDevicesAvailable: true,
  allConfigAvailable: true,
  groups: [],
  configurations: [],
};

function lastBody(fetch: ReturnType<typeof stubFetch>) {
  const [, init] = fetch.mock.calls[fetch.mock.calls.length - 1];
  return JSON.parse(String(init?.body));
}

afterEach(() => {
  vi.unstubAllGlobals();
  resetAuthVersionForTests();
});

describe('Auth v2 wire negotiation', () => {
  it('defaults to Auth v2 and sends raw passwords without MD5 across all auth/user calls', async () => {
    expect(getNegotiatedAuthVersion()).toBe(AUTH_VERSION_V2);

    const fetch = stubFetch({ id: 1, login: 'admin' });
    await login('admin', 'secret-pass');
    expect(lastBody(fetch)).toEqual({
      login: 'admin',
      password: 'secret-pass',
      authVersion: AUTH_VERSION_V2,
    });

    await submitForcedPasswordReset('tok-1', 'fresh-secret');
    expect(lastBody(fetch)).toEqual({
      passwordResetToken: 'tok-1',
      newPassword: 'fresh-secret',
      authVersion: AUTH_VERSION_V2,
    });

    await changeOwnPassword({ id: 1, login: 'admin' }, 'old-secret', 'new-secret');
    expect(lastBody(fetch)).toEqual({
      id: 1,
      login: 'admin',
      oldPassword: 'old-secret',
      newPassword: 'new-secret',
      authVersion: AUTH_VERSION_V2,
    });

    await saveUser({ ...sampleUser, id: undefined }, 'op-password', 'admin-password');
    expect(lastBody(fetch)).toMatchObject({
      login: 'op',
      newPassword: 'op-password',
      oldPassword: 'admin-password',
      authVersion: AUTH_VERSION_V2,
    });

    await deleteUser(8, 'admin-password');
    expect(lastBody(fetch)).toEqual({
      oldPassword: 'admin-password',
      authVersion: AUTH_VERSION_V2,
    });
  });

  it('omits authVersion on plain user edits that carry no password fields', async () => {
    const fetch = stubFetch();
    await saveUser(sampleUser, '');
    const sent = lastBody(fetch);
    expect(sent).not.toHaveProperty('authVersion');
    expect(sent).not.toHaveProperty('newPassword');
    expect(sent).not.toHaveProperty('oldPassword');
  });

  it('stays on Auth v2 when /public/auth/options advertises authVersion: 2', async () => {
    const fetch = stubFetch({ signup: false, recover: true, https: true, authVersion: 2 });
    const opts = await fetchAuthOptions();
    expect(opts.authVersion).toBe(2);
    expect(getNegotiatedAuthVersion()).toBe(AUTH_VERSION_V2);

    await login('admin', 'secret-pass');
    expect(lastBody(fetch)).toEqual({
      login: 'admin',
      password: 'secret-pass',
      authVersion: 2,
    });
  });

  it('falls back to legacy v1 MD5 when /public/auth/options omits authVersion, and upgrades back on v2', async () => {
    const fetch = stubFetch({ signup: false, recover: false, https: false });
    await fetchAuthOptions();
    expect(getNegotiatedAuthVersion()).toBe(AUTH_VERSION_V1);

    await login('admin', 'password');
    expect(lastBody(fetch)).toEqual({
      login: 'admin',
      password: hashPassword('password'),
    });

    await changeOwnPassword({ id: 1, login: 'admin' }, 'password', 'new-pass');
    expect(lastBody(fetch)).toEqual({
      id: 1,
      login: 'admin',
      oldPassword: hashPassword('password'),
      newPassword: hashPassword('new-pass'),
    });

    await deleteUser(8, 'password');
    expect(lastBody(fetch)).toEqual({
      oldPassword: hashPassword('password'),
    });

    // Once the server is upgraded and advertises authVersion: 2, negotiation switches back to v2
    stubFetch({ signup: false, recover: false, https: true, authVersion: 2 });
    await fetchAuthOptions();
    expect(getNegotiatedAuthVersion()).toBe(AUTH_VERSION_V2);
  });
});
