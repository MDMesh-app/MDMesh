import { useState } from 'react';
import { act, fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { Collapse, Reveal } from './Reveal';
import { MOTION_QUERY } from './useMediaQuery';
import { render } from '../test/render';

describe('Reveal', () => {
  it('keeps its content mounted while closed, but out of the tab order and the accessibility tree', () => {
    const { rerender } = render(
      <Reveal open={false} id="more">
        <input aria-label="Network name" defaultValue="Office" />
      </Reveal>,
    );
    const box = document.getElementById('more')!;
    expect(box.hasAttribute('inert')).toBe(true);
    expect(box.getAttribute('aria-hidden')).toBe('true');
    expect(screen.queryByRole('textbox', { name: 'Network name' })).toBeNull();

    rerender(
      <Reveal open id="more">
        <input aria-label="Network name" defaultValue="Office" />
      </Reveal>,
    );
    expect(box.hasAttribute('inert')).toBe(false);
    expect(box.hasAttribute('aria-hidden')).toBe(false);
    expect((screen.getByRole('textbox', { name: 'Network name' }) as HTMLInputElement).value).toBe('Office');
  });
});

describe('Collapse', () => {
  const motion = (on: boolean) =>
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) => ({ matches: on && q === MOTION_QUERY, media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
    );
  // jsdom has no AnimationEvent, so React listens for the prefixed name there.
  const animationEnd = (el: Element) => fireEvent(el, new Event('webkitAnimationEnd', { bubbles: true }));
  const box = (c: HTMLElement) => c.querySelector('.v2-collapse');

  // The Overview's "Later" took the notice out in one frame and the page under it jumped up by its height.
  it('folds away showing what it last showed, out of reach, and goes once its animation ends', () => {
    motion(true);
    const notice = (show: boolean) => (
      <Collapse show={show}>{show ? <button type="button">Later</button> : null}</Collapse>
    );
    const { rerender, container } = render(notice(true));
    expect(box(container)?.classList.contains('is-entering')).toBe(false); // there from the first draw: no motion
    rerender(notice(false));
    const leaving = box(container)!;
    expect(leaving.classList).toContain('is-leaving');
    expect(leaving.textContent).toBe('Later');
    expect(leaving.hasAttribute('inert')).toBe(true);
    expect(leaving.getAttribute('aria-hidden')).toBe('true');
    expect(screen.queryByRole('button', { name: 'Later' })).toBeNull();
    // An animation of something inside doesn't end it.
    animationEnd(leaving.querySelector('button')!);
    expect(box(container)).not.toBeNull();
    animationEnd(leaving);
    expect(box(container)).toBeNull();
  });

  it('goes after a while even if its animation never ends (a background tab)', () => {
    vi.useFakeTimers();
    try {
      motion(true);
      const { rerender, container } = render(<Collapse show>Notice</Collapse>);
      rerender(<Collapse show={false}>Notice</Collapse>);
      expect(box(container)?.classList).toContain('is-leaving');
      act(() => vi.advanceTimersByTime(400));
      expect(box(container)).toBeNull();
    } finally {
      vi.useRealTimers();
    }
  });

  it('grows in when it turns up after the first draw, and comes back fresh if it opens while leaving', () => {
    motion(true);
    const { rerender, container } = render(<Collapse show={false}>Old</Collapse>);
    expect(box(container)).toBeNull();
    rerender(<Collapse show>Old</Collapse>);
    expect(box(container)?.classList).toContain('is-entering');
    animationEnd(box(container)!);
    expect(box(container)?.classList.contains('is-entering')).toBe(false);
    const first = container.querySelector('.v2-collapse__in');
    rerender(<Collapse show={false}>Old</Collapse>);
    rerender(<Collapse show>New</Collapse>);
    expect(box(container)?.classList).toContain('is-entering');
    expect(box(container)?.hasAttribute('inert')).toBe(false);
    expect(box(container)?.textContent).toBe('New');
    expect(container.querySelector('.v2-collapse__in')).not.toBe(first);
  });

  it('comes and goes at once with reduced motion', () => {
    motion(false);
    const { rerender, container } = render(<Collapse show={false}>Notice</Collapse>);
    rerender(<Collapse show>Notice</Collapse>);
    expect(box(container)?.classList.contains('is-entering')).toBe(false);
    rerender(<Collapse show={false}>Notice</Collapse>);
    expect(box(container)).toBeNull();
  });

  // Inert, the pressed "Later" dropped focus to the page body, so the next Tab started over at "Skip to content".
  describe('focus inside as it goes', () => {
    function Page() {
      const [shown, setShown] = useState(true);
      return (
        <main id="v2-main" tabIndex={-1}>
          <Collapse show={shown}>
            <button type="button" onClick={() => setShown(false)}>
              Later
            </button>
          </Collapse>
          <button type="button">Elsewhere</button>
        </main>
      );
    }
    for (const on of [true, false]) {
      it(`moves to the page's main region, not the page body${on ? '' : ', with reduced motion'}`, () => {
        motion(on);
        render(<Page />);
        const later = screen.getByRole('button', { name: 'Later' });
        later.focus();
        fireEvent.click(later);
        expect(document.activeElement?.id).toBe('v2-main');
      });
    }

    it('stays where it moved on to by itself', () => {
      motion(true);
      function Other() {
        const [shown, setShown] = useState(true);
        return (
          <main id="v2-main" tabIndex={-1}>
            <Collapse show={shown}>
              <button type="button">Later</button>
            </Collapse>
            <button type="button" onClick={() => setShown(false)}>
              Elsewhere
            </button>
          </main>
        );
      }
      render(<Other />);
      screen.getByRole('button', { name: 'Later' }).focus();
      const elsewhere = screen.getByRole('button', { name: 'Elsewhere' });
      elsewhere.focus();
      fireEvent.click(elsewhere);
      expect(document.activeElement).toBe(elsewhere);
    });
  });
});
