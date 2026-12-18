// Thin fetch wrapper around the Headwind MDM REST API.
//
// The server (see com.hmdm.rest.json.Response) wraps every response in an
// envelope: { status: "OK" | "ERROR" | ..., message: string | null, data: T }.
// Authentication is *session based*: AuthResource#login stores the user in the
// HttpSession and the browser receives a JSESSIONID cookie. There is no bearer
// token to attach, so every request must be sent with credentials so the
// cookie rides along.

export const API_BASE: string =
  (import.meta.env.VITE_API_BASE ?? '/rest').replace(/\/$/, '');

export type ResponseStatus = 'OK' | 'ERROR' | string;

export interface ApiEnvelope<T> {
  status: ResponseStatus;
  message: string | null;
  data: T;
}

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: ResponseStatus,
    readonly httpStatus: number,
    /** The error envelope's `data`, when it has any (a refused configuration save lists its problems there). */
    readonly data?: unknown,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

type SessionExpiredListener = () => void;
const sessionExpiredListeners = new Set<SessionExpiredListener>();

/** Subscribe to an HTTP session expiry; routing remains owned by the React layer. */
export function onSessionExpired(listener: SessionExpiredListener): () => void {
  sessionExpiredListeners.add(listener);
  return () => sessionExpiredListeners.delete(listener);
}

function notifySessionExpired(): void {
  for (const listener of sessionExpiredListeners) listener();
}

/**
 * How long a request waits for the server's answer before it fails as a network error, so a server that takes the
 * connection and never answers shows "can't reach the server" and Retry instead of loading forever.
 */
export const REQUEST_TIMEOUT_MS = 30_000;
/** For a request the server answers only after fetching from elsewhere (the F-Droid index, GitHub's releases). */
export const SLOW_REQUEST_TIMEOUT_MS = 3 * 60_000;
/** For an upload, which takes as long as the file takes to send. */
export const UPLOAD_TIMEOUT_MS = 30 * 60_000;

interface RequestOptions {
  method?: string;
  body?: unknown;
  /** Optional cancellation, forwarded to fetch. A cancelled request rejects with the signal's reason, not an ApiError. */
  signal?: AbortSignal;
  /** Overrides REQUEST_TIMEOUT_MS. */
  timeoutMs?: number;
  // Some endpoints (e.g. /devices/search) consume a raw JSON string rather than
  // an object. We always JSON.stringify, which is correct for both.
  /** Send `body` verbatim as text/plain instead of JSON — for endpoints that read
   *  a raw String (e.g. POST /devices/{id}/description). */
  text?: boolean;
}

async function request<T>(path: string, opts: RequestOptions = {}): Promise<T> {
  const url = `${API_BASE}${path}`;
  const init: RequestInit = {
    method: opts.method ?? 'GET',
    // Always send the session cookie. Works same-origin and (with proper CORS)
    // cross-origin.
    credentials: 'include',
    headers: {
      Accept: 'application/json',
    },
  };
  const timeout = AbortSignal.timeout(opts.timeoutMs ?? REQUEST_TIMEOUT_MS);
  const joined = opts.signal ? either(opts.signal, timeout) : { signal: timeout, release: () => undefined };
  init.signal = joined.signal;

  if (opts.body !== undefined) {
    if (opts.body instanceof FormData) {
      // Let the browser set the multipart boundary; don't force a Content-Type.
      init.body = opts.body;
    } else if (opts.text) {
      // Raw text body for endpoints that read a String (not JSON) — sending it
      // JSON-encoded would store the surrounding quotes.
      init.headers = { ...init.headers, 'Content-Type': 'text/plain' };
      init.body = String(opts.body);
    } else {
      init.headers = {
        ...init.headers,
        'Content-Type': 'application/json',
      };
      init.body = JSON.stringify(opts.body);
    }
  }

  // The body is read here too, so a server that sends its headers and then stalls times out the same way.
  let res: globalThis.Response;
  let text: string;
  try {
    res = await fetch(url, init);
    text = await res.text();
  } catch (e) {
    // The caller's own cancel (unmount, a newer request) is not a failure to reach the server.
    if (opts.signal?.aborted) throw opts.signal.reason;
    const why = timeout.aborted ? 'no answer in time' : (e as Error).message;
    throw new ApiError(
      `Network error contacting the server: ${why}`,
      'ERROR',
      0,
    );
  } finally {
    joined.release();
  }

  if (res.status === 401 || res.status === 403) {
    notifySessionExpired();
    throw new ApiError('Not authenticated', 'ERROR', res.status);
  }

  if (!res.ok) {
    throw new ApiError(
      (res.status === 400 && badRequestMessage(text)) || `Request failed with HTTP ${res.status}`,
      'ERROR',
      res.status,
    );
  }

  // Most endpoints return the JSON envelope. Some (logout) return no body.
  if (!text) {
    return undefined as unknown as T;
  }

  let envelope: ApiEnvelope<T>;
  try {
    envelope = JSON.parse(text) as ApiEnvelope<T>;
  } catch {
    // e.g. an HTML error page from a proxy — surface it as an API error, not a crash.
    throw new ApiError('Unexpected non-JSON response from server', 'ERROR', res.status);
  }
  if (envelope.status && envelope.status !== 'OK') {
    throw new ApiError(
      envelope.message ?? 'The server returned an error',
      envelope.status,
      res.status,
      envelope.data ?? undefined,
    );
  }
  return envelope.data;
}

