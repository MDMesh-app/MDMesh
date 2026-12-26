import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  apiClient,
  ApiError,
  getSlow,
  postFormWithProgress,
  REFUSED,
  REQUEST_TIMEOUT_MS,
  SERVER_FAILED,
  SLOW_REQUEST_TIMEOUT_MS,
  UNREACHABLE,
  UPLOAD_TIMEOUT_MS,
} from './client';
import { reportAnswer, reportNetworkFailure } from './connection';
import { stubApi } from '../test/console';
import { checkForUpdates, getUpdateStatus } from './updates';

// The real reporters, watched: the uploads below check what they tell the shared connection state.
vi.mock('./connection', async (importOriginal) => {
  const real = await importOriginal<typeof import('./connection')>();
  return { ...real, reportAnswer: vi.fn(real.reportAnswer), reportNetworkFailure: vi.fn(real.reportNetworkFailure) };
});

// AbortSignal.timeout runs on jsdom's own timers, which fake timers don't reach: each budget is handed out as a signal
// the test ends by hand, and recorded.
let budgets: number[];
let timeUp: () => void;

beforeEach(() => {
  budgets = [];
  vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms: number) => {
    budgets.push(ms);
    const c = new AbortController();
    timeUp = () => c.abort(new DOMException('The operation timed out.', 'TimeoutError'));
    return c.signal;
  });
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** A server that takes the request and never answers: like fetch, the call fails only when its signal aborts. */
function hangingServer() {
  const fetch = vi.fn(
    (_input: RequestInfo | URL, init?: RequestInit) =>
      new Promise<Response>((_resolve, reject) => {
        if (init?.signal?.aborted) reject(init.signal.reason);
        init?.signal?.addEventListener('abort', () => reject(init.signal!.reason), { once: true });
      }),
  );
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

/** Waits for the request to reach fetch, then fails it as the browser would. */
async function failure(call: Promise<unknown>): Promise<unknown> {
  return call.then(
    () => {
      throw new Error('the request succeeded');
    },
    (e: unknown) => e,
  );
}

describe('request timeout', () => {
  it('a server that never answers fails as unreachable once the budget is spent', async () => {
    hangingServer();
    const call = failure(apiClient.get('/private/devices'));
    await vi.waitFor(() => expect(budgets).toEqual([REQUEST_TIMEOUT_MS]));
    timeUp();
    const e = await call;
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).httpStatus).toBe(0);
    expect((e as ApiError).message).toBe(UNREACHABLE);
  });

  it('an answer whose body stalls fails the same way', async () => {
    vi.stubGlobal('fetch', async (_input: RequestInfo | URL, init?: RequestInit) => {
      const body = new ReadableStream({
        start(c) {
          init?.signal?.addEventListener('abort', () => c.error(init.signal!.reason), { once: true });
        },
      });
      return new Response(body, { status: 200 });
    });
    const call = failure(apiClient.get('/private/devices'));
    await vi.waitFor(() => expect(budgets).toHaveLength(1));
    timeUp();
    const e = await call;
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).httpStatus).toBe(0);
  });

  // The build targets Safari 16.4, and AbortSignal.any is Safari 17.4+.
  describe.each([
    ['', false],
    [' (a browser without AbortSignal.any)', true],
  ])('with a caller signal%s', (_name, withoutAny) => {
    const any = AbortSignal.any;
    beforeEach(() => {
      if (withoutAny) (AbortSignal as { any?: unknown }).any = undefined;
    });
    afterEach(() => {
      AbortSignal.any = any;
    });

    it("the caller's own cancel stays a cancel, not unreachable", async () => {
      const fetch = hangingServer();
      const caller = new AbortController();
      const call = failure(apiClient.get('/private/devices', caller.signal));
      await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
      caller.abort();
      const e = await call;
      expect(e).not.toBeInstanceOf(ApiError);
      expect((e as DOMException).name).toBe('AbortError');
    });

    it('a signal already cancelled fails at once as a cancel', async () => {
      hangingServer();
      const caller = new AbortController();
      caller.abort();
      const e = await failure(apiClient.get('/private/devices', caller.signal));
      expect(e).not.toBeInstanceOf(ApiError);
      expect((e as DOMException).name).toBe('AbortError');
    });

    it('leaves no listener on a long-lived caller signal once its requests settle', async () => {
      vi.stubGlobal('fetch', async () => new Response(JSON.stringify({ status: 'OK', message: null, data: null })));
      const caller = new AbortController();
      const listening = new Set<EventListenerOrEventListenerObject>();
      const add = caller.signal.addEventListener.bind(caller.signal);
      const remove = caller.signal.removeEventListener.bind(caller.signal);
      const added = vi.spyOn(caller.signal, 'addEventListener').mockImplementation((type, fn, o) => {
        if (type === 'abort' && fn) listening.add(fn);
        add(type, fn, o);
      });
      vi.spyOn(caller.signal, 'removeEventListener').mockImplementation((type, fn, o) => {
        if (type === 'abort' && fn) listening.delete(fn);
        remove(type, fn, o);
      });
      for (let i = 0; i < 3; i++) await apiClient.get('/private/devices', caller.signal);
      hangingServer();
      const timedOut = failure(apiClient.get('/private/devices', caller.signal));
      await vi.waitFor(() => expect(budgets).toHaveLength(4));
      timeUp();
      expect(await timedOut).toBeInstanceOf(ApiError);
      expect(listening.size).toBe(0);
      // Without AbortSignal.any each request did listen: the check above isn't empty.
      if (withoutAny) expect(added).toHaveBeenCalledTimes(4);
    });

    it('a timeout is not taken for the caller cancelling', async () => {
      hangingServer();
      const caller = new AbortController();
      const call = failure(apiClient.get('/private/devices', caller.signal));
      await vi.waitFor(() => expect(budgets).toHaveLength(1));
      timeUp();
      expect(await call).toBeInstanceOf(ApiError);
      // The caller's guard (`if (signal.aborted) return`) lets the failure show.
      expect(caller.signal.aborted).toBe(false);
    });
  });

  it('uploads and requests the server answers after fetching elsewhere get the longer budgets', async () => {
    vi.stubGlobal('fetch', async () => new Response(JSON.stringify({ status: 'OK', message: null, data: null })));
    await apiClient.postForm('/private/web-ui-files', new FormData());
    await getSlow('/private/fdroid/search?q=x');
    await apiClient.post('/private/devices/search', {});
    expect(budgets).toEqual([UPLOAD_TIMEOUT_MS, SLOW_REQUEST_TIMEOUT_MS, REQUEST_TIMEOUT_MS]);
    expect(UPLOAD_TIMEOUT_MS).toBeGreaterThan(SLOW_REQUEST_TIMEOUT_MS);
    expect(SLOW_REQUEST_TIMEOUT_MS).toBeGreaterThan(REQUEST_TIMEOUT_MS);
  });
});

