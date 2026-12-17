import { useState } from 'react';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Button } from './Button';
import { Modal } from './Modal';
import { Tooltip } from './Tooltip';
import { render } from '../test/render';

/** A tooltip'd button that goes busy while its confirmation dialog runs (Reset passcode, Factory reset). */
function BusyAction() {
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  return (
    <>
      <Tooltip content="Sends a new passcode">
        <Button disabled={busy} onClick={() => setOpen(true)}>
          Reset passcode
        </Button>
      </Tooltip>
      <Button onClick={() => setBusy((b) => !b)}>Toggle busy</Button>
      <Modal open={open} onClose={() => setOpen(false)} title="Reset passcode">
        <button type="button" onClick={() => setBusy((b) => !b)}>
          Work
        </button>
      </Modal>
    </>
  );
}

describe('Tooltip around a control that can be disabled', () => {
  it('keeps the same control when disabled flips, with the tip as its description', () => {
    render(<BusyAction />);
    const button = screen.getByRole('button', { name: 'Reset passcode' });
    const described = button.getAttribute('aria-describedby')!;
    expect(document.getElementById(described)?.textContent).toBe('Sends a new passcode');
    fireEvent.click(screen.getByRole('button', { name: 'Toggle busy' }));
    expect(screen.getByRole('button', { name: 'Reset passcode' })).toBe(button);
    expect(button).toHaveProperty('disabled', true);
    fireEvent.click(screen.getByRole('button', { name: 'Toggle busy' }));
    expect(screen.getByRole('button', { name: 'Reset passcode' })).toBe(button);
    button.focus();
    expect(document.activeElement).toBe(button);
  });

  it('a dialog still returns focus to it after it was disabled and enabled meanwhile', async () => {
    render(<BusyAction />);
    const button = screen.getByRole('button', { name: 'Reset passcode' });
    button.focus();
    fireEvent.click(button);
    const dialog = await screen.findByRole('dialog', { name: 'Reset passcode' });
    const work = dialog.querySelector('button:not([aria-label])') as HTMLElement;
    act(() => work.click());
    act(() => work.click());
    fireEvent.keyDown(document.activeElement as HTMLElement, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(button));
  });
});

describe('Tooltip placement', () => {
  const tip = () => document.querySelector<HTMLElement>('.v2-tooltip');
  const hover = (el: Element, x: number, y: number, pointerType = 'mouse') =>
    fireEvent.pointerMove(el, { clientX: x, clientY: y, pointerType });
  /** Answers `matches` for the queries given, as a browser with those settings would. */
  function mediaMatching(...queries: string[]) {
    const plain = window.matchMedia;
    const set = (value: typeof plain) => Object.defineProperty(window, 'matchMedia', { configurable: true, value });
    set((query: string) => ({ ...plain(query), matches: queries.includes(query) }));
    return () => set(plain);
  }

  it('opened by the pointer, starts below-right of it and follows it', async () => {
    render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    hover(screen.getByRole('button', { name: 'Glyph' }), 100, 50);
    expect((await screen.findByRole('tooltip')).textContent).toBe('Kiosk');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(true);
    expect(tip()!.style.transform).toBe('translate3d(112px, 70px, 0px)');
    hover(screen.getByRole('button', { name: 'Glyph' }), 140, 60);
    await waitFor(() => expect(tip()!.style.transform).toBe('translate3d(152px, 80px, 0px)'));
  });

  it('keeps inside the window, and goes above the pointer when there is no room below', async () => {
    const size = Object.getOwnPropertyDescriptors(HTMLElement.prototype);
    Object.defineProperty(HTMLElement.prototype, 'offsetWidth', { configurable: true, get: () => 80 });
    Object.defineProperty(HTMLElement.prototype, 'offsetHeight', { configurable: true, get: () => 24 });
    try {
      render(
        <Tooltip content="Kiosk">
          <button type="button">Glyph</button>
        </Tooltip>,
      );
      hover(screen.getByRole('button', { name: 'Glyph' }), window.innerWidth - 4, window.innerHeight - 8);
      await screen.findByRole('tooltip');
      // x: the window less the tip and 8px; y: the tip's height and 10px above the pointer.
      expect(tip()!.style.transform).toBe(
        `translate3d(${window.innerWidth - 88}px, ${window.innerHeight - 8 - 34}px, 0px)`,
      );
    } finally {
      Object.defineProperty(HTMLElement.prototype, 'offsetWidth', size.offsetWidth);
      Object.defineProperty(HTMLElement.prototype, 'offsetHeight', size.offsetHeight);
    }
  });

  it('opened by keyboard focus, sits beside the control and stays put', async () => {
    render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    fireEvent.keyDown(document.body, { key: 'Tab' });
    act(() => screen.getByRole('button', { name: 'Glyph' }).focus());
    expect((await screen.findByRole('tooltip')).textContent).toBe('Kiosk');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(false);
    expect(tip()!.style.transform).toBe('');
  });

  it('with reduced motion, sits beside the control even when the pointer opened it', async () => {
    const restore = mediaMatching('(prefers-reduced-motion: reduce)');
    try {
      render(
        <Tooltip content="Kiosk">
          <button type="button">Glyph</button>
        </Tooltip>,
      );
      hover(screen.getByRole('button', { name: 'Glyph' }), 100, 50);
      await screen.findByRole('tooltip');
      expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(false);
      expect(tip()!.style.transform).toBe('');
    } finally {
      restore();
    }
  });

  it('opens none for touch', async () => {
    render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    hover(screen.getByRole('button', { name: 'Glyph' }), 100, 50, 'touch');
    await act(() => new Promise((r) => setTimeout(r, 600)));
    expect(screen.queryByRole('tooltip')).toBeNull();
  });
});
