import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { afterExits, LEAVE_MS } from './useExit';

// jsdom runs no animations: give a closing overlay one whose end the test controls.
function closingOverlay() {
  let end!: () => void;
  const finished = new Promise<void>((resolve) => (end = resolve));
  const el = document.createElement('div');
  el.setAttribute('data-state', 'closed');
  el.getAnimations = () => [{ finished } as unknown as Animation];
  document.body.append(el);
  return { el, end };
}

describe('afterExits', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'requestAnimationFrame', 'cancelAnimationFrame'] });
    document.getAnimations = () => [];
  });
  afterEach(() => {
    vi.useRealTimers();
    // @ts-expect-error jsdom has none; the tests add it
    delete document.getAnimations;
    document.body.replaceChildren();
    window.history.replaceState(null, '', '/');
  });

  it('waits for a closing overlay to finish its exit and unmount (it hands focus back), then runs once', async () => {
    const { el, end } = closingOverlay();
    const then = vi.fn();
    afterExits(then);
    await vi.advanceTimersByTimeAsync(100);
    expect(then).not.toHaveBeenCalled();
    end();
    await vi.advanceTimersByTimeAsync(20);
    expect(then).not.toHaveBeenCalled();
    el.remove();
    await vi.advanceTimersByTimeAsync(20);
    expect(then).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(LEAVE_MS);
    expect(then).toHaveBeenCalledTimes(1);
  });

  it('runs after a couple of frames when nothing is closing', async () => {
    const then = vi.fn();
    afterExits(then);
    expect(then).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(40);
    expect(then).toHaveBeenCalledTimes(1);
  });

  it('gives up waiting after LEAVE_MS (an exit that never ends, a background tab)', async () => {
    closingOverlay();
    const then = vi.fn();
    afterExits(then);
    await vi.advanceTimersByTimeAsync(LEAVE_MS - 1);
    expect(then).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(then).toHaveBeenCalledTimes(1);
  });

  it('does nothing if the page changed while it waited', async () => {
    const { end } = closingOverlay();
    const then = vi.fn();
    afterExits(then);
    window.history.pushState(null, '', '/elsewhere');
    end();
    await vi.advanceTimersByTimeAsync(LEAVE_MS);
    expect(then).not.toHaveBeenCalled();
  });

  it('runs at once where nothing can animate', () => {
    // @ts-expect-error as in jsdom
    delete document.getAnimations;
    const then = vi.fn();
    afterExits(then);
    expect(then).toHaveBeenCalledTimes(1);
  });
});
