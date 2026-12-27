import { useState, type ReactNode } from 'react';
import { act, fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { MOTION_QUERY } from './useMediaQuery';
import { StickySaveBar } from './StickySaveBar';
import { render } from '../test/render';

const noop = () => {};

describe('StickySaveBar', () => {
  // An empty sentence slot still took its share of the row and pushed the buttons under the count.
  it('renders no sentence slot when there is no message', () => {
    render(<StickySaveBar count={1} onDiscard={noop} onSave={noop} />);
    const bar = screen.getByRole('region', { name: 'Unsaved changes' });
    expect(bar.querySelector('.v2-savebar__msg')).toBeNull();
    expect(screen.getByRole('button', { name: 'Save and apply' })).toBeTruthy();
  });

  it('shows the sentence when there is one', () => {
    render(<StickySaveBar count={2} message="No device uses this configuration yet." onDiscard={noop} onSave={noop} />);
    const bar = screen.getByRole('region', { name: 'Unsaved changes' });
    expect(bar.querySelector('.v2-savebar__msg')?.textContent).toBe('No device uses this configuration yet.');
    expect(bar.textContent).toContain('2 unsaved changes');
  });

  // A long sentence takes its own row at a wider bar than a short one, so neither runs past two lines.
  it('marks a long sentence, or one that is not plain text, as long', () => {
    const long =
      'All 12 devices using this configuration have agents too old for configuration sync, so they do not pick up changes until the agent is updated.';
    const cases: [ReactNode, boolean][] = [
      [undefined, false],
      ['No device uses this configuration yet.', false],
      ['Kiosk settings change on 12 devices. They re-apply kiosk at the next check-in.', false], // 78
      // 89 and 91: up to three lines beside the buttons at 43.5rem, so they count as long.
      ['Kiosk settings change on the devices that use this configuration, at their next check-in.', true],
      ['Kiosk settings change on 1,234 devices of this configuration. They re-apply it at check-in.', true],
      [long, true],
      [<b key="b">Saving is off.</b>, true],
    ];
    for (const [message, expected] of cases) {
      const { unmount } = render(<StickySaveBar count={1} message={message} onDiscard={noop} onSave={noop} />);
      const bar = screen.getByRole('region', { name: 'Unsaved changes' });
      expect(bar.classList.contains('v2-savebar--long'), String(message)).toBe(expected);
      unmount();
    }
  });

  describe('leaving', () => {
    const motion = (on: boolean) =>
      vi.spyOn(window, 'matchMedia').mockImplementation(
        (q: string) => ({ matches: on && q === MOTION_QUERY, media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
      );
    const bar = (count: number) => <StickySaveBar count={count} message="Saved soon." busy onDiscard={noop} onSave={noop} />;

    it('pops out as it was once saved, out of reach meanwhile, then goes', () => {
      motion(true);
      const { rerender, container } = render(bar(2));
      rerender(bar(0));
      const leaving = container.querySelector('.v2-savebar')!;
      expect(leaving.classList).toContain('v2-savebar--leaving');
      expect(leaving.textContent).toContain('2 unsaved changes');
      expect(leaving.textContent).toContain('Saved soon.');
      expect(leaving.getAttribute('aria-hidden')).toBe('true');
      expect(leaving.hasAttribute('inert')).toBe(true);
      expect(screen.queryByRole('region', { name: 'Unsaved changes' })).toBeNull();
      // jsdom has no AnimationEvent, so React listens for the prefixed name there.
      fireEvent(leaving, new Event('webkitAnimationEnd', { bubbles: true }));
      expect(container.querySelector('.v2-savebar')).toBeNull();
    });

    it('goes after a while even if its animation never ends (a background tab)', () => {
      vi.useFakeTimers();
      try {
        motion(true);
        const { rerender, container } = render(bar(1));
        rerender(bar(0));
        expect(container.querySelector('.v2-savebar--leaving')).not.toBeNull();
        act(() => vi.advanceTimersByTime(400));
        expect(container.querySelector('.v2-savebar')).toBeNull();
      } finally {
        vi.useRealTimers();
      }
    });

    it('comes back whole when a change comes in while it leaves', () => {
      motion(true);
      const { rerender, container } = render(bar(1));
      rerender(bar(0));
      rerender(bar(3));
      expect(container.querySelector('.v2-savebar--leaving')).toBeNull();
      expect(screen.getByRole('region', { name: 'Unsaved changes' }).textContent).toContain('3 unsaved changes');
    });

    it('goes at once with reduced motion', () => {
      motion(false);
      const { rerender, container } = render(bar(1));
      rerender(bar(0));
      expect(container.querySelector('.v2-savebar')).toBeNull();
    });
  });

  // Scrolled to the bottom of the editor, Discard took the bar's 114px out of the page, so the page jumped up.
  it('holds its place at the end of the page while it is gone, at the height it was drawn', () => {
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
    );
    vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(function (this: HTMLElement) {
      return this.classList.contains('v2-savebar') ? 98 : 0;
    });
    const { rerender, container } = render(<StickySaveBar count={0} onDiscard={noop} onSave={noop} />);
    const space = () => container.querySelector<HTMLElement>('.v2-savebar-space');
    // Before any change: a one-row bar's height, from the stylesheet.
    expect(space()?.getAttribute('aria-hidden')).toBe('true');
    expect(space()?.style.height).toBe('');
    rerender(<StickySaveBar count={1} onDiscard={noop} onSave={noop} />);
    expect(space()).toBeNull();
    rerender(<StickySaveBar count={0} onDiscard={noop} onSave={noop} />);
    expect(container.querySelector('.v2-savebar')).toBeNull();
    expect(space()?.style.height).toBe('98px');
  });

  // Discard took focus to the page body as the bar went inert, so the next Tab started over at "Skip to content".
  describe('focus on Discard', () => {
    const motion = (on: boolean) =>
      vi.spyOn(window, 'matchMedia').mockImplementation(
        (q: string) => ({ matches: on && q === MOTION_QUERY, media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
      );
    function Editor() {
      const [name, setName] = useState('Warehouse');
      return (
        <>
          <input aria-label="Name" value={name} onChange={(e) => setName(e.target.value)} />
          <StickySaveBar count={name === 'Warehouse' ? 0 : 1} onDiscard={() => setName('Warehouse')} onSave={noop} />
        </>
      );
    }
    const discardFromName = () => {
      render(<Editor />);
      const name = screen.getByRole('textbox', { name: 'Name' });
      name.focus();
      fireEvent.change(name, { target: { value: 'Warehouse 2' } });
      const discard = screen.getByRole('button', { name: 'Discard' });
      discard.focus();
      fireEvent.click(discard);
      return name;
    };

    it('goes back to the field it came from', () => {
      motion(true);
      const name = discardFromName();
      expect(document.activeElement).toBe(name);
    });

    it('goes back to the field with reduced motion too', () => {
      motion(false);
      const name = discardFromName();
      expect(document.activeElement).toBe(name);
    });

    it('stays where it is when the bar goes without holding focus', () => {
      motion(true);
      render(<Editor />);
      const name = screen.getByRole('textbox', { name: 'Name' });
      name.focus();
      fireEvent.change(name, { target: { value: 'Warehouse 2' } });
      screen.getByRole('button', { name: 'Discard' }).focus();
      name.focus();
      fireEvent.change(name, { target: { value: 'Warehouse' } });
      expect(document.activeElement).toBe(name);
    });
  });
});
