// Settings → Updates loads the Markdown reader (data/feedNotes.ts, a chunk of its own) only for an update with notes,
// and shows the notes as their plain text when the chunk can't load. Here the chunk never loads.
import { screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { UpdateStatus } from '../../api/updates';
import { renderInConsole, settled, stubApi } from '../../test/console';
import { UpdatesSection } from './UpdatesSection';

const reader = vi.hoisted(() => ({ imports: 0 }));
vi.mock('../../data/feedNotes', () => {
  reader.imports++;
  throw new Error('chunk failed to load');
});

const STATUS = {
  current: '0.3.7', latest: '0.3.8', updateAvailable: true, verified: true, channel: 'stable', checkedAt: Date.now(),
  error: null, apply: null, auto: false, apk: null,
  release: { notes: null, url: 'https://github.com/MDMesh-app/MDMesh/releases/tag/v0.3.8', publishedAt: null },
} as unknown as UpdateStatus;

async function show(notes: string | null) {
  stubApi();
  const status = { ...STATUS, release: { ...STATUS.release!, notes } } as UpdateStatus;
  const sup = { status, loaded: true, reachable: true, refresh: async () => {}, setStatus: () => {}, patch: () => {} };
  renderInConsole(<UpdatesSection id="updates" sup={sup} rolloutHref="#agent-rollout" rollout={null} />, { path: '/settings' });
  await settled();
}

describe('Settings → Updates: the notes reader', () => {
  it('is not loaded for an update without notes', async () => {
    await show(null);
    expect(screen.getByRole('button', { name: 'Update server and console' })).toBeTruthy();
    expect(reader.imports).toBe(0);
  });

  it('shows the notes as written, and the update, when it can’t load', async () => {
    await show('v0.3.8\n\nFixes\n- A **fix**.\n- Another.');
    const plain = await screen.findByText(/A \*\*fix\*\*\./);
    expect(plain.classList).toContain('v2-relnotes__plain');
    expect(plain.textContent).toBe('v0.3.8\n\nFixes\n- A **fix**.\n- Another.');
    expect(reader.imports).toBeGreaterThan(0);
    expect(screen.getByText(/is ready/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Update server and console' })).toBeTruthy();
  });
});
