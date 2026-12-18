// The sign-in, set-password and change-password forms' answers to the server's v0.3.8 and v0.3.9 refusals: the sign-in
// limit (LoginThrottle) says so instead of "Wrong username or password." (the current-password check of a password change
// counts too), and a reset token the server no longer takes (it works once, for 24 hours) sends the flagged session
// back to sign in, which issues a fresh one.
import { act, cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { Navigate, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthUser } from '../api/auth';
import { renderInConsole, settled } from '../test/console';
import { sshTunnel, UNREACHABLE } from './authCommon';
import { ProtectedRoute } from '../auth/ProtectedRoute';
import { LoginPage } from './LoginPage';
import { SetPasswordPage } from './SetPasswordPage';
import { ChangePasswordModal } from './settings/ChangePasswordModal';


/** Every call answers `answer(path)`: an envelope, or an HTTP status with no body. */
function stubServer(answer: (path: string) => { status?: string; message?: string; data?: unknown } | number) {
  const fetch = vi.fn(async (input: RequestInfo | URL) => {
    const a = answer(String(input));
    if (typeof a === 'number') return new Response(null, { status: a });
    return new Response(JSON.stringify({ status: 'OK', message: null, data: null, ...a }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

function signInWith(login: string, password: string) {
  fireEvent.change(screen.getByLabelText('Username'), { target: { value: login } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: password } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.clear();
});

describe('Sign in', () => {
  it('says "Too many failed sign-ins" when the server limits sign-in (error.auth.too.many.attempts)', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? { status: 'ERROR', message: 'error.auth.too.many.attempts' } : {}));
    renderInConsole(<LoginPage />, { user: null, path: '/login' });

    signInWith('admin', 'guess');

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toBe('Too many failed sign-ins. Wait a few minutes, then try again.');
  });

  it('says the same for an HTTP 429', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? 429 : {}));
    renderInConsole(<LoginPage />, { user: null, path: '/login' });

    signInWith('admin', 'guess');

    expect((await screen.findByRole('alert')).textContent).toMatch(/^Too many failed sign-ins\./);
  });

  it('still says "Wrong username or password." for any other refusal', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? { status: 'ERROR', message: null as unknown as string } : {}));
    renderInConsole(<LoginPage />, { user: null, path: '/login' });

    signInWith('admin', 'wrong');

    expect((await screen.findByRole('alert')).textContent).toBe('Wrong username or password.');
  });

  it('keeps the button focusable while signing in, and sends one request however often it is pressed', async () => {
    let answer: (r: Response) => void = () => undefined;
    const fetch = vi.fn(
      (input: RequestInfo | URL) =>
        new Promise<Response>((resolve) => {
          if (String(input).includes('/public/auth/login')) answer = resolve;
          else resolve(new Response(JSON.stringify({ status: 'OK', data: null }), { status: 200 }));
        }),
    );
    vi.stubGlobal('fetch', fetch);
    renderInConsole(<LoginPage />, { user: null, path: '/login' });

    signInWith('admin', 'wrong');
    // A disabled button drops focus to the page, so Tab would start over from the top.
    const button = screen.getByRole('button', { name: 'Signing in…' });
    expect(button.hasAttribute('disabled')).toBe(false);
    expect(button.getAttribute('aria-disabled')).toBe('true');
    fireEvent.click(button);
    fireEvent.click(button);
    const logins = () => fetch.mock.calls.filter(([input]) => String(input).includes('/public/auth/login')).length;
    expect(logins()).toBe(1);

    answer(new Response(JSON.stringify({ status: 'ERROR', message: null }), { status: 200 }));
    expect((await screen.findByRole('alert')).textContent).toBe('Wrong username or password.');
    expect(screen.getByRole('button', { name: 'Sign in' })).toBe(button);
  });
});

/** The footer's connection line: `host · Connected`. */
const connection = () => document.querySelector('.v2-auth-conn')?.textContent;
const LOAD = { timeout: 10_000 };

