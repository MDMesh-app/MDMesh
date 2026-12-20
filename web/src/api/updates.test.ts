// The updater's answers to an apply or a settings change, as Settings says them: its own reason, never an HTTP status
// or a browser error.
import { describe, expect, it, vi } from 'vitest';
import { applyUpdate, setAutoUpdate } from './updates';

describe('the updater’s refusals', () => {
  it('give its reason when it has one, and nothing when it has none or doesn’t answer', async () => {
    for (const call of [applyUpdate, () => setAutoUpdate(true)]) {
      vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ error: 'another update is running' }), { status: 409 })));
      expect(await call()).toEqual({ ok: false, error: 'another update is running' });
      vi.stubGlobal('fetch', vi.fn(async () => new Response('<html>Bad Gateway</html>', { status: 502 })));
      expect(await call()).toEqual({ ok: false, error: undefined });
      vi.stubGlobal('fetch', vi.fn(async () => Promise.reject(new TypeError('Failed to fetch'))));
      expect(await call()).toEqual({ ok: false });
    }
  });
});
