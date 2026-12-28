import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { useState } from 'react';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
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

  it('opened by keyboard focus after the pointer was on the control, sits beside it', async () => {
    render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    const glyph = screen.getByRole('button', { name: 'Glyph' });
    hover(glyph, 100, 50);
    await screen.findByRole('tooltip');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(true);
    fireEvent.pointerLeave(glyph, { pointerType: 'mouse' });
    await waitFor(() => expect(tip()).toBeNull());
    fireEvent.keyDown(document.body, { key: 'Tab' });
    act(() => glyph.focus());
    await screen.findByRole('tooltip');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(false);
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

  /** Overlay.css's style rules, as a CSS parser reads them. */
  function overlayRules() {
    // Read from disk: Vitest hands CSS imports (even ?raw) to its CSS pipeline, which empties them.
    const style = document.createElement('style');
    style.textContent = readFileSync(resolve(import.meta.dirname, 'Overlay.css'), 'utf8');
    document.head.append(style);
    try {
      return ([...style.sheet!.cssRules] as CSSStyleRule[]).filter((r) => r.selectorText);
    } finally {
      style.remove();
    }
  }
  /** The declarations, with their priority, of Overlay.css's rule that matches `el` and sets `prop`. */
  function overlayRule(el: Element, prop: string) {
    document.body.classList.add('v2'); // as in index.html, where the portals land
    const rules = overlayRules().filter((r) => r.style.getPropertyValue(prop) && el.matches(r.selectorText));
    document.body.classList.remove('v2');
    expect(rules).toHaveLength(1);
    const { style: s } = rules[0];
    const decls: Record<string, string> = {};
    for (const p of s) decls[p] = `${s.getPropertyValue(p)} ${s.getPropertyPriority(p)}`.trim();
    return decls;
  }

  it('trails inside Radix’s placed wrapper, which Overlay.css sets aside and keeps off the pointer', async () => {
    render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    hover(screen.getByRole('button', { name: 'Glyph' }), 100, 50);
    await screen.findByRole('tooltip');
    // Radix's side of the contract: the tip's parent is its wrapper, placed by an inline transform.
    const wrapper = tip()!.parentElement!;
    expect(wrapper.hasAttribute('data-radix-popper-content-wrapper')).toBe(true);
    expect(wrapper.style.transform).not.toBe('');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(true);
    // Ours: the wrapper's transform set aside, and neither it nor the tip takes the pointer, over inline styles too.
    expect(overlayRule(wrapper, 'transform')).toMatchObject({
      transform: 'none important',
      'pointer-events': 'none important',
    });
  });

  it('keeps off the pointer in a dialog, where Radix gives the tip pointer-events: auto inline', async () => {
    render(
      <Modal open onClose={() => {}} title="Run action">
        <Tooltip content="Reboots the device">
          <button type="button">Reboot</button>
        </Tooltip>
      </Modal>,
    );
    hover(await screen.findByRole('button', { name: 'Reboot' }), 100, 50);
    await screen.findByRole('tooltip');
    expect(tip()!.classList.contains('v2-tooltip--follow')).toBe(true);
    expect(tip()!.style.pointerEvents).toBe('auto');
    expect(overlayRule(tip()!, 'pointer-events')).toMatchObject({ 'pointer-events': 'none important' });
  });

  // The spies and stubbed globals below are undone after each test by the shared teardown (test/dom.ts).
  it('stops its frame and its listeners when it closes, and when it unmounts', async () => {
    const raf = vi.spyOn(window, 'requestAnimationFrame');
    const cancel = vi.spyOn(window, 'cancelAnimationFrame');
    // The pointer and resize listeners still attached, on the document and the window.
    const live = new Set<unknown>();
    for (const [target, type] of [
      [document, 'pointermove'],
      [window, 'resize'],
    ] as const) {
      const add = target.addEventListener.bind(target);
      const remove = target.removeEventListener.bind(target);
      vi.spyOn(target, 'addEventListener').mockImplementation((t, fn, opts) => {
        if (t === type) live.add(fn);
        add(t, fn, opts);
      });
      vi.spyOn(target, 'removeEventListener').mockImplementation((t, fn, opts) => {
        if (t === type) live.delete(fn);
        remove(t, fn, opts);
      });
    }
    /** Opens the tip, then moves the pointer so a frame is waiting; returns that frame. */
    const openMoving = async () => {
      const glyph = screen.getByRole('button', { name: 'Glyph' });
      fireEvent.pointerLeave(glyph, { pointerType: 'mouse' });
      hover(glyph, 100, 50);
      await screen.findByRole('tooltip');
      expect(live.size).toBeGreaterThan(0);
      hover(glyph, 140, 60);
      return raf.mock.results[raf.mock.results.length - 1].value as number;
    };
    const { unmount } = render(
      <Tooltip content="Kiosk">
        <button type="button">Glyph</button>
      </Tooltip>,
    );
    let frame = await openMoving();
    fireEvent.keyDown(document.body, { key: 'Escape' });
    await waitFor(() => expect(tip()).toBeNull());
    expect(cancel).toHaveBeenCalledWith(frame);
    expect(live.size).toBe(0);

    frame = await openMoving();
    unmount();
    expect(cancel).toHaveBeenCalledWith(frame);
    expect(live.size).toBe(0);
  });

  it('measures again when the window or the tip changes size, so it stays inside', async () => {
    const observed: Array<[Element, ResizeObserverCallback, ResizeObserver]> = [];
    vi.stubGlobal(
      'ResizeObserver',
      class {
        constructor(private readonly cb: ResizeObserverCallback) {}
        observe(el: Element) {
          observed.push([el, this.cb, this as unknown as ResizeObserver]);
        }
        unobserve() {}
        disconnect() {}
      },
    );
    const size = Object.getOwnPropertyDescriptors(HTMLElement.prototype);
    let width = 80;
    Object.defineProperty(HTMLElement.prototype, 'offsetWidth', { configurable: true, get: () => width });
    Object.defineProperty(HTMLElement.prototype, 'offsetHeight', { configurable: true, get: () => 24 });
    const innerWidth = window.innerWidth;
    try {
      render(
        <Tooltip content="Kiosk">
          <button type="button">Glyph</button>
        </Tooltip>,
      );
      hover(screen.getByRole('button', { name: 'Glyph' }), 500, 50);
      await screen.findByRole('tooltip');
      expect(tip()!.style.transform).toBe('translate3d(512px, 70px, 0px)');
      // The window narrows to 560: the tip (80) moves in to 8px from its edge.
      Object.defineProperty(window, 'innerWidth', { configurable: true, value: 560 });
      fireEvent(window, new Event('resize'));
      await waitFor(() => expect(tip()!.style.transform).toBe('translate3d(472px, 70px, 0px)'));
      // Its text grows to 200 wide: it moves in again.
      width = 200;
      act(() => observed.filter(([el]) => el === tip()).forEach(([, cb, ro]) => cb([], ro)));
      await waitFor(() => expect(tip()!.style.transform).toBe('translate3d(352px, 70px, 0px)'));
    } finally {
      Object.defineProperty(window, 'innerWidth', { configurable: true, value: innerWidth });
      Object.defineProperty(HTMLElement.prototype, 'offsetWidth', size.offsetWidth);
      Object.defineProperty(HTMLElement.prototype, 'offsetHeight', size.offsetHeight);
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

function walkTsx(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name !== '__fixtures__') walkTsx(full, out);
    } else if (name.endsWith('.tsx') && !name.includes('.test.')) {
      out.push(full);
    }
  }
  return out;
}

describe('Tooltip adoption guardrail', () => {
  it('forbids native HTML title= on timestamps, buttons, badges, and spans in console UI', () => {
    const srcRoot = resolve(import.meta.dirname, '..');
    const roots = ['ui', 'pages', 'ext'].map((d) => join(srcRoot, d));
    const nativeTitleTag = /<(time|span|button|Badge|Button|IconButton)\b[^>]*\btitle=/g;
    const hits: string[] = [];
    for (const root of roots) {
      for (const file of walkTsx(root)) {
        const text = readFileSync(file, 'utf8');
        for (const m of text.matchAll(nativeTitleTag)) {
          const line = text.slice(0, m.index).split('\n').length;
          hits.push(`${relative(srcRoot, file)}:${line}: ${m[0].replace(/\s+/g, ' ').slice(0, 80)}`);
        }
      }
    }
    expect(hits).toEqual([]);
  });
});