describe('Sign in: after a failure', () => {
  it('puts focus back in the password, selected, to type it again', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? { status: 'ERROR', message: null as unknown as string } : {}));
    renderInConsole(<LoginPage />, { user: null, path: '/login' });

    signInWith('admin', 'wrong');

    await screen.findByRole('alert');
    const password = screen.getByLabelText('Password') as HTMLInputElement;
    expect(document.activeElement).toBe(password);
    expect([password.selectionStart, password.selectionEnd]).toEqual([0, 'wrong'.length]);
  });

  it('checks the connection again when the server could not be reached', async () => {
    let up = true;
    const fetch = stubServer(() => ({}));
    fetch.mockImplementation(async () => {
      if (!up) throw new TypeError('Failed to fetch');
      return new Response(JSON.stringify({ status: 'OK', message: null, data: null }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    });
    renderInConsole(<LoginPage />, { user: null, path: '/login' });
    await waitFor(() => expect(connection()).toMatch(/ · Connected$/), LOAD);

    up = false;
    signInWith('admin', 'secret');

    expect((await screen.findByRole('alert')).textContent).toBe(UNREACHABLE);
    await waitFor(() => expect(connection()).toMatch(/ · Can’t reach the server$/));
    await settled();
  });
});

describe('Sign in: over plain http', () => {
  /** The page as the console reaches it after a lost session (ProtectedRoute's redirect), on a server whose
   *  options answer `https`. jsdom has no isSecureContext, so each test sets it. */
  function renderAfterLostSession(https: boolean | undefined, secureContext: boolean) {
    vi.stubGlobal('isSecureContext', secureContext);
    const fetch = stubServer((p) => (p.includes('/public/auth/options') ? { data: { recover: false, https } } : {}));
    renderInConsole(
      <Routes>
        <Route path="/" element={<Navigate to="/login" replace state={{ sessionExpired: true }} />} />
        <Route path="/login" element={<LoginPage />} />
      </Routes>,
      { user: null, path: '/' },
    );
    return fetch;
  }

  it('explains that sign-in needs https or an SSH tunnel, instead of "Your session expired"', async () => {
    renderAfterLostSession(true, false);

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toMatch(/^This console needs https\./);
    expect(alert.textContent).toContain(sshTunnel(window.location.hostname, window.location.port).command);
    // The tunnel works in Chrome and Firefox only: Safari keeps no Secure cookie on http://localhost.
    expect(alert.textContent).toContain('In Chrome or Firefox, an SSH tunnel also works');
    expect(alert.textContent).toMatch(/Safari needs the https address\.$/);
    expect(screen.queryByText(/Your session expired/)).toBeNull();
  });

  it('says nothing over https or on localhost (a secure context)', async () => {
    renderAfterLostSession(true, true);

    expect((await screen.findByRole('status')).textContent).toMatch(/^Your session expired\./);
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says nothing when the server is on http (its cookie works over http), or is too old to say', async () => {
    for (const https of [false, undefined]) {
      const fetch = renderAfterLostSession(https, false);
      await waitFor(() =>
        expect(fetch.mock.calls.filter(([input]) => String(input).includes('/public/auth/options')).length).toBe(2),
      );
      await settled();
      expect(screen.queryByRole('alert')).toBeNull();
      expect(screen.getByRole('status').textContent).toMatch(/^Your session expired\./);
      cleanup();
    }
  });
});

describe('Sign in: the SSH tunnel', () => {
  it('names the host without the brackets a URL puts round an IPv6 address (ssh refuses them)', () => {
    expect(sshTunnel('[2001:db8::1]', '8080').command).toBe('ssh -L 8080:localhost:8080 2001:db8::1');
    expect(sshTunnel('mdm.lan', '').command).toBe('ssh -L 8080:localhost:80 mdm.lan');
  });
});

