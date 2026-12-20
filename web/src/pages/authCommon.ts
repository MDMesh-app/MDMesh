// Page-local helpers for the two auth pages (Sign in and Set password). The footer is the shared
// AuthFooter (ui/AuthLayout) and the return path check is auth/safeReturnPath.
import { ApiError } from '../api/client';
import './authPages.css';

/** Classic wording: a network failure is the only error that is told apart. */
export function isUnreachable(err: unknown): boolean {
  return err instanceof ApiError && err.httpStatus === 0;
}

export const UNREACHABLE = 'Cannot reach the server. Check that it is running.';

// The sign-in limit's answer, shared with Settings' password change (api/auth.ts).
export { isTooManyAttempts, TOO_MANY_MESSAGE as TOO_MANY } from '../api/auth';

/**
 * The SSH tunnel to this server's console port, for a first sign-in before its https proxy is up. `hostname` and
 * `port` are the page's (`location`): an IPv6 address loses the brackets a URL puts round it, which ssh refuses.
 */
export function sshTunnel(hostname: string, port: string): { command: string; url: string } {
  const host = hostname.replace(/^\[(.*)\]$/, '$1');
  return { command: `ssh -L 8080:localhost:${port || '80'} ${host}`, url: 'http://localhost:8080' };
}
