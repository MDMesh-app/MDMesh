// The sign-in page's footer names the running version from the supervisor's public answer (signed out, that is all
// /update/status gives).
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { AuthFooter } from './AuthLayout';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it('shows the running version from the public view', async () => {
  const pub = { view: 'public', applySupported: true, current: '0.7.1', apply: null };
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) =>
    new Response(JSON.stringify(String(input).includes('/update/status') ? pub : { status: 'OK', message: null, data: {} }))));
  render(<AuthFooter showVersion />);
  expect(await screen.findByText('MDMesh 0.7.1')).toBeTruthy();
});
