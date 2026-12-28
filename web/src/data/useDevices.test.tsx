import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { clearSwr } from './swrCache';
import { useDevices } from './useDevices';
import { settled, stubApi } from '../test/console';

const ALPHA = { id: 1, number: 'ALPHA-1', lastUpdate: Date.now() };
const BETA = { id: 2, number: 'BETA-2', lastUpdate: Date.now() };

afterEach(() => {
  clearSwr();
  vi.restoreAllMocks();
});

function Probe() {
  const { devices, query, known, error, reload } = useDevices('alpha', 50);
  return (
    <div>
      <span data-testid="query">{query}</span>
      <span data-testid="known">{String(known)}</span>
      <span data-testid="error">{error ?? ''}</span>
      <span data-testid="list">{devices.map((d) => d.number).join(',')}</span>
      <button type="button" onClick={() => void reload('beta')}>
        Load beta
      </button>
      <button type="button" onClick={() => void reload('alpha')}>
        Load alpha
      </button>
      <button type="button" onClick={() => void reload('gamma')}>
        Load gamma
      </button>
      <button type="button" onClick={() => void reload('foo:av=0.6.5')}>
        Load literal-av
      </button>
      <button type="button" onClick={() => void reload('foo', '0.6.5')}>
        Load filtered-av
      </button>
      <button
        type="button"
        onClick={() =>
          void reload('dock', {
            configurationId: 3,
            groupId: 10,
            androidVersion: '14',
            kioskMode: true,
            agentVersion: '0.7.0',
          })
        }
      >
        Load server-facets
      </button>
    </div>
  );
}

describe('useDevices SWR cache & error path', () => {
  it('hydrates matching warm cache on reload so a refresh error never pairs stale devices from another query', async () => {
    let failNext = false;
    const fetch = stubApi((_path, init) => {
      const body = init?.body ? JSON.parse(String(init.body)) : {};
      if (body.value === 'beta') return { devices: { items: [BETA], totalItemsCount: 1 }, configurations: {} };
      return { devices: { items: [ALPHA], totalItemsCount: 1 }, configurations: {} };
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (failNext) return Promise.resolve(new Response('', { status: 500 }));
      return base(input, init);
    });

    render(<Probe />);
    await waitFor(() => expect(screen.getByTestId('list').textContent).toBe('ALPHA-1'));
    await settled();

    // Warm 'beta' cache, then return to 'alpha'.
    fireEvent.click(screen.getByRole('button', { name: 'Load beta' }));
    await waitFor(() => expect(screen.getByTestId('list').textContent).toBe('BETA-2'));
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Load alpha' }));
    await waitFor(() => expect(screen.getByTestId('list').textContent).toBe('ALPHA-1'));
    await settled();

    // Now fail network on 'beta' (which IS warm): devices must immediately match 'beta', not remain 'ALPHA-1'.
    failNext = true;
    fireEvent.click(screen.getByRole('button', { name: 'Load beta' }));
    await waitFor(() => expect(screen.getByTestId('error').textContent).not.toBe(''));
    expect(screen.getByTestId('query').textContent).toBe('beta');
    expect(screen.getByTestId('list').textContent).toBe('BETA-2');
    expect(screen.getByTestId('known').textContent).toBe('true');

    // Failing on an uncached query 'gamma' clears devices so 'BETA-2' is never shown under 'gamma'.
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Load gamma' }));
    });
    await waitFor(() => expect(screen.getByTestId('query').textContent).toBe('gamma'));
    expect(screen.getByTestId('list').textContent).toBe('');
    expect(screen.getByTestId('known').textContent).toBe('false');
  });

  it('keeps SWR keys unambiguous when search value contains :av=', async () => {
    let failNext = false;
    const fetch = stubApi((_path, init) => {
      const body = init?.body ? JSON.parse(String(init.body)) : {};
      if (body.value === 'foo:av=0.6.5' && !body.agentVersion) {
        return { devices: { items: [ALPHA], totalItemsCount: 1 }, configurations: {} };
      }
      if (body.value === 'foo' && body.agentVersion === '0.6.5') {
        return { devices: { items: [BETA], totalItemsCount: 1 }, configurations: {} };
      }
      return { devices: { items: [], totalItemsCount: 0 }, configurations: {} };
    });
    const base = fetch.getMockImplementation()!;
    fetch.mockImplementation((input, init) => {
      if (failNext) return Promise.resolve(new Response('', { status: 500 }));
      return base(input, init);
    });

    render(<Probe />);
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Load literal-av' }));
    await waitFor(() => expect(screen.getByTestId('list').textContent).toBe('ALPHA-1'));
    await settled();

    // Failing on { value: 'foo', agentVersion: '0.6.5' } must NOT hydrate ALPHA-1 from 'foo:av=0.6.5'.
    failNext = true;
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Load filtered-av' }));
    });
    await waitFor(() => expect(screen.getByTestId('query').textContent).toBe('foo'));
    expect(screen.getByTestId('list').textContent).toBe('');
    expect(screen.getByTestId('known').textContent).toBe('false');
  });

  it('forwards configurationId, groupId, androidVersion, kioskMode, and agentVersion into /devices/search', async () => {
    const bodies: Array<Record<string, unknown>> = [];
    stubApi((_path, init) => {
      if (init?.body) bodies.push(JSON.parse(String(init.body)) as Record<string, unknown>);
      return { devices: { items: [ALPHA], totalItemsCount: 1 }, configurations: {} };
    });

    render(<Probe />);
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Load server-facets' }));
    await settled();

    expect(bodies[bodies.length - 1]).toMatchObject({
      value: 'dock',
      configurationId: 3,
      groupId: 10,
      androidVersion: '14',
      kioskMode: true,
      agentVersion: '0.7.0',
    });
  });
});
