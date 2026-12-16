import { act, fireEvent, render, screen } from '@testing-library/react';
import { Link, MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { searchDevices, type DeviceListView } from '../../api/devices';
import { DeviceCountBadge } from './DeviceCountBadge';

vi.mock('../../api/devices', () => ({ searchDevices: vi.fn() }));
const search = vi.mocked(searchDevices);
const result = (totalItemsCount: number): DeviceListView => ({ devices: { totalItemsCount, items: [] } });

function open() {
  return render(
    <MemoryRouter initialEntries={['/overview']}>
      <DeviceCountBadge />
      <Link to="/settings">Settings</Link>
    </MemoryRouter>,
  );
}

afterEach(() => {
  search.mockReset();
  vi.useRealTimers();
});

it('updates the persistent badge when navigating after a device is removed', async () => {
  search.mockResolvedValueOnce(result(1)).mockResolvedValueOnce(result(0));
  open();
  await screen.findByText('1');

  fireEvent.click(screen.getByRole('link', { name: 'Settings' }));

  await screen.findByText('0');
  expect(screen.queryByText('1')).toBeNull();
});

it('refreshes in place and retains the last count after a failed refresh', async () => {
  vi.useFakeTimers();
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  search.mockResolvedValueOnce(result(1)).mockResolvedValueOnce(result(2))
    .mockRejectedValueOnce(new Error('unavailable')).mockResolvedValueOnce(result(3));
  await act(async () => { open(); });
  expect(screen.getByText('1')).toBeTruthy();
  await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
  expect(screen.getByText('2')).toBeTruthy();
  await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
  expect(screen.getByText('2')).toBeTruthy();

  hidden.mockReturnValue(true);
  await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
  expect(search).toHaveBeenCalledTimes(3);
  hidden.mockReturnValue(false);
  await act(async () => { fireEvent(document, new Event('visibilitychange')); });
  expect(screen.getByText('3')).toBeTruthy();
});

it('ignores an older request when navigation has already refreshed the count', async () => {
  let finishOld!: (value: DeviceListView) => void;
  search.mockReturnValueOnce(new Promise((resolve) => { finishOld = resolve; }))
    .mockResolvedValueOnce(result(0));
  open();
  fireEvent.click(screen.getByRole('link', { name: 'Settings' }));
  await screen.findByText('0');

  await act(async () => { finishOld(result(1)); });
  expect(search.mock.calls[0][1]?.aborted).toBe(true);
  expect(screen.queryByText('1')).toBeNull();
});
