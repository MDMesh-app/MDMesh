import SparkMD5 from 'spark-md5';
import { ApiError, apiClient } from './client';

// Endpoints (see server: com.hmdm.rest.resource.AuthResource):
//   POST /rest/public/auth/login   body: { login, password, authVersion: 2 }
//   POST /rest/public/auth/logout
//   GET  /rest/public/auth/options
//
// Auth v2 (ADR-0010): when /rest/public/auth/options advertises authVersion >= 2 (the default when the console and
// server ship together), password requests send raw TLS-protected passwords with `authVersion: 2` and never run MD5.
// If `/public/auth/options` responds without `authVersion` (an older pre-v2 server during a rolling transition), the
// console falls back to the legacy v1 upper-case MD5 hex wire format.

export const AUTH_VERSION_V1 = 1;
export const AUTH_VERSION_V2 = 2;

const AUTH_VERSION_STORAGE_KEY = 'hmdm.auth.version';

function loadStoredAuthVersion(): 1 | 2 | null {
  try {
    const raw = sessionStorage.getItem(AUTH_VERSION_STORAGE_KEY);
    if (raw === '1') return AUTH_VERSION_V1;
    if (raw === '2') return AUTH_VERSION_V2;
  } catch {
    /* sessionStorage may be unavailable; non-fatal */
  }
  return null;
}

let negotiatedAuthVersion: 1 | 2 | null = loadStoredAuthVersion();

function setNegotiatedAuthVersion(version: 1 | 2): void {
  negotiatedAuthVersion = version;
  try {
    sessionStorage.setItem(AUTH_VERSION_STORAGE_KEY, String(version));
  } catch {
    /* non-fatal */
  }
}

/** The negotiated wire auth version (defaults to Auth v2 until an older server explicitly omits `authVersion`). */
export function getNegotiatedAuthVersion(): 1 | 2 {
  return negotiatedAuthVersion ?? AUTH_VERSION_V2;
}

/** Clears cached auth-version negotiation state between unit tests (see test/dom.ts). */
export function resetAuthVersionForTests(): void {
  negotiatedAuthVersion = null;
  try {
    sessionStorage.removeItem(AUTH_VERSION_STORAGE_KEY);
  } catch {
    /* non-fatal */
  }
}

/** Subset of the user object returned on successful login (UserView). */
export interface AuthUser {
  id: number;
  login: string;
  name?: string;
  email?: string;
  /** The account must set a new password first: AuthFilter refuses its session everything else until then. */
  passwordReset?: boolean;
  passwordResetToken?: string;
  superAdmin?: boolean;
  /** False for a user an admin limited to some device groups (User.allDevicesAvailable; absent counts as true). */
  allDevicesAvailable?: boolean;
  /** False for a user an admin limited to some configurations (User.allConfigAvailable; absent counts as true). */
  allConfigAvailable?: boolean;
  /** May apply, roll back or schedule updates: a super-admin, or the admin of a single-customer install (0.3.8+). */
  deploymentAdmin?: boolean;
  singleCustomer?: boolean;
  userRole?: {
    /** Seeded roles: 1 super-admin, 2 admin, 3 user (UserRole.id). */
    id?: number;
    /** Free-text role name. The seeded names are Russian (Headwind's Liquibase seed), so don't show them raw. */
    name?: string;
    superAdmin?: boolean;
    permissions?: { name: string }[];
  };
}

/** Whether the user may apply, roll back or schedule updates, as the server says (deploymentAdmin). The updater
 *  checks the same answer with the server; the console only hides what would be refused. */
export function mayManageDeployment(u: AuthUser | null | undefined): boolean {
  return u?.deploymentAdmin === true;
}

/** The server refuses sign-in for a while after too many failed ones (AuthResource.TOO_MANY_ATTEMPTS, v0.3.9), and
 *  the current-password check of a password change counts. The console's calls get it in the error envelope; an API
 *  client's token sign-in gets HTTP 429. */
export const TOO_MANY_ATTEMPTS = 'error.auth.too.many.attempts';

export function isTooManyAttempts(err: unknown): boolean {
  return err instanceof ApiError && (err.message === TOO_MANY_ATTEMPTS || err.httpStatus === 429);
}

export const TOO_MANY_MESSAGE = 'Too many failed sign-ins. Wait a few minutes, then try again.';

