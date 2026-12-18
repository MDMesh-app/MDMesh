// Thin fetch wrapper around the Headwind MDM REST API.
//
// The server (see com.hmdm.rest.json.Response) wraps every response in an
// envelope: { status: "OK" | "ERROR" | ..., message: string | null, data: T }.
// Authentication is *session based*: AuthResource#login stores the user in the
// HttpSession and the browser receives a JSESSIONID cookie. There is no bearer
// token to attach, so every request must be sent with credentials so the
// cookie rides along.

import { reportAnswer, reportNetworkFailure, requestMark, setConnectionProbe } from './connection';

export const API_BASE: string =
  (import.meta.env.VITE_API_BASE ?? '/rest').replace(/\/$/, '');

// Keys for a failure the server didn't explain, like the server's own (`error.permission.denied`); apiErrorText
// (api/errorText.ts) says them in words. No raw HTTP code or browser error reaches the screen: ApiError.httpStatus
// keeps the code for the code that needs it.
export const UNREACHABLE = 'error.network.unreachable';
export const SERVER_FAILED = 'error.internal.server';
export const REFUSED = 'error.request.refused';
export const UNREADABLE = 'error.response.unreadable';

/** The request got no answer from the server (none at all, or a proxy's while the server is down). */
export const isUnreachable = (e: unknown): boolean => e instanceof ApiError && e.message === UNREACHABLE;

/**
 * A proxy's answer while the server behind it is down or restarting: unreachable, not a server error. 520 to 530 are
 * Cloudflare's, when the tunnel or the host behind it is down. The server itself sends none of these.
 */
const PROXY_DOWN = new Set([502, 503, 504, 520, 521, 522, 523, 524, 525, 526, 527, 530]);

/** The address admins use: the API base when it is absolute (split deployments), else this page's origin. */
export function serverAddress(): string {
  if (/^https?:\/\//i.test(API_BASE)) {
    try {
      return new URL(API_BASE).origin;
    } catch {
      return API_BASE;
    }
  }
  return window.location.origin;
}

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

interface RequestOptions {
  method?: string;
  body?: unknown;
  /** Optional cancellation, forwarded to fetch — lets callers abort long polls. */
  signal?: AbortSignal;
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
    signal: opts.signal,
  };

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

  let res: globalThis.Response;
  const mark = requestMark();
  try {
    res = await fetch(url, init);
  } catch (e) {
    if ((e as Error).name !== 'AbortError') reportNetworkFailure(mark);
    throw new ApiError(UNREACHABLE, 'ERROR', 0);
  }
  reached(mark, res.status, res.headers.get('content-type'));
  if (res.status === 401 || res.status === 403) return answer<T>(res.status, '');
  return answer<T>(res.status, await res.text());
}

/**
 * Throws UNREACHABLE for an answer that came from the way to the server rather than the server, and otherwise
 * reports that the server answered. While the server is down, the Docker edge hands every path to the supervisor,
 * which answers with its recovery page (supervisor/server.js): a 200 HTML page where the REST API answers JSON is the
 * server being away.
 */
function reached(mark: number, status: number, contentType: string | null): void {
  const recoveryPage = status >= 200 && status <= 299 && /^text\/html/i.test(contentType ?? '');
  if (PROXY_DOWN.has(status) || recoveryPage) {
    reportNetworkFailure(mark);
    throw new ApiError(UNREACHABLE, 'ERROR', status);
  }
  reportAnswer();
}

/** The data of an answer with this HTTP status and body, or the ApiError it stands for. */
function answer<T>(status: number, text: string): T {
  if (status === 401 || status === 403) {
    notifySessionExpired();
    throw new ApiError('Not authenticated', 'ERROR', status);
  }

  if (status < 200 || status > 299) {
    throw new ApiError(
      (status === 400 && badRequestMessage(text)) || (status >= 500 ? SERVER_FAILED : REFUSED),
      'ERROR',
      status,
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
    throw new ApiError(UNREADABLE, 'ERROR', status);
  }
  if (envelope.status && envelope.status !== 'OK') {
    throw new ApiError(
      envelope.message ?? SERVER_FAILED,
      envelope.status,
      status,
      envelope.data ?? undefined,
    );
  }
  return envelope.data;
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

/**
 * POST a form with XMLHttpRequest, which reports how much of the body has been sent (fetch can't). `onProgress`
 * gets the fraction sent, 0 to 1. The answer is read as `request`'s is; an abort rejects as unreachable, so a caller
 * that aborted checks its own signal.
 */
export function postFormWithProgress<T>(
  path: string,
  form: FormData,
  onProgress?: (sent: number) => void,
  signal?: AbortSignal,
): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const mark = requestMark();
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `${API_BASE}${path}`);
    xhr.withCredentials = true;
    xhr.setRequestHeader('Accept', 'application/json');
    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable && e.total > 0) onProgress?.(e.loaded / e.total);
    };
    xhr.onload = () => {
      try {
        reached(mark, xhr.status, xhr.getResponseHeader('content-type'));
        resolve(answer<T>(xhr.status, xhr.responseText));
      } catch (e) {
        reject(e);
      }
    };
    const unreachable = () => new ApiError(UNREACHABLE, 'ERROR', 0);
    xhr.onerror = () => {
      reportNetworkFailure(mark);
      reject(unreachable());
    };
    xhr.onabort = () => reject(unreachable());
    if (signal?.aborted) return reject(unreachable());
    signal?.addEventListener('abort', () => xhr.abort(), { once: true });
    xhr.send(form);
  });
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
    request<T>(path, { method: 'POST', body: form, signal }),
};

/** A DELETE with a JSON body (deleting an account sends the caller's current password). Not part of the SDK. */
export const deleteWithBody = <T>(path: string, body: unknown, signal?: AbortSignal) =>
  request<T>(path, { method: 'DELETE', body, signal });

// While the server is unreachable, this checks again: public, cheap and needs no session. A check that hangs (packets
// dropped on the way) gives up after 10 seconds, which counts as a failure, so the next one runs.
setConnectionProbe(() => request('/public/auth/options', { signal: AbortSignal.timeout(10_000) }));
