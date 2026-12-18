import { useEffect, useRef, useState, type FormEvent } from 'react';
import { FormattedMessage } from 'react-intl';
import { useLocation, useNavigate, useSearchParams } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import { fetchAuthOptions, type AuthUser } from '../api/auth';
import { paths } from '../routes';
import { AuthFooter, AuthLayout, Button, Callout, Field, IconAlert, IconCheck, IconClock, Input, PasswordInput } from '../ui';
import { safeReturnPath } from '../auth/safeReturnPath';
import { isTooManyAttempts, isUnreachable, sshTunnel, TOO_MANY, UNREACHABLE } from './authCommon';

interface LoginState {
  /** A return path in navigation state (ProtectedRoute itself uses `?from=`). */
  from?: unknown;
  passwordChanged?: boolean;
  sessionExpired?: boolean;
  /** SetPasswordPage: the server refused the reset token (it works once, for 24 hours). */
  resetExpired?: boolean;
}

/**
 * Sign in, without the shell. Same request, errors and redirects as the classic `pages/LoginPage.tsx`:
 * the password goes through `useAuth().signIn` (api/auth.ts hashes it exactly as the classic page does), and `from`
 * is only ever a same-origin path. Two failures are told apart: "can't reach the server", and the server's sign-in
 * limit (LoginThrottle, v0.3.9), which says so. Every other failure reads "Wrong username or password." (the server
 * answers unknown users and wrong passwords alike).
 */
export function LoginPage() {
  const { signIn, sessionNotKept } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [params] = useSearchParams();
  const state = (location.state ?? null) as LoginState | null;
  const from = safeReturnPath(params.get('from') ?? state?.from, paths.overview);

  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [missing, setMissing] = useState<{ user?: boolean; pw?: boolean }>({});
  const [error, setError] = useState<string | null>(null);
  const [recheck, setRecheck] = useState(0);
  const [busy, setBusy] = useState(false);
  const userRef = useRef<HTMLInputElement>(null);
  const pwRef = useRef<HTMLInputElement>(null);
  const httpsProblem = useHttpsProblem(sessionNotKept);

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    // The card is noValidate, so the classic `required` check happens here: an empty field is never sent.
    const empty = { user: username === '', pw: password === '' };
    if (empty.user || empty.pw) {
      setMissing(empty);
      (empty.user ? userRef : pwRef).current?.focus();
      return;
    }
    setError(null);
    setBusy(true);
    let u: AuthUser;
    try {
      u = await signIn(username, password);
    } catch (err) {
      const unreachable = isUnreachable(err);
      setError(unreachable ? UNREACHABLE : isTooManyAttempts(err) ? TOO_MANY : 'Wrong username or password.');
      // The footer's "Connected" was checked when the page opened: check again.
      if (unreachable) setRecheck((n) => n + 1);
      // Back to the password, selected, to type it again.
      pwRef.current?.focus();
      pwRef.current?.select();
      return;
    } finally {
      setBusy(false);
    }
    // Outside the try, so a navigation error is never reported as a wrong password.
    // An account flagged for a password reset (the seeded admin) sets its own password before the console.
    if (u.passwordReset) {
      const back = from === paths.overview ? '' : `?from=${encodeURIComponent(from)}`;
      navigate(`${paths.setPassword}${back}`, { replace: true });
    } else {
      navigate(from, { replace: true });
    }
  }

  // The browser dropped the Secure cookie, so "Your session expired" would be the wrong reason.
  const notice = error || httpsProblem
    ? null
    : state?.passwordChanged
      ? { tone: 'ok' as const, icon: <IconCheck size={16} />, text: 'Password updated. Sign in with your new password.' }
      : state?.resetExpired
        ? {
            tone: 'info' as const,
            icon: <IconClock size={16} />,
            text: 'That password change expired. Sign in again to set your password.',
          }
        : state?.sessionExpired
          ? {
              tone: 'info' as const,
              icon: <IconClock size={16} />,
              text: 'Your session expired. Sign in again to pick up where you left off.',
            }
          : null;

  return (
    <AuthLayout title="Sign in" onSubmit={onSubmit} footer={<AuthFooter showVersion recheck={recheck} />}>
      {httpsProblem ? (
        <Callout tone="warn" icon={<IconAlert size={16} />} role="alert">
          {httpsProblem === 'plainHttp' ? (
            <FormattedMessage
              id="auth.signIn.needsHttps"
              defaultMessage="This console needs https. Its address (BASE_URL) is https, so your browser won’t keep the sign-in at this http address. Open its https address. In Chrome or Firefox, an SSH tunnel also works: run {command}, then open {url}. Safari needs the https address."
              values={mono(sshTunnel(window.location.hostname, window.location.port))}
            />
          ) : (
            <FormattedMessage
              id="auth.signIn.localhostNotKept"
              defaultMessage="This browser didn’t keep the sign-in. The console’s address (BASE_URL) is https, and this browser keeps its sign-in only over https, not on localhost (Safari does this). Open the console’s https address, or use Chrome or Firefox."
            />
          )}
        </Callout>
      ) : null}
      {notice ? (
        <Callout tone={notice.tone} icon={notice.icon} role="status">
          {notice.text}
        </Callout>
      ) : null}

      <Field label="Username" error={missing.user ? 'Enter your username.' : undefined}>
        <Input
          ref={userRef}
          size="lg"
          type="text"
          name="username"
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          autoFocus
          required
          value={username}
          onChange={(e) => {
            setUsername(e.target.value);
            if (missing.user) setMissing((m) => ({ ...m, user: false }));
          }}
        />
      </Field>

      <Field label="Password" error={missing.pw ? 'Enter your password.' : undefined}>
        <PasswordInput
          ref={pwRef}
          name="password"
          autoComplete="current-password"
          required
          value={password}
          onChange={(e) => {
            setPassword(e.target.value);
            if (missing.pw) setMissing((m) => ({ ...m, pw: false }));
          }}
        />
      </Field>

      {error ? (
        <Callout tone="alert" icon={<IconAlert size={16} />} role="alert">
          {error}
        </Callout>
      ) : null}

      <Button type="submit" variant="primary" size="lg" pending={busy} pendingLabel="Signing in…">
        Sign in
      </Button>
    </AuthLayout>
  );
}

/** The values as code, outside the message, so a translation can't change them. */
function mono(values: Record<string, string>) {
  return Object.fromEntries(Object.entries(values).map(([k, v]) => [k, <span className="v2-mono">{v}</span>]));
}

/**
 * Why this browser won't keep the sign-in, when the server's address is https (its session cookie is Secure):
 * - `plainHttp`: the page is plain http and not localhost (not a secure context), so no browser keeps the cookie.
 * - `localhost`: the page is http on localhost, a secure context, yet the first request after a sign-in was refused
 *   (`sessionNotKept`). Chrome and Firefox keep a Secure cookie there; Safari doesn't.
 * Otherwise null, and "Your session expired" means what it says.
 */
function useHttpsProblem(sessionNotKept: boolean): 'plainHttp' | 'localhost' | null {
  const kind =
    window.isSecureContext === false
      ? 'plainHttp'
      : sessionNotKept && window.location.protocol === 'http:'
        ? 'localhost'
        : null;
  const [https, setHttps] = useState(false);
  useEffect(() => {
    if (!kind) return;
    let alive = true;
    fetchAuthOptions().then(
      (o) => alive && setHttps(o?.https === true),
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, [kind]);
  return kind && https ? kind : null;
}