/**
 * A signal that aborts when either does, and `release` to call once the request has settled. AbortSignal.any where
 * the browser has it; the build targets Safari 16.4, and AbortSignal.any is Safari 17.4+. Without it, listeners on
 * both signals do the work, and `release` (or the first abort) removes them, so a long-lived caller signal doesn't
 * keep one for every request made with it.
 */
function either(a: AbortSignal, b: AbortSignal): { signal: AbortSignal; release: () => void } {
  if (typeof AbortSignal.any === 'function') return { signal: AbortSignal.any([a, b]), release: () => undefined };
  const both = new AbortController();
  const signals = [a, b];
  const release = () => signals.forEach((s) => s.removeEventListener('abort', onAbort));
  function onAbort(e: Event) {
    release();
    both.abort((e.target as AbortSignal).reason);
  }
  const done = signals.find((s) => s.aborted);
  if (done) both.abort(done.reason);
  else signals.forEach((s) => s.addEventListener('abort', onAbort));
  return { signal: both.signal, release };
}

/** The message of a 400 that carries the usual envelope (a refused configuration save says why), or null. */
function badRequestMessage(text: string): string | null {
  try {
    const body = JSON.parse(text) as Partial<ApiEnvelope<unknown>>;
    return typeof body.message === 'string' && body.message.trim() ? body.message : null;
  } catch {
    return null;
  }
}

export const apiClient = {
  get: <T>(path: string, signal?: AbortSignal) => request<T>(path, { signal }),
  post: <T>(path: string, body?: unknown, signal?: AbortSignal) =>
    request<T>(path, { method: 'POST', body, signal }),
  postText: <T>(path: string, body: string, signal?: AbortSignal) =>
    request<T>(path, { method: 'POST', body, text: true, signal }),
  put: <T>(path: string, body?: unknown, signal?: AbortSignal) =>
    request<T>(path, { method: 'PUT', body, signal }),
  del: <T>(path: string, signal?: AbortSignal) =>
    request<T>(path, { method: 'DELETE', signal }),
  postForm: <T>(path: string, form: FormData, signal?: AbortSignal) =>
    request<T>(path, { method: 'POST', body: form, signal, timeoutMs: UPLOAD_TIMEOUT_MS }),
};

/** A DELETE with a JSON body (deleting an account sends the caller's current password). Not part of the SDK. */
export const deleteWithBody = <T>(path: string, body: unknown, signal?: AbortSignal) =>
  request<T>(path, { method: 'DELETE', body, signal });

/** A GET the server answers only after fetching from elsewhere, so it gets SLOW_REQUEST_TIMEOUT_MS. Not part of the SDK. */
export const getSlow = <T>(path: string, signal?: AbortSignal) =>
  request<T>(path, { signal, timeoutMs: SLOW_REQUEST_TIMEOUT_MS });
