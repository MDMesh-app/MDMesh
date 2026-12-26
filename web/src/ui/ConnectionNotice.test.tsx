// A lost server said once, above the page (ConnectionNotice), while the cards that couldn't load wait quietly and
// load again by themselves when it answers (ErrorState).
import { act, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { reportAnswer, reportNetworkFailure, requestMark } from '../api/connection';
import type { UpdateStatus } from '../api/updates';
import { SupervisorProvider } from '../data/useSupervisor';
import { render } from '../test/render';
import { ConnectionNotice } from './ConnectionNotice';
import { ErrorState } from './ErrorState';

const IDLE: UpdateStatus = {
  current: '0.7.0', latest: '0.7.0', updateAvailable: false, verified: true, channel: 'stable', checkedAt: 0,
  error: null, apply: null, auto: false, apk: null, applySupported: true, missedSecurity: [], release: null,
};
const APPLYING: UpdateStatus = {
  ...IDLE,
  apply: { phase: 'pulling', fromVersion: '0.7.0', toVersion: '0.7.1', trigger: 'manual', startedAt: 0, finishedAt: null, error: null },
};

function supervisor(status: UpdateStatus) {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(status), { status: 200 })));
}

const lose = () =>
  act(() => {
    reportNetworkFailure(requestMark());
    reportNetworkFailure(requestMark());
  });

describe('ConnectionNotice', () => {
  it('says the server can’t be reached, and when it last answered', async () => {
    supervisor(IDLE);
    render(<SupervisorProvider><ConnectionNotice /></SupervisorProvider>);
    act(() => reportAnswer());
    lose();
    const notice = await screen.findByText(/^Can’t reach the server\. It last answered/);
    expect(notice.textContent).toMatch(/^Can’t reach the server\. It last answered (just now|.+ ago)\. The console keeps trying\.$/);
    act(() => reportAnswer());
    expect(screen.queryByText(/Can’t reach the server/)).toBeNull();
  });

  it('is said once, politely, from a region that was there before, without the time that keeps changing', async () => {
    supervisor(IDLE);
    const { container } = render(<SupervisorProvider><ConnectionNotice /></SupervisorProvider>);
    const live = container.querySelector('[aria-live="polite"]')!;
    expect(live.textContent).toBe('');
    act(() => reportAnswer());
    lose();
    await screen.findByText(/It last answered/);
    expect(live.textContent).toBe('Can’t reach the server. The console keeps trying.');
    expect(container.querySelector('[role="alert"], [aria-live="assertive"]')).toBeNull();
    // Only the region speaks: the notice the time ticks in isn't live.
    expect(container.querySelectorAll('[aria-live], [role="status"]')).toHaveLength(1);
  });

  it('stays out of the way while an update restarts the server', async () => {
    supervisor(APPLYING);
    render(<SupervisorProvider><ConnectionNotice /></SupervisorProvider>);
    await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    await act(async () => {});
    lose();
    expect(screen.queryByText(/Can’t reach the server/)).toBeNull();
  });
});

describe('ErrorState while the server can’t be reached', () => {
  it('keeps its reason when it can’t load again by itself', () => {
    render(<ErrorState thing="the library" detail="The server can’t be reached." />);
    lose();
    expect(screen.getByRole('alert').textContent).toBe('Couldn’t load the library. The server can’t be reached.');
  });


  it('waits without a reason or Retry, and retries once by itself when the server answers', () => {
    const retry = vi.fn();
    render(<ErrorState thing="devices" detail="The server can’t be reached." onRetry={retry} />);
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
    lose();
    expect(screen.getByText('Couldn’t load devices. It loads once the server answers.')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
    expect(screen.queryByRole('alert')).toBeNull();
    act(() => reportAnswer());
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('stays quiet through that retry, so the old reason never shows once the server answers', () => {
    const { rerender } = render(<ErrorState thing="the fleet" detail="The server can’t be reached." onRetry={() => undefined} />);
    lose();
    act(() => reportAnswer());
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByText('Couldn’t load the fleet. It loads once the server answers.')).toBeTruthy();
    // The retry's own failure has its own reason, said at once.
    rerender(<ErrorState thing="the fleet" detail="The server couldn’t do this." onRetry={() => undefined} />);
    expect(screen.getByRole('alert').querySelector('.v2-errorstate__text')!.textContent).toBe(
      'Couldn’t load the fleet. The server couldn’t do this.',
    );
  });

  it('says its reason again 10 seconds after the server is back, if the retry never settled it', () => {
    vi.useFakeTimers();
    render(<ErrorState thing="the fleet" detail="The server can’t be reached." onRetry={() => undefined} />);
    lose();
    act(() => reportAnswer());
    act(() => vi.advanceTimersByTime(9_000));
    expect(screen.queryByRole('alert')).toBeNull();
    act(() => vi.advanceTimersByTime(1_000));
    expect(screen.getByRole('alert')).toBeTruthy();
    vi.useRealTimers();
  });

  it('keeps what the card still shows in the quiet line', () => {
    render(<ErrorState thing="the fleet" detail="The server can’t be reached." note="Showing the last data loaded." onRetry={() => undefined} />);
    lose();
    expect(screen.getByText(/^Couldn’t load the fleet\. It loads once the server answers\./).textContent).toBe(
      'Couldn’t load the fleet. It loads once the server answers. Showing the last data loaded.',
    );
  });
});
