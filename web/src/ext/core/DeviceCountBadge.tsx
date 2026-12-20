import { useEffect, useState } from 'react';
import { useLocation } from 'react-router';
import { searchDevices } from '../../api/devices';
import { Badge } from '../../ui/Badge';

export const DEVICE_COUNT_POLL_MS = 30_000;

/** Refresh on navigation and periodically while the console is visible. */
function useDeviceTotal(): number | null {
  const { pathname } = useLocation();
  const [total, setTotal] = useState<number | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    let pending = false;
    let timer: ReturnType<typeof setTimeout>;
    const refresh = async () => {
      if (document.hidden || pending) return;
      clearTimeout(timer);
      pending = true;
      try {
        const result = await searchDevices({ pageSize: 1 }, controller.signal);
        const count = result.devices?.totalItemsCount;
        if (!controller.signal.aborted && count != null) setTotal(count);
      } catch {
        // Keep the last successful count if the optional badge request fails.
      } finally {
        pending = false;
        if (!controller.signal.aborted && !document.hidden) timer = setTimeout(refresh, DEVICE_COUNT_POLL_MS);
      }
    };
    void refresh();
    document.addEventListener('visibilitychange', refresh);
    return () => {
      controller.abort();
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [pathname]);
  return total;
}

/** The Devices nav item's badge: the fleet size, once known. */
export function DeviceCountBadge() {
  const total = useDeviceTotal();
  return total !== null ? <Badge tone="count">{total}</Badge> : null;
}
