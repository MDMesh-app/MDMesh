// One way to take the user to a place on the page: the problem that stopped a save (centred, its field focused), or a
// section jumped to by name. A glide, unless the user asked for reduced motion; focus that doesn't jump it again.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { revealAndFocus, scrollToProblem } from './scrollToProblem';

function page(html: string) {
  document.body.innerHTML = html;
  const scrolled = vi.spyOn(Element.prototype, 'scrollIntoView');
  const focused = vi.spyOn(HTMLElement.prototype, 'focus');
  return { scrolled, focused };
}
const byId = (id: string) => document.getElementById(id)!;
function reduceMotion() {
  const real = window.matchMedia;
  vi.spyOn(window, 'matchMedia').mockImplementation((q) => ({ ...real(q), matches: q === '(prefers-reduced-motion: reduce)' }));
}

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

describe('scrollToProblem', () => {
  it('centres the field, glides there, and focuses it without a second scroll', () => {
    const { scrolled, focused } = page('<input id="pin" />');
    scrollToProblem(byId('pin'));
    expect(scrolled.mock.contexts).toEqual([byId('pin')]);
    expect(scrolled).toHaveBeenCalledWith({ block: 'center', behavior: 'smooth' });
    expect(focused).toHaveBeenCalledWith({ preventScroll: true });
    expect(document.activeElement).toBe(byId('pin'));
  });

  it('given a section, goes to its first field that can take focus', () => {
    const { scrolled } = page(
      '<section id="s"><h2>Kiosk</h2><input type="hidden" /><button disabled>Off</button><select id="first"></select><input /></section>',
    );
    scrollToProblem(byId('s'));
    expect(scrolled.mock.contexts).toEqual([byId('first')]);
    expect(document.activeElement).toBe(byId('first'));
  });

  it('given a section, passes over a field that its fieldset disables', () => {
    page('<section id="s"><fieldset disabled><input id="off" /></fieldset><input id="on" /></section>');
    scrollToProblem(byId('s'));
    expect(document.activeElement).toBe(byId('on'));
  });

  it('jumps instead of gliding under reduced motion', () => {
    const { scrolled } = page('<textarea id="qr"></textarea>');
    reduceMotion();
    scrollToProblem(byId('qr'));
    expect(scrolled).toHaveBeenCalledWith({ block: 'center', behavior: 'auto' });
  });

  it('does nothing without a place', () => {
    const { scrolled } = page('');
    scrollToProblem(null);
    expect(scrolled).not.toHaveBeenCalled();
  });
});

describe('revealAndFocus', () => {
  it('brings a section to the top and focuses it there', () => {
    const { scrolled } = page('<section id="s" tabindex="-1"><input /></section>');
    revealAndFocus(byId('s'), 'start');
    expect(scrolled).toHaveBeenCalledWith({ block: 'start', behavior: 'smooth' });
    expect(document.activeElement).toBe(byId('s'));
  });
});
