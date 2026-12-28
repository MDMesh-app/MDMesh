import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { fmtDateTime } from './format';
import { formatRelative, RelativeTime } from './RelativeTime';

describe('RelativeTime', () => {
  it('sets its digits tabular, so a tick never shifts the line', () => {
    render(<RelativeTime value={Date.now() - 20_000} seconds prefix="Updated " />);
    expect(screen.getByText(/Updated \d+s ago/).classList.contains('v2-num')).toBe(true);
  });

  it('writes yesterday in lower case, as it sits mid-sentence like the rest', () => {
    const now = Date.now();
    expect(formatRelative(now - 30 * 3_600_000, now, 'long')).toBe('yesterday');
  });

  it('shows the absolute timestamp via smooth Tooltip and keeps a persistent accessible description when closed', async () => {
    const at = Date.UTC(2026, 3, 12, 14, 30, 0);
    render(<RelativeTime value={at} />);
    const el = document.querySelector('time')!;
    expect(el.getAttribute('title')).toBeNull();
    // Accessible description is present even while the tooltip is closed.
    expect(el.getAttribute('aria-description')).toBe(fmtDateTime(at));
    fireEvent.pointerMove(el, { clientX: 80, clientY: 40, pointerType: 'mouse' });
    expect((await screen.findByRole('tooltip')).textContent).toBe(fmtDateTime(at));
  });
});
