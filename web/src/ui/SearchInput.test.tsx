import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { SearchInput } from './Input';
import { render } from '../test/render';

function ControlledSearch({
  initial = '',
  disabled,
  readOnly,
  onOuterKeyDown,
}: {
  initial?: string;
  disabled?: boolean;
  readOnly?: boolean;
  onOuterKeyDown?: () => void;
}) {
  const [value, setValue] = useState(initial);
  return (
    <div onKeyDown={(e) => e.key === 'Escape' && onOuterKeyDown?.()}>
      <SearchInput
        aria-label="Filter items"
        value={value}
        onChange={setValue}
        disabled={disabled}
        readOnly={readOnly}
      />
    </div>
  );
}

describe('SearchInput', () => {
  it('hides the clear button when empty, disabled, or read-only, and clears while keeping focus when clicked', () => {
    const { rerender } = render(<ControlledSearch />);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();

    const input = screen.getByRole('searchbox', { name: 'Filter items' });
    fireEvent.change(input, { target: { value: 'warehouse' } });
    const clear = screen.getByRole('button', { name: 'Clear search' });

    fireEvent.click(clear);
    expect((input as HTMLInputElement).value).toBe('');
    expect(document.activeElement).toBe(input);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();

    rerender(<ControlledSearch initial="locked" disabled />);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();

    rerender(<ControlledSearch initial="readonly" readOnly />);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();
  });

  it('clears on Escape without bubbling when non-empty, and bubbles Escape once empty', () => {
    const onOuterEscape = vi.fn();
    render(<ControlledSearch initial="kiosk" onOuterKeyDown={onOuterEscape} />);

    const input = screen.getByRole('searchbox', { name: 'Filter items' });
    fireEvent.keyDown(input, { key: 'Escape' });
    expect((input as HTMLInputElement).value).toBe('');
    expect(onOuterEscape).not.toHaveBeenCalled();

    fireEvent.keyDown(input, { key: 'Escape' });
    expect(onOuterEscape).toHaveBeenCalledTimes(1);
  });
});