// Custom APK's uploads go by XMLHttpRequest (for their progress), not fetch: they read the answer as every request
// does, feed the shared connection state the same way and keep the upload budget.
describe('uploads with progress', () => {
  const upload = (signal?: AbortSignal) =>
    postFormWithProgress('/private/web-ui-files', new FormData(), undefined, signal);
  /** The connection reports the upload made: answers, then failures to reach the server. */
  const reports = () => [vi.mocked(reportAnswer).mock.calls.length, vi.mocked(reportNetworkFailure).mock.calls.length];

  beforeEach(() => {
    vi.mocked(reportAnswer).mockClear();
    vi.mocked(reportNetworkFailure).mockClear();
  });

  it.each([
    ['HTTP 502 (a proxy, while the server is down)', UNREACHABLE, () => new Response('', { status: 502 }), [0, 1]],
    [
      'the recovery page (200 HTML)',
      UNREACHABLE,
      () => new Response('<html></html>', { status: 200, headers: { 'Content-Type': 'text/html' } }),
      [0, 1],
    ],
    ['HTTP 500', SERVER_FAILED, () => new Response('', { status: 500 }), [1, 0]],
  ])('an answer of %s fails as %s, as for any request', async (_name, key, answer, reported) => {
    stubApi().mockResolvedValueOnce(answer());
    const e = await failure(upload());
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).message).toBe(key);
    expect(reports()).toEqual(reported);
  });

  it('an answer reports the server reachable', async () => {
    stubApi(() => ({ id: 1 }));
    expect(await upload()).toEqual({ id: 1 });
    expect(reports()).toEqual([1, 0]);
  });

  it('a network error fails as unreachable', async () => {
    stubApi().mockRejectedValueOnce(new TypeError('Failed to fetch'));
    const e = await failure(upload());
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).message).toBe(UNREACHABLE);
    expect(reports()).toEqual([0, 1]);
  });

  it('no answer within the upload budget fails as unreachable', async () => {
    stubApi();
    let budget = 0;
    vi.spyOn(XMLHttpRequest.prototype, 'send').mockImplementation(function (this: XMLHttpRequest) {
      budget = this.timeout;
      this.ontimeout?.(new ProgressEvent('timeout'));
    });
    const e = await failure(upload());
    expect(budget).toBe(UPLOAD_TIMEOUT_MS);
    expect((e as ApiError).message).toBe(UNREACHABLE);
    expect(reports()).toEqual([0, 1]);
  });

  it("the caller's own cancel stays a cancel, not unreachable", async () => {
    stubApi();
    const fetch = hangingServer();
    const caller = new AbortController();
    const call = failure(upload(caller.signal));
    await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    caller.abort();
    const e = await call;
    expect(e).not.toBeInstanceOf(ApiError);
    expect((e as DOMException).name).toBe('AbortError');
    expect(reports()).toEqual([0, 0]);
  });

  it('a signal already cancelled fails at once as a cancel, and sends nothing', async () => {
    const fetch = stubApi();
    const caller = new AbortController();
    caller.abort();
    expect(await failure(upload(caller.signal))).toBe(caller.signal.reason);
    expect(fetch).not.toHaveBeenCalled();
    expect(reports()).toEqual([0, 0]);
  });
});