describe('Sign in: a session the browser didn\'t keep, on localhost', () => {
  const admin: AuthUser = { id: 1, login: 'admin', userRole: { id: 1, permissions: [] } };

  /** Sign in on http://localhost (jsdom's page; a secure context), where the role refresh answers `session.status`:
   *  Safari keeps no Secure cookie there, so the server refuses the session at once. `user` is already signed in. */
  function signInOnLocalhost(https: boolean, session: { status: number }, user: AuthUser | null = null) {
    vi.stubGlobal('isSecureContext', true);
    const nextCurrent = () => (session.status === 200 ? { data: admin } : session.status);
    stubServer((p) =>
      p.includes('/public/auth/options')
        ? { data: { recover: false, https } }
        : p.includes('/public/auth/login')
          ? { data: admin }
          : p.includes('/private/users/current')
            ? nextCurrent()
            : {},
    );
    renderInConsole(
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route element={<ProtectedRoute />}>
          <Route path="/" element={<p>Overview</p>} />
        </Route>
      </Routes>,
      { user, path: '/login' },
    );
    signInWith('admin', 'admin');
  }

  /** The tab comes back later, and the refresh then finds the session gone. */
  async function sessionEndsLater(session: { status: number }) {
    await screen.findByText('Overview');
    await settled();
    session.status = 401;
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
  }

  it('says this browser keeps the sign-in only over https, instead of "Your session expired"', async () => {
    signInOnLocalhost(true, { status: 401 });

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toMatch(/^This browser didn’t keep the sign-in\./);
    expect(alert.textContent).toContain('Open the console’s https address, or use Chrome or Firefox.');
    expect(screen.queryByText(/Your session expired/)).toBeNull();
  });

  it('says "Your session expired" when the server is on http (its cookie isn\'t Secure)', async () => {
    signInOnLocalhost(false, { status: 401 });

    expect((await screen.findByRole('status')).textContent).toMatch(/^Your session expired\./);
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says "Your session expired" for a session the server accepted first', async () => {
    const session = { status: 200 };
    signInOnLocalhost(true, session);
    await sessionEndsLater(session);

    expect((await screen.findByRole('status')).textContent).toMatch(/^Your session expired\./);
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says "Your session expired" after signing in again as the same user', async () => {
    const session = { status: 200 };
    signInOnLocalhost(true, session, admin); // the sign-in page opened while signed in
    await sessionEndsLater(session);

    expect((await screen.findByRole('status')).textContent).toMatch(/^Your session expired\./);
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says "Your session expired" when the first refresh failed for another reason (a 502 while restarting)', async () => {
    const session = { status: 502 };
    signInOnLocalhost(true, session);
    await sessionEndsLater(session);

    expect((await screen.findByRole('status')).textContent).toMatch(/^Your session expired\./);
    await settled();
    expect(screen.queryByRole('alert')).toBeNull();
  });
});

describe('Set password', () => {
  const flagged: AuthUser = {
    id: 12,
    login: 'admin',
    passwordReset: true,
    passwordResetToken: 'token-1',
    userRole: { id: 2, permissions: [] },
  };

  function renderFlagged() {
    // The reset token lives in memory only (AuthContext), so the page is reached the way the console reaches it: a
    // sign-in that answers passwordReset with the token.
    renderInConsole(
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/set-password" element={<SetPasswordPage />} />
      </Routes>,
      { user: null, path: '/login' },
    );
    signInWith('admin', 'admin');
  }

  it('sends a refused reset token back to sign in, which says the change expired', async () => {
    stubServer((p) =>
      p.includes('/public/auth/login')
        ? { data: flagged }
        : p.includes('/public/passwordReset/reset')
          ? { status: 'ERROR', message: 'error.user.not.found' }
          : {},
    );
    renderFlagged();
    await screen.findByLabelText('New password');
    fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'long-enough-1' } });
    fireEvent.change(screen.getByLabelText('Type it again'), { target: { value: 'long-enough-1' } });
    fireEvent.click(screen.getByRole('button', { name: /Set password/ }));

    await waitFor(() =>
      expect(screen.getByRole('status').textContent).toBe('That password change expired. Sign in again to set your password.'),
    );
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeTruthy();
  });

  it('marks a rule not met only once its field is left, and met at once', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? { data: flagged } : {}));
    renderFlagged();
    const pw = await screen.findByLabelText('New password');
    const again = screen.getByLabelText('Type it again');

    fireEvent.change(pw, { target: { value: 'short' } });
    expect(ruleState('At least 8 characters')).toBe('is-idle');
    fireEvent.blur(pw);
    expect(ruleState('At least 8 characters')).toBe('is-alert');
    fireEvent.change(pw, { target: { value: 'long-enough-1' } });
    expect(ruleState('At least 8 characters')).toBe('is-ok');

    fireEvent.change(again, { target: { value: 'long' } });
    expect(ruleState('Both passwords match')).toBe('is-idle');
    expect(again.getAttribute('aria-invalid')).not.toBe('true');
    fireEvent.blur(again);
    expect(ruleState('Both passwords match')).toBe('is-alert');
    fireEvent.change(again, { target: { value: 'long-enough-1' } });
    expect(ruleState('Both passwords match')).toBe('is-ok');
  });

  it('marks a rule not met when Enter is pressed, since the disabled submit does nothing', async () => {
    stubServer((p) => (p.includes('/public/auth/login') ? { data: flagged } : {}));
    renderFlagged();
    const pw = await screen.findByLabelText('New password');
    fireEvent.change(pw, { target: { value: 'short' } });
    fireEvent.keyDown(pw, { key: 'Enter' });
    expect(ruleState('At least 8 characters')).toBe('is-alert');
  });
});

