import { act, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { narrowBox } from '../test/layout';
import { render } from '../test/render';
import { useFitSteps } from './useFitSteps';

function Row() {
  const [ref, steps] = useFitSteps(1, (box) => {
    const wrap = box.querySelector<HTMLElement>('.v2-tablewrap')!;
    return wrap.scrollWidth - wrap.clientWidth;
  });
  return (
    <div ref={ref}>
      <div className="v2-tablewrap">{steps ? 'Narrow' : 'Wide'}</div>
    </div>
  );
}

describe('useFitSteps', () => {
  afterEach(() => {
    delete (document as { fonts?: unknown }).fonts;
  });

  // A tab row measured in the fallback font fitted; the web font that loaded next was wider, with no resize to say so.
  it('measures again when a web font loads', () => {
    const fonts = new EventTarget();
    Object.defineProperty(document, 'fonts', { configurable: true, value: fonts });
    let need = 300;
    narrowBox(400, () => need);
    render(<Row />);
    expect(screen.getByText('Wide')).toBeTruthy();
    need = 500;
    act(() => {
      fonts.dispatchEvent(new Event('loadingdone'));
    });
    expect(screen.getByText('Narrow')).toBeTruthy();
  });
});
