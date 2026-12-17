// A lost server said once, above the page (ConnectionNotice), while the cards that couldn't load wait quietly and
// load again by themselves when it answers (ErrorState).
import { act, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { reportAnswer, reportNetworkFailure } from '../api/connection';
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
    reportNetworkFailure();
    reportNetworkFailure();
  });

describe('ConnectionNotice', () => {
  it('says the server can’t be reached, and when it last answered', async () => {
    supervisor(IDLE);
    render(<SupervisorProvider><ConnectionNotice /></SupervisorProvider>);
    expect(screen.queryByRole('alert')).toBeNull();
    act(() => reportAnswer());
    lose();
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toMatch(/^Can’t reach the server\. It last answered (just now|.+ ago)\. The console keeps trying\.$/);
    act(() => reportAnswer());
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('stays out of the way while an update restarts the server', async () => {
    supervisor(APPLYING);
    render(<SupervisorProvider><ConnectionNotice /></SupervisorProvider>);
    await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    await act(async () => {});
    lose();
    expect(screen.queryByRole('alert')).toBeNull();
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
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
  });
});