/** The state class of the password rule whose label includes `label`. */
function ruleState(label: string) {
  const li = screen.getAllByRole('listitem').find((el) => el.textContent?.includes(label));
  return li?.className;
}

describe('Change password (Settings)', () => {
  it('says "Too many failed sign-ins" when the current-password check is limited', async () => {
    stubServer((p) => (p.includes('/private/users/current') ? { status: 'ERROR', message: 'error.auth.too.many.attempts' } : {}));
    renderInConsole(<ChangePasswordModal open user={{ id: 12, login: 'admin' }} onClose={() => {}} />, { path: '/settings' });

    fireEvent.change(await screen.findByLabelText('Current password'), { target: { value: 'guess-one' } });
    fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'long-enough-1' } });
    fireEvent.change(screen.getByLabelText('Type it again'), { target: { value: 'long-enough-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change password' }));

    await waitFor(() =>
      expect(screen.getByText('Too many failed sign-ins. Wait a few minutes, then try again.')).toBeTruthy(),
    );
  });

  it('asks before Escape throws away a password typed in', async () => {
    stubServer(() => ({}));
    const onClose = vi.fn();
    renderInConsole(<ChangePasswordModal open user={{ id: 12, login: 'admin' }} onClose={onClose} />, { path: '/settings' });

    const current = await screen.findByLabelText('Current password');
    fireEvent.change(current, { target: { value: 'guess-one' } });
    fireEvent.keyDown(current, { key: 'Escape' });

    expect(await screen.findByRole('alertdialog', { name: 'Discard changes?' })).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('offers no Discard while the change is being saved (it couldn’t be stopped)', async () => {
    const fetch = stubServer(() => ({}));
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input) =>
      String(input).includes('/private/users/current') ? new Promise<Response>(() => {}) : base(input),
    );
    renderInConsole(<ChangePasswordModal open user={{ id: 12, login: 'admin' }} onClose={() => {}} />, { path: '/settings' });

    fireEvent.change(await screen.findByLabelText('Current password'), { target: { value: 'guess-one' } });
    fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'long-enough-1' } });
    fireEvent.change(screen.getByLabelText('Type it again'), { target: { value: 'long-enough-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change password' }));
    await waitFor(() => expect(fetch.mock.calls.some(([u]) => String(u).includes('/private/users/current'))).toBe(true));

    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(screen.getByRole('dialog', { name: 'Change password' })).toBeTruthy();
  });

  /** The dialog behind an Open button, closed by its own Cancel, as Settings uses it. */
  function Opener() {
    const [open, setOpen] = useState(false);
    return (
      <>
        <button onClick={() => setOpen(true)}>Open</button>
        <ChangePasswordModal open={open} user={{ id: 12, login: 'admin' }} onClose={() => setOpen(false)} />
      </>
    );
  }

  it('marks a rule not met once its field is left or Enter is pressed, and forgets that when it closes', async () => {
    stubServer(() => ({}));
    renderInConsole(<Opener />, { path: '/settings' });
    fireEvent.click(await screen.findByRole('button', { name: 'Open' }));
    const next = await screen.findByLabelText('New password');
    fireEvent.change(next, { target: { value: 'short' } });
    expect(ruleState('At least 8 characters')).toBe('is-idle');
    fireEvent.keyDown(next, { key: 'Enter' });
    expect(ruleState('At least 8 characters')).toBe('is-alert');

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByLabelText('New password')).toBeNull());
    // The typed values and the marks are cleared once the dialog has finished closing.
    await act(() => new Promise((r) => setTimeout(r, 350)));
    fireEvent.click(screen.getByRole('button', { name: 'Open' }));
    const reopened = await screen.findByLabelText('New password');
    fireEvent.change(reopened, { target: { value: 'short' } });
    expect(ruleState('At least 8 characters')).toBe('is-idle');
    fireEvent.blur(reopened);
    expect(ruleState('At least 8 characters')).toBe('is-alert');
  });
});
