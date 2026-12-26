// The shared "can the console reach its server" answer (connection.ts), as the REST client (client.ts) feeds it, and
// the plain reasons the client gives for a failure the server didn't explain.
import { act, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiClient, isUnreachable } from './client';
import { useOnReconnect, useServerReach } from './connection';
import { apiErrorText } from './errorText';

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const OK = () => json({ status: 'OK', message: null, data: null });
const noAnswer = () => Promise.reject(new TypeError('Failed to fetch'));

/** Each fetch answers with the next of `answers`; the last one repeats. */
function serve(...answers: (() => Response | Promise<Response>)[]) {
  let i = 0;
  const fetch = vi.fn(async (_input: RequestInfo | URL) => answers[Math.min(i++, answers.length - 1)]());
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

const failure = (path = '/private/x') => apiClient.get(path).then(() => null, (e: unknown) => e);

function reach() {
  return renderHook(() => useServerReach());
}

afterEach(() => vi.useRealTimers());

describe('the client’s reasons', () => {
  it('names no HTTP status or browser error, and keeps the status for code', async () => {
    serve(noAnswer);
    const lost = await failure();
    expect(isUnreachable(lost)).toBe(true);
    expect(apiErrorText(lost)).toBe('The server can’t be reached.');

    for (const [answer, text, status] of [
      [() => new Response('<html>oops</html>', { status: 500 }), 'The server couldn’t do this. Try again. If it keeps failing, the server log has the cause.', 500],
      [() => new Response('', { status: 404 }), 'The server turned the request down.', 404],
      [() => new Response('<html>hi</html>', { status: 200 }), 'The server’s answer couldn’t be read.', 200],
    ] as const) {
      serve(answer);
      const e = await failure();
      expect(apiErrorText(e)).toBe(text);
      expect(apiErrorText(e)).not.toMatch(/HTTP|\d{3}/);
      expect(e).toMatchObject({ httpStatus: status });
    }
  });

  it('counts a proxy’s 502, 503 or 504, or Cloudflare’s 52x or 530, as the server being unreachable', async () => {
    for (const status of [502, 503, 504, 520, 522, 530]) {
      serve(() => new Response('Bad Gateway', { status }));
      const e = await failure();
      expect(isUnreachable(e), String(status)).toBe(true);
      expect(e).toMatchObject({ httpStatus: status });
    }
  });

  it('counts the recovery page the Docker edge answers with while the server is down as unreachable', async () => {
    const { result } = reach();
    serve(() => new Response('<!doctype html><title>MDMesh recovery</title>', { status: 200, headers: { 'Content-Type': 'text/html; charset=utf-8' } }));
    expect(isUnreachable(await act(failure))).toBe(true);
    await act(failure);
    expect(result.current.reachable).toBe(false);
  });
});

describe('whether the server can be reached', () => {
  it('is lost after two requests in a row get no answer, not after one', async () => {
    const { result } = reach();
    serve(noAnswer);
    await act(failure);
    expect(result.current.reachable).toBe(true);
    await act(failure);
    expect(result.current.reachable).toBe(false);
  });

  it('is lost after one when the browser says it is offline', async () => {
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    const { result } = reach();
    serve(noAnswer);
    await act(failure);
    expect(result.current.reachable).toBe(false);
  });

  it('isn’t lost by requests the console cancelled, or by error answers', async () => {
    const { result } = reach();
    serve(() => Promise.reject(new DOMException('The operation was aborted.', 'AbortError')));
    await act(failure);
    await act(failure);
    expect(result.current.reachable).toBe(true);

    // An answer in between starts the count again.
    serve(noAnswer, () => new Response('', { status: 500 }), noAnswer);
    await act(failure);
    await act(failure);
    await act(failure);
    expect(result.current.reachable).toBe(true);
    // The 500 was the last answer.
    await act(failure);
    expect(result.current).toMatchObject({ reachable: false, lastAnswerAt: expect.any(Number) });
  });

  it('counts requests that fail together as one attempt, and lets the check that follows decide', async () => {
    vi.useFakeTimers();
    const { result } = reach();
    const fetch = serve(noAnswer);
    await act(() => Promise.all([failure('/a'), failure('/b'), failure('/c')]));
    expect(result.current.reachable).toBe(true);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(fetch).toHaveBeenCalledTimes(4);
    expect(String(fetch.mock.calls[3][0])).toContain('/public/auth/options');
    expect(result.current.reachable).toBe(false);
  });

  it('re-renders nothing on the answers that change nothing', async () => {
    let renders = 0;
    renderHook(() => {
      renders++;
      return useServerReach();
    });
    serve(OK);
    for (let i = 0; i < 3; i++) await act(() => apiClient.get('/private/x'));
    expect(renders).toBe(1);
  });

  it('checks again every 5 seconds while lost, and retries what waited once when it answers', async () => {
    vi.useFakeTimers();
    const retry = vi.fn();
    renderHook(() => useOnReconnect(retry));
    const { result } = reach();
    const fetch = serve(noAnswer);
    await act(failure);
    await act(failure);
    expect(result.current.reachable).toBe(false);
    expect(fetch).toHaveBeenCalledTimes(2);

    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(fetch).toHaveBeenCalledTimes(3);
    expect(String(fetch.mock.calls[2][0])).toContain('/public/auth/options');
    expect(result.current.reachable).toBe(false);

    serve(OK);
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(result.current.reachable).toBe(true);
    expect(retry).toHaveBeenCalledTimes(1);

    // Back for good: no more checks, and the next answer retries nothing.
    const after = serve(OK);
    await act(() => vi.advanceTimersByTimeAsync(20_000));
    expect(after).not.toHaveBeenCalled();
    await act(failure);
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('gives up on a check that hangs after 10 seconds, counts it as a failure, and checks again', async () => {
    // AbortSignal.timeout runs on jsdom's own timers, which fake timers don't reach: each budget is a signal the test
    // ends by hand.
    const budgets: [number, AbortController][] = [];
    vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms: number) => {
      const c = new AbortController();
      budgets.push([ms, c]);
      return c.signal;
    });
    vi.useFakeTimers();
    const { result } = reach();
    serve(noAnswer);
    await act(failure);
    await act(failure);
    expect(result.current.reachable).toBe(false);

    // A check that never answers, until its budget ends it.
    const fetch = vi.fn(
      (_input: RequestInfo | URL, init?: RequestInit) =>
        new Promise<Response>((_, reject) => init?.signal?.addEventListener('abort', () => reject(init.signal!.reason))),
    );
    vi.stubGlobal('fetch', fetch);
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(fetch).toHaveBeenCalledTimes(1);
    const [ms, check] = budgets[budgets.length - 1];
    expect(ms).toBe(10_000);
    await act(async () => check.abort(new DOMException('no answer', 'TimeoutError')));
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(result.current.reachable).toBe(false);
  });

  it('checks again a second after a single failure, so a page that makes one request learns soon', async () => {
    vi.useFakeTimers();
    const { result } = reach();
    const fetch = serve(noAnswer);
    await act(failure);
    expect(result.current.reachable).toBe(true);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(result.current.reachable).toBe(false);
  });

  it('checks at once when the browser comes back online', async () => {
    const { result } = reach();
    serve(noAnswer);
    await act(failure);
    await act(failure);
    const fetch = serve(OK);
    await act(async () => {
      window.dispatchEvent(new Event('online'));
      await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    });
    expect(result.current.reachable).toBe(true);
  });

  it('runs one check at a time, however often it is asked', async () => {
    serve(noAnswer);
    await act(failure);
    await act(failure);
    const fetch = serve(() => new Promise<Response>(() => undefined));
    act(() => {
      window.dispatchEvent(new Event('online'));
      window.dispatchEvent(new Event('online'));
    });
    expect(fetch).toHaveBeenCalledTimes(1);
  });
});
