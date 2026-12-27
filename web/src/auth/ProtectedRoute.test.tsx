import { act, fireEvent, screen } from '@testing-library/react';
import { useEffect } from 'react';
import { Route, Routes, useLocation } from 'react-router';
import { describe, expect, it } from 'vitest';
import type { AuthUser } from '../api/auth';
import { apiClient } from '../api/client';
import { renderInConsole, ROLES, settled, stubApi } from '../test/console';
import { useAuth } from './AuthContext';
import { ProtectedRoute } from './ProtectedRoute';

const KEY = 'hmdm.admin.user';

function otherTabWrites(value: AuthUser) {
  localStorage.setItem(KEY, JSON.stringify(value));
  window.dispatchEvent(new StorageEvent('storage', { key: KEY, newValue: JSON.stringify(value) }));
}

function SignOutButton() {
  const { signOut } = useAuth();
  return <button onClick={() => void signOut()}>Sign out</button>;
}

function LoginLocation() {
  const { pathname, search } = useLocation();
  return <output>{pathname + search}</output>;
}

const GATED_DEVICE = '/devices/WH-12?tab=control#configuration';

function renderProtectedDevice(user: AuthUser | null) {
  renderInConsole(
    <Routes>
      <Route path="/login" element={<LoginLocation />} />
      <Route element={<ProtectedRoute />}>
        <Route path="/devices/:id" element={<SignOutButton />} />
      </Route>
    </Routes>,
    { user, path: GATED_DEVICE },
  );
}

describe('ProtectedRoute: sign-in redirects', () => {
  it('drops the previous device URL on explicit sign-out', async () => {
    stubApi((path) => path.endsWith('/rest/private/users/current') ? ROLES.admin : null);
    renderProtectedDevice(ROLES.admin);
    fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }));
    expect((await screen.findByRole('status')).textContent).toBe('/login');
    await settled();
  });

  it('drops it too when a poll is refused while the sign-out is still in flight', async () => {
    const api = stubApi((path) => path.endsWith('/rest/private/users/current') ? ROLES.admin : null);
    renderProtectedDevice(ROLES.admin);
    const button = await screen.findByRole('button', { name: 'Sign out' });
    await settled();
    let answerSignOut!: () => void;
    api.mockImplementationOnce(() => new Promise((r) => {
      answerSignOut = () => r(new Response(null, { status: 200 }));
    }));
    fireEvent.click(button);
    // The server has already ended the session, so a poll still out is refused before the sign-out answers.
    api.mockResolvedValueOnce(new Response(null, { status: 401 }));
    await act(() => apiClient.get('/private/devices/1').catch(() => undefined));
    act(() => answerSignOut());
    expect((await screen.findByRole('status')).textContent).toBe('/login');
    await settled();
  });

  it('retains a protected deep link on session expiry', async () => {
    stubApi().mockResolvedValueOnce(new Response(null, { status: 401 }));
    renderProtectedDevice(ROLES.admin);
    expect((await screen.findByRole('status')).textContent).toBe(`/login?from=${encodeURIComponent(GATED_DEVICE)}`);
    await settled();
  });
});

/** A page that counts its mounts, as a page's loading effect would run. */
function mountCounter() {
  const mounts: number[] = [];
  function Page() {
    useEffect(() => {
      mounts.push(mounts.length + 1);
    }, []);
    const permissions = useAuth().user?.userRole?.permissions?.map((p) => p.name).join(',');
    return <p data-permissions={permissions}>device page</p>;
  }
  const ui = (
    <Routes>
      <Route element={<ProtectedRoute />}>
        <Route path="/devices/:id" element={<Page />} />
      </Route>
    </Routes>
  );
  return { mounts, ui };
}

describe('ProtectedRoute: another tab changes the account', () => {
  it('mounts the pages afresh when another tab signs in as someone else', async () => {
    stubApi((path) => (path.endsWith('/rest/private/users/current') ? ROLES.admin : null));
    const { mounts, ui } = mountCounter();
    renderInConsole(ui, { user: ROLES.admin, path: '/devices/WH-12' });
    await screen.findByText('device page');
    await settled();
    expect(mounts).toHaveLength(1);

    act(() => otherTabWrites(ROLES.observer));
    screen.getByText('device page');
    expect(mounts).toHaveLength(2);
    // The new account's role refresh mounts nothing more.
    await settled();
    expect(mounts).toHaveLength(2);
  });

  it('keeps the pages mounted when only the role changes', async () => {
    stubApi((path) => (path.endsWith('/rest/private/users/current') ? ROLES.observer : null));
    const { mounts, ui } = mountCounter();
    renderInConsole(ui, { user: ROLES.observer, path: '/devices/WH-12' });
    await screen.findByText('device page');
    await settled();

    const promoted = { ...ROLES.observer, userRole: { ...ROLES.observer.userRole, permissions: [{ name: 'configurations' }] } };
    act(() => otherTabWrites(promoted));
    expect(screen.getByText('device page').dataset.permissions).toBe('configurations');
    expect(mounts).toHaveLength(1);
  });
});