/** The server's answer to a password check in a session signed in as another account (error.password.impersonated). */
export const IMPERSONATED = 'error.password.impersonated';
export const IMPERSONATED_MESSAGE =
  'You are signed in as another account, so this needs its owner. Sign in with your own account to do it.';

export interface AuthOptions {
  signup: boolean;
  recover: boolean;
  /** Base64 RSA public key, present only when transmit.password mode is on. */
  publicKey?: string;
  /** The server's address (BASE_URL) is https, so its session cookie is Secure (servers before 0.7.0 leave it out). */
  https?: boolean;
  /** Highest password wire version the server accepts (2: raw TLS-protected passwords; absent: legacy v1 MD5). */
  authVersion?: number;
}

/** Legacy Auth v1 MD5 helper, used only when talking to an older server that does not advertise `authVersion >= 2`. */
export function hashPassword(plain: string): string {
  return SparkMD5.hash(plain).toUpperCase();
}

/**
 * Encodes one or more password fields for the negotiated server auth version.
 * - Auth v2 (default, and advertised by server `authVersion >= 2`): raw password + `authVersion: 2`.
 * - Auth v1 (older servers omitting `authVersion` in `/public/auth/options`): upper-case MD5 hex, no `authVersion`.
 */
export function passwordFields<K extends 'password' | 'oldPassword' | 'newPassword'>(
  fields: Partial<Record<K, string>>,
): Partial<Record<K, string>> & { authVersion?: 2 } {
  const useV2 = getNegotiatedAuthVersion() >= AUTH_VERSION_V2;
  const out: Partial<Record<K, string>> = {};
  let any = false;
  for (const key of Object.keys(fields) as K[]) {
    const value = fields[key];
    if (value !== undefined) {
      out[key] = useV2 ? value : hashPassword(value);
      any = true;
    }
  }
  return any && useV2 ? { ...out, authVersion: AUTH_VERSION_V2 } : out;
}

export async function fetchAuthOptions(): Promise<AuthOptions> {
  const options = await apiClient.get<AuthOptions>('/public/auth/options');
  if (options && typeof options === 'object') {
    setNegotiatedAuthVersion(
      typeof options.authVersion === 'number' && options.authVersion >= AUTH_VERSION_V2
        ? AUTH_VERSION_V2
        : AUTH_VERSION_V1,
    );
  }
  return options;
}

export async function login(
  username: string,
  password: string,
): Promise<AuthUser> {
  const payload = {
    login: username,
    ...passwordFields({ password }),
  };
  return apiClient.post<AuthUser>('/public/auth/login', payload);
}

/**
 * The signed-in user as the server has it now (`GET /private/users/current`, UserResource.getCurrentUserDetails:
 * the users row with its role and the role's permissions, the same data AuthFilter checks every request against).
 * Its `authToken` and `passwordResetToken` are write-only on that object, so the answer carries neither.
 */
export async function fetchCurrentUser(signal?: AbortSignal): Promise<AuthUser | null> {
  return apiClient.get<AuthUser | null>('/private/users/current', signal);
}

export async function logout(): Promise<void> {
  try {
    await apiClient.post<void>('/public/auth/logout');
  } catch {
    // Best effort: invalidating the session client-side is enough for the UI.
  }
}

/**
 * Complete a forced password reset (first-login flow). The server's
 * `POST /public/passwordReset/reset` is public (no session needed) and clears the
 * `passwordReset` flag.
 */
export async function submitForcedPasswordReset(
  passwordResetToken: string,
  newPassword: string,
): Promise<void> {
  await apiClient.post('/public/passwordReset/reset', {
    passwordResetToken,
    ...passwordFields({ newPassword }),
  });
}

/**
 * Change the signed-in user's own password (`PUT /private/users/current`, UserResource.updatePassword).
 * The server checks `oldPassword` against the stored hash and answers `error.password.wrong` when it does not match.
 * `id` must be the signed-in user's id.
 */
export async function changeOwnPassword(
  user: { id: number; login: string },
  currentPassword: string,
  newPassword: string,
): Promise<void> {
  await apiClient.put('/private/users/current', {
    id: user.id,
    login: user.login,
    ...passwordFields({ oldPassword: currentPassword, newPassword }),
  });
}
