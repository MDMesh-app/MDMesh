// The Devices nav badge follows the fleet: it asks again on navigation, every so often while the tab is visible, and
// on return to the tab. Against a stubbed API.
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { Link } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { renderInConsole, settled, stubApi } from '../../test/console';
import { DEVICE_COUNT_POLL_MS, DeviceCountBadge } from './DeviceCountBadge';

const LOAD = { timeout: 10_000 };
const isSearch = (input: unknown) => String(input).endsWith('/rest/private/devices/search');
const fleet = (totalItemsCount: number) => ({ devices: { totalItemsCount, items: [] } });
const ok = (data: unknown) =>
  new Response(JSON.stringify({ status: 'OK', message: null, data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });

function open() {
  renderInConsole(
    <>
      <DeviceCountBadge />
      <Link to="/settings">Settings</Link>
    </>,
    { path: '/overview' },
  );
}

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

it('asks again on navigation, after a device was removed', async () => {
  let total = 1;
  stubApi((path) => (isSearch(path) ? fleet(total) : null));
  open();
  await screen.findByText('1', undefined, LOAD);

  total = 0;
  fireEvent.click(screen.getByRole('link', { name: 'Settings' }));

  await screen.findByText('0', undefined, LOAD);
  expect(screen.queryByText('1')).toBeNull();
  await settled();
});

it('polls while visible, keeps the last count when a poll fails, and asks again on return to the tab', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  const answers: Array<number | Error> = [1, 2, new Error('unavailable'), 3];
  const api = stubApi();
  api.mockImplementation(async (input) => {
    const next = isSearch(input) ? answers.shift() : undefined;
    if (next instanceof Error) throw next;
    return ok(next === undefined ? null : fleet(next));
  });
  const searches = () => api.mock.calls.filter(([input]) => isSearch(input)).length;
  const poll = () => act(() => vi.advanceTimersByTimeAsync(DEVICE_COUNT_POLL_MS));

  open();
  await screen.findByText('1', undefined, LOAD);
  await poll();
  await screen.findByText('2', undefined, LOAD);
  await poll();
  await waitFor(() => expect(searches()).toBe(3), LOAD);
  expect(screen.getByText('2')).toBeTruthy();

  // Hidden: the next poll asks nothing.
  hidden.mockReturnValue(true);
  await poll();
  expect(searches()).toBe(3);

  hidden.mockReturnValue(false);
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await screen.findByText('3', undefined, LOAD);
  vi.useRealTimers();
  await settled();
});

it('drops an answer to a question asked before the navigation', async () => {
  let release: (() => void) | undefined;
  const api = stubApi((path) => (isSearch(path) ? fleet(0) : null));
  const answer = api.getMockImplementation()!;
  // The first search is held until after the navigation's search has answered.
  let first = true;
  api.mockImplementation(async (input, init) => {
    if (!isSearch(input) || !first) return answer(input, init);
    first = false;
    await new Promise<void>((r) => {
      release = r;
    });
    return ok(fleet(1));
  });
  open();
  await waitFor(() => expect(release).toBeTypeOf('function'), LOAD);

  fireEvent.click(screen.getByRole('link', { name: 'Settings' }));
  await screen.findByText('0', undefined, LOAD);

  const held = api.mock.calls.find(([input]) => isSearch(input))!;
  expect(held[1]?.signal?.aborted).toBe(true);
  // The aborted call no longer counts for settled(): wait out the stub's network delay (25 ms) so its answer lands.
  release!();
  await act(() => new Promise((r) => setTimeout(r, 100)));
  expect(screen.queryByText('1')).toBeNull();
  await settled();
});
