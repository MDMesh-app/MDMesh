import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { CONFIG_FIELDS, type FieldDef } from '../../data/configFields';
import { render } from '../../test/render';
import { TriStateMatrix } from './TriStateMatrix';

function field(key: string): FieldDef {
  const def = CONFIG_FIELDS.find((f) => f.key === key);
  if (!def) throw new Error(`Missing CONFIG_FIELDS entry: ${key}`);
  return def;
}

describe('TriStateMatrix', () => {
  it('renders semantic active tones for standard, inverted (disable*), and USB debugging policies', () => {
    const onChange = vi.fn();
    render(
      <TriStateMatrix
        idPrefix="m"
        onChange={onChange}
        items={[
          { def: field('camera'), value: false, changed: true },
          { def: field('disableScreenshots'), value: true },
          { def: field('usbDebugging'), value: true, below: <div role="note">ADB warning</div> },
          { def: field('usbStorage'), value: null },
        ]}
      />,
    );

    const cameraGroup = screen.getByRole('radiogroup', { name: 'Camera' });
    const cameraBlock = within(cameraGroup).getByRole('radio', { name: 'Block' });
    expect(cameraBlock.getAttribute('aria-checked')).toBe('true');
    expect(cameraBlock.classList.contains('is-on-block')).toBe(true);
    expect(screen.getByText('Changed')).toBeTruthy();

    // Inverted disableScreenshots: true means Block (alert tone).
    const ssGroup = screen.getByRole('radiogroup', { name: 'Screenshots' });
    const ssBlock = within(ssGroup).getByRole('radio', { name: 'Block' });
    expect(ssBlock.getAttribute('aria-checked')).toBe('true');
    expect(ssBlock.classList.contains('is-on-block')).toBe(true);

    // usbDebugging: true means On (allow tone), with below slot rendered.
    const adbGroup = screen.getByRole('radiogroup', { name: 'USB debugging' });
    const adbOn = within(adbGroup).getByRole('radio', { name: 'On' });
    expect(adbOn.getAttribute('aria-checked')).toBe('true');
    expect(adbOn.classList.contains('is-on-allow')).toBe(true);
    expect(screen.getByRole('note').textContent).toBe('ADB warning');

    // usbStorage: null means Not managed (neutral tone).
    const usbGroup = screen.getByRole('radiogroup', { name: 'USB storage' });
    const usbNone = within(usbGroup).getByRole('radio', { name: 'Not managed' });
    expect(usbNone.getAttribute('aria-checked')).toBe('true');
    expect(usbNone.classList.contains('is-on-none')).toBe(true);

    fireEvent.click(within(cameraGroup).getByRole('radio', { name: 'Allow' }));
    expect(onChange).toHaveBeenCalledWith('camera', true);

    fireEvent.click(within(ssGroup).getByRole('radio', { name: 'Allow' }));
    expect(onChange).toHaveBeenCalledWith('disableScreenshots', false);
  });

  it('supports keyboard ArrowRight, ArrowLeft, Home, and End navigation with roving tabindex', () => {
    const onChange = vi.fn();
    render(
      <TriStateMatrix
        idPrefix="kb"
        onChange={onChange}
        items={[{ def: field('camera'), value: null }]}
      />,
    );

    const group = screen.getByRole('radiogroup', { name: 'Camera' });
    const [none, allow, block] = within(group).getAllByRole('radio');
    expect(none.tabIndex).toBe(0);
    expect(allow.tabIndex).toBe(-1);
    expect(block.tabIndex).toBe(-1);

    none.focus();
    fireEvent.keyDown(none, { key: 'ArrowRight' });
    expect(onChange).toHaveBeenLastCalledWith('camera', true);
    expect(document.activeElement).toBe(allow);

    fireEvent.keyDown(allow, { key: 'End' });
    expect(onChange).toHaveBeenLastCalledWith('camera', false);
    expect(document.activeElement).toBe(block);

    fireEvent.keyDown(block, { key: 'Home' });
    expect(onChange).toHaveBeenLastCalledWith('camera', null);
    expect(document.activeElement).toBe(none);

    fireEvent.keyDown(none, { key: 'ArrowLeft' });
    expect(onChange).toHaveBeenLastCalledWith('camera', false);
    expect(document.activeElement).toBe(block);
  });

  it('respects disabled read-only mode and ignores clicks and keyboard input', () => {
    const onChange = vi.fn();
    render(
      <TriStateMatrix
        idPrefix="ro"
        disabled
        onChange={onChange}
        items={[{ def: field('camera'), value: false, changed: true }]}
      />,
    );

    const group = screen.getByRole('radiogroup', { name: 'Camera' });
    expect(group.getAttribute('aria-disabled')).toBe('true');
    // Changed chips are suppressed in read-only mode.
    expect(screen.queryByText('Changed')).toBeNull();

    const buttons = within(group).getAllByRole<HTMLButtonElement>('radio');
    for (const btn of buttons) {
      expect(btn.disabled).toBe(true);
      expect(btn.tabIndex).toBe(-1);
    }

    fireEvent.click(buttons[0]);
    fireEvent.keyDown(buttons[2], { key: 'ArrowLeft' });
    expect(onChange).not.toHaveBeenCalled();
  });
});
