import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { Notice } from './Card';
import { render } from '../test/render';

describe('Notice', () => {
  it('is named by its title, or by aria-label when one is given', () => {
    render(
      <>
        <Notice icon={null} title="Missing security fixes">Text</Notice>
        <Notice icon={null} title="Shown title" aria-label="Given name">Text</Notice>
        <Notice icon={null} aria-label="Strip">Text</Notice>
      </>,
    );
    expect(screen.getByRole('region', { name: 'Missing security fixes' })).toBeTruthy();
    expect(screen.getByRole('region', { name: 'Given name' }).classList.contains('v2-notice--titled')).toBe(true);
    expect(screen.getByRole('region', { name: 'Strip' }).classList.contains('v2-notice--titled')).toBe(false);
  });

  describe('without a title, its text is one flowing block', () => {
    // Card.css in the document, so getComputedStyle sees the notice's own rules.
    const style = document.createElement('style');
    style.textContent = readFileSync(resolve(import.meta.dirname, 'Card.css'), 'utf8');
    afterEach(() => style.remove());

    /**
     * The element that holds each piece of text, and its display. A flex or grid container makes every child its own
     * box and drops the spaces between them ("Consolev0.1.14is live"), and splits the text into columns when narrow.
     */
    function textHolders(region: HTMLElement) {
      const walker = document.createTreeWalker(region, NodeFilter.SHOW_TEXT);
      const holders = new Set<HTMLElement>();
      for (let n = walker.nextNode(); n; n = walker.nextNode()) {
        if (n.textContent?.trim()) holders.add(n.parentElement!);
      }
      return [...holders].map((el) => ({ el, display: getComputedStyle(el).display }));
    }

    it.each([
      ['as bare children', <>Console <b>v0.1.14</b> is live. Reload to load it.</>],
      ['in one span', <span>Console <b>v0.1.14</b> is live. Reload to load it.</span>],
    ])('%s', (_, children) => {
      document.head.append(style);
      render(
        <div className="v2">
          <Notice icon={null} aria-label="New console version">
            {children}
          </Notice>
        </div>,
      );
      const region = screen.getByRole('region', { name: 'New console version' });
      expect(region.textContent).toBe('Console v0.1.14 is live. Reload to load it.');
      for (const { el, display } of textHolders(region)) {
        expect(display, `${el.tagName}.${el.className} holds text`).not.toMatch(/flex|grid/);
      }
      // One block holds all of it, so it wraps as one paragraph.
      const block = region.querySelector('.v2-notice__text');
      expect(block?.textContent).toBe(region.textContent);
    });
  });
});
