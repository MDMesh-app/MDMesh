import { readdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { useState } from 'react';
import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Disclosure } from './Disclosure';
import { render } from '../test/render';

describe('Disclosure', () => {
  it('opens its body in place on a Reveal, which keeps it mounted and out of reach while closed', () => {
    render(
      <Disclosure summary="Revision">
        <input aria-label="Note" defaultValue="kept" />
      </Disclosure>,
    );
    const summary = screen.getByRole('button', { name: 'Revision' });
    const body = document.getElementById(summary.getAttribute('aria-controls')!)!;
    expect(summary.getAttribute('aria-expanded')).toBe('false');
    expect(body.classList.contains('v2-reveal')).toBe(true);
    expect(body.classList.contains('is-open')).toBe(false);
    expect(body.hasAttribute('inert')).toBe(true);
    expect(screen.queryByRole('textbox', { name: 'Note' })).toBeNull();

    fireEvent.click(summary);
    expect(summary.getAttribute('aria-expanded')).toBe('true');
    expect(body.classList.contains('is-open')).toBe(true);
    expect((screen.getByRole('textbox', { name: 'Note' }) as HTMLInputElement).value).toBe('kept');

    fireEvent.click(summary);
    expect(summary.getAttribute('aria-expanded')).toBe('false');
    expect(body.classList.contains('is-open')).toBe(false);
  });

  it('can be controlled, with the summary id and a ref on the whole', () => {
    function Controlled() {
      const [open, setOpen] = useState(true);
      return (
        <>
          <Disclosure summary="Preview on devices" summaryId="pv" open={open} onOpenChange={setOpen} className="pv-root">
            <p>Screens</p>
          </Disclosure>
          <output>{open ? 'open' : 'shut'}</output>
        </>
      );
    }
    render(<Controlled />);
    const summary = screen.getByRole('button', { name: 'Preview on devices' });
    expect(summary.id).toBe('pv');
    expect(summary.closest('.pv-root')?.classList.contains('is-open')).toBe(true);
    fireEvent.click(summary);
    expect(screen.getByRole('status').textContent).toBe('shut');
    expect(summary.getAttribute('aria-expanded')).toBe('false');
  });

  // A native <details> opens and shuts in one frame and moves what is below by its whole height at once.
  it('is the only disclosure in the console: no native <details> left', () => {
    const src = resolve(import.meta.dirname, '..');
    const found = (readdirSync(src, { recursive: true }) as string[])
      .filter((f) => f.endsWith('.tsx') && !f.endsWith('.test.tsx'))
      .filter((f) => /^\s*<details\b/m.test(readFileSync(resolve(src, f), 'utf8')));
    expect(found).toEqual([]);
  });
});
