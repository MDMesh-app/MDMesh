import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Reveal } from './Reveal';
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