describe('updater calls', () => {
  it('a status the updater never sends ends as no status, so its poll goes on', async () => {
    hangingServer();
    const call = getUpdateStatus();
    await vi.waitFor(() => expect(budgets).toEqual([REQUEST_TIMEOUT_MS]));
    timeUp();
    expect(await call).toBeNull();
  });

  it('a check, which waits for GitHub, gets the longer budget', async () => {
    hangingServer();
    const call = checkForUpdates();
    await vi.waitFor(() => expect(budgets).toEqual([SLOW_REQUEST_TIMEOUT_MS]));
    timeUp();
    expect(await call).toBeNull();
  });
});

describe('HTTP 409 conflict responses', () => {
  it('surfaces the server error key and status 409 from an ERROR envelope', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(
            JSON.stringify({ status: 'ERROR', message: 'error.configuration.conflict', data: null }),
            { status: 409, headers: { 'Content-Type': 'application/json' } },
          ),
      ),
    );
    const e = await failure(apiClient.put('/private/configurations', { id: 7, version: 1 }));
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).message).toBe('error.configuration.conflict');
    expect((e as ApiError).httpStatus).toBe(409);
    expect((e as ApiError).status).toBe('ERROR');
  });

  it('falls back to REFUSED when a 409 carries no JSON envelope', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('Conflict', { status: 409 })));
    const e = await failure(apiClient.put('/private/configurations', { id: 7, version: 1 }));
    expect(e).toBeInstanceOf(ApiError);
    expect((e as ApiError).message).toBe(REFUSED);
    expect((e as ApiError).httpStatus).toBe(409);
  });
});
