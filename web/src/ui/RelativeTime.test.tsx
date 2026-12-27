import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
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
});
