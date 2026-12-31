// Negotiated password wire protocol version (ADR-0010).
// Kept in a zero-dependency leaf module so Vitest setup (test/dom.ts) can reset it between tests without eagerly
// importing api/client.ts before test files' vi.mock('./connection') declarations take effect.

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

export function setNegotiatedAuthVersion(version: 1 | 2): void {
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
