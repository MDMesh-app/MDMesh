import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { SearchInput } from './Input';
import { Modal } from './Modal';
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

function ModalWithSearch({
  initial = '',
  dirty = false,
  disabled,
  readOnly,
  onClose,
}: {
  initial?: string;
  dirty?: boolean;
  disabled?: boolean;
  readOnly?: boolean;
  onClose: () => void;
}) {
  const [value, setValue] = useState(initial);
  return (
    <Modal open onClose={onClose} dirty={dirty} title="Filter dialog">
      <SearchInput
        aria-label="Filter permissions"
        value={value}
        onChange={setValue}
        disabled={disabled}
        readOnly={readOnly}
      />
    </Modal>
  );
}

describe('SearchInput', () => {
  it('hides the clear button when empty, and clears while keeping focus when clicked', () => {
    render(<ControlledSearch />);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();

    const input = screen.getByRole('searchbox', { name: 'Filter items' });
    fireEvent.change(input, { target: { value: 'warehouse' } });
    const clear = screen.getByRole('button', { name: 'Clear search' });

    fireEvent.click(clear);
    expect((input as HTMLInputElement).value).toBe('');
    expect(document.activeElement).toBe(input);
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();
  });

  it('hides the clear button when disabled or read-only even with a non-empty value', () => {
    const disabledView = render(<ControlledSearch initial="locked" disabled />);
    expect((screen.getByRole('searchbox', { name: 'Filter items' }) as HTMLInputElement).value).toBe('locked');
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();
    disabledView.unmount();

    render(<ControlledSearch initial="readonly" readOnly />);
    expect((screen.getByRole('searchbox', { name: 'Filter items' }) as HTMLInputElement).value).toBe('readonly');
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

  it('clears on Escape inside a real Radix Modal without closing it, then closes on a second Escape', () => {
    const onClose = vi.fn();
    render(<ModalWithSearch initial="edit" onClose={onClose} />);

    const input = screen.getByRole('searchbox', { name: 'Filter permissions' });
    input.focus();
    fireEvent.keyDown(input, { key: 'Escape' });
    expect((input as HTMLInputElement).value).toBe('');
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.keyDown(input, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('clears on Escape inside a dirty Modal without opening the discard prompt, and prompts on second Escape', () => {
    const onClose = vi.fn();
    render(<ModalWithSearch initial="edit" dirty onClose={onClose} />);

    const input = screen.getByRole('searchbox', { name: 'Filter permissions' });
    input.focus();
    fireEvent.keyDown(input, { key: 'Escape' });
    expect((input as HTMLInputElement).value).toBe('');
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Keep editing' })).toBeNull();

    fireEvent.keyDown(input, { key: 'Escape' });
    expect(screen.getByRole('button', { name: 'Keep editing' })).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('lets Escape close the Modal when a populated search is read-only', () => {
    const onClose = vi.fn();
    render(<ModalWithSearch initial="locked" readOnly onClose={onClose} />);

    const input = screen.getByRole('searchbox', { name: 'Filter permissions' });
    input.focus();
    fireEvent.keyDown(input, { key: 'Escape' });
    expect((input as HTMLInputElement).value).toBe('locked');
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('does not clear a committed search when Escape cancels an IME composition', () => {
    render(<ControlledSearch initial="tokyo" />);
    const input = screen.getByRole('searchbox', { name: 'Filter items' });

    const composing = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true, isComposing: true });
    input.dispatchEvent(composing);
    expect((input as HTMLInputElement).value).toBe('tokyo');

    const imeKeyCode = new KeyboardEvent('keydown', { key: 'Escape', keyCode: 229, bubbles: true, cancelable: true });
    input.dispatchEvent(imeKeyCode);
    expect((input as HTMLInputElement).value).toBe('tokyo');
  });
});
