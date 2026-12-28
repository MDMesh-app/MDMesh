import { act, fireEvent, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ToastProvider, useAttempt, useToast, type ToastApi } from './toast';
import { render } from '../test/render';

const REAL_MATCH_MEDIA = Object.getOwnPropertyDescriptor(window, 'matchMedia')!;

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  Object.defineProperty(window, 'matchMedia', REAL_MATCH_MEDIA);
  vi.useRealTimers();
});

function renderProvider() {
  const api: { push: ToastApi['push'] } = { push: () => {} };
  function Pusher() {
    api.push = useToast().push;
    return <button type="button">Save</button>;
  }
  const view = render(
    <ToastProvider>
      <Pusher />
    </ToastProvider>,
  );
  return { ...view, api };
}

const stack = () => screen.getByRole('region', { name: 'Notifications' });
const toastTitles = () =>
  Array.from(stack().querySelectorAll('.toast .t-title')).map((t) => t.firstChild?.textContent);
/** The toast titled `title` on screen (not its announcement), or null. */
const toastNode = (title: string) =>
  Array.from(document.querySelectorAll('.toast')).find((t) => t.querySelector('.t-title')?.firstChild?.textContent === title) ?? null;
/** The pointer over the stack, as the browser's :hover reports it (jsdom tracks no hover). */
function hover(on: boolean, { canHover = true } = {}) {
  const el = stack();
  vi.spyOn(el, 'matches').mockImplementation((sel: string) => (sel === ':hover' ? on : Element.prototype.matches.call(el, sel)));
  const real = REAL_MATCH_MEDIA.value as typeof window.matchMedia;
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    value: (q: string) => (q === '(hover: hover)' ? { ...real(q), matches: canHover } : real(q)),
  });
}

describe('ToastProvider', () => {
  it('dismisses a toast after 5 seconds', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('ok', 'Saved', ''));
    expect(toastNode('Saved')).not.toBeNull();
    act(() => vi.advanceTimersByTime(5000));
    expect(toastNode('Saved')).toBeNull();
  });

  // As a test file's page unmounts and its jsdom goes away while a toast's dismissal is still due (CI, v0.4.0).
  it('does nothing when a dismissal comes due after it unmounts', () => {
    vi.useFakeTimers();
    const { api, unmount } = renderProvider();
    act(() => api.push('ok', 'Saved', ''));
    unmount();
    api.push('err', 'Late', ''); // say, a request that answers after the page is gone
    vi.stubGlobal('window', undefined);
    expect(() => vi.advanceTimersByTime(30_000)).not.toThrow();
  });

  it('announces a failure in the assertive region and the rest in the polite region, one region each', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'Could not save', 'The server refused the change.'));
    act(() => api.push('ok', 'Saved', ''));
    expect(within(stack().querySelector<HTMLElement>('[aria-live=assertive]')!).getByText('Could not save. The server refused the change.')).toBeTruthy();
    expect(within(stack().querySelector<HTMLElement>('[aria-live=polite]')!).getByText('Saved')).toBeTruthy();
    // No live region inside another (a failure would be read twice).
    expect(stack().querySelectorAll('[aria-live] [aria-live], [aria-live] [role=alert], [aria-live] [role=status]')).toHaveLength(0);
    // The dismiss button's name doesn't repeat the message into the live region.
    expect(screen.getAllByRole('button', { name: 'Dismiss' })).toHaveLength(2);
  });

  it('keeps a failure for 30 seconds, then lets it go', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('err', 'Could not save', ''));
    act(() => vi.advanceTimersByTime(29_000));
    expect(toastNode('Could not save')).not.toBeNull();
    act(() => vi.advanceTimersByTime(1000));
    expect(toastNode('Could not save')).toBeNull();
  });

  it('holds every dismissal while the pointer is over the stack (2.2.1)', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('ok', 'Saved', ''));
    hover(true);
    act(() => vi.advanceTimersByTime(20_000));
    expect(toastNode('Saved')).not.toBeNull();
    hover(false);
    act(() => vi.advanceTimersByTime(1000));
    expect(toastNode('Saved')).toBeNull();
  });

  it('a mouse dismiss leaves no hold behind: the next toast still expires', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('err', 'Could not save', ''));
    hover(true);
    fireEvent.pointerEnter(stack());
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }));
    hover(false); // the toast under the pointer is gone; no pointerleave ever comes
    act(() => api.push('ok', 'Saved', ''));
    act(() => vi.advanceTimersByTime(5000));
    expect(toastNode('Saved')).toBeNull();
  });

  it('a keyboard dismiss returns focus and leaves no hold behind', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    act(() => api.push('err', 'Could not save', ''));
    const close = screen.getByRole('button', { name: 'Dismiss' });
    act(() => close.focus());
    fireEvent.click(close);
    expect(document.activeElement).toBe(save);
    act(() => api.push('ok', 'Saved', ''));
    act(() => vi.advanceTimersByTime(5000));
    expect(toastNode('Saved')).toBeNull();
  });

  it('after a keyboard dismiss, focus moves to the next toast', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'First', ''));
    act(() => api.push('err', 'Second', ''));
    const [first, second] = screen.getAllByRole('button', { name: 'Dismiss' });
    act(() => first.focus());
    fireEvent.click(first);
    expect(document.activeElement).toBe(second);
  });

  it('a mouse dismiss with two toasts leaves focus where it was, and the stack keeps expiring', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    act(() => api.push('err', 'First', ''));
    act(() => api.push('err', 'Second', ''));
    const [first] = screen.getAllByRole('button', { name: 'Dismiss' });
    // A mouse press focuses the button (Chromium), then the click comes with detail 1.
    act(() => first.focus());
    fireEvent.click(first, { detail: 1 });
    expect(document.activeElement).toBe(save);
    act(() => api.push('ok', 'Saved', ''));
    act(() => vi.advanceTimersByTime(5000));
    expect(toastNode('Saved')).toBeNull();
  });

  it('a mouse dismiss returns focus without scrolling the page; a keyboard dismiss focuses normally', () => {
    const { api } = renderProvider();
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    const focus = vi.spyOn(save, 'focus');
    act(() => api.push('err', 'First', ''));
    act(() => api.push('err', 'Second', ''));
    window.scrollY = 0;
    const [first] = screen.getAllByRole('button', { name: 'Dismiss' });
    act(() => first.focus());
    fireEvent.click(first, { detail: 1 });
    expect(focus).toHaveBeenLastCalledWith({ preventScroll: true });
    expect(window.scrollY).toBe(0);
    // Keyboard, last toast: back where focus came from, scrolled into view as usual.
    const [last] = screen.getAllByRole('button', { name: 'Dismiss' });
    act(() => last.focus());
    fireEvent.click(last);
    expect(focus).toHaveBeenLastCalledWith();
  });

  it('shows 2 toasts at once on a screen 360px wide or less', () => {
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) => ({ matches: q.includes('360px'), media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
    );
    const { api } = renderProvider();
    for (const t of ['One', 'Two', 'Three']) act(() => api.push('err', t, ''));
    expect(toastTitles()).toEqual(['Two', 'Three']);
    expect(stack().textContent).toContain('1 more');
  });

  it('a mouse dismiss with nothing focused before blurs the button', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'First', ''));
    act(() => api.push('err', 'Second', ''));
    const [first] = screen.getAllByRole('button', { name: 'Dismiss' });
    act(() => first.focus());
    fireEvent.click(first, { detail: 1 });
    expect(screen.getByRole('region', { name: 'Notifications' }).contains(document.activeElement)).toBe(false);
  });

  it('a newer toast moving into view from "N more" is not announced again', () => {
    const { api } = renderProvider();
    for (const t of ['One', 'Two', 'Three', 'Four']) act(() => api.push('ok', t, ''));
    const polite = stack().querySelector<HTMLElement>('[aria-live=polite]')!;
    const watch = new MutationObserver(() => {});
    watch.observe(polite, { childList: true, subtree: true });
    const dismissFour = screen.getAllByRole('button', { name: 'Dismiss' }).pop()!;
    fireEvent.click(dismissFour);
    expect(toastTitles()).toEqual(['One', 'Two', 'Three']);
    const added = watch.takeRecords().flatMap((r) => Array.from(r.addedNodes, (n) => n.textContent ?? ''));
    watch.disconnect();
    expect(added.filter((t) => t.includes('One'))).toEqual([]);
  });

  it('Escape dismisses the toast that has focus', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'Could not save', ''));
    const close = screen.getByRole('button', { name: 'Dismiss' });
    act(() => close.focus());
    fireEvent.keyDown(close, { key: 'Escape' });
    expect(toastNode('Could not save')).toBeNull();
  });

  it('collapses a repeated message into one toast with a count, announced again', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'Name required', 'Give the configuration a name.'));
    const firstNode = screen.getByText('Name required').closest('.toast');
    act(() => api.push('err', 'Name required', 'Give the configuration a name.'));
    expect(toastTitles()).toEqual(['Name required']);
    expect(stack().querySelector('.t-count')?.textContent).toContain('2');
    expect(screen.getByText('Name required').closest('.toast')).not.toBe(firstNode);
    // Announced again: two entries in the assertive region.
    expect(stack().querySelectorAll('[aria-live=assertive] p')).toHaveLength(2);
  });

  it('shows the 3 newest and says how many more there are', () => {
    const { api } = renderProvider();
    for (const t of ['One', 'Two', 'Three', 'Four', 'Five']) act(() => api.push('err', t, ''));
    expect(toastTitles()).toEqual(['Three', 'Four', 'Five']);
    expect(stack().textContent).toContain('2 more');
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss all' }));
    expect(toastTitles()).toEqual([]);
  });

  it('a toast waiting behind "N more" does not expire before it is shown', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('err', 'Oldest', ''));
    for (const t of ['A', 'B', 'C']) act(() => api.push('ok', t, ''));
    expect(toastTitles()).toEqual(['A', 'B', 'C']);
    // 5 s on the ok toasts go and the failure comes into view; its 30 s start only now.
    act(() => vi.advanceTimersByTime(5000));
    expect(toastTitles()).toEqual(['Oldest']);
    act(() => vi.advanceTimersByTime(29_000));
    expect(toastTitles()).toEqual(['Oldest']);
    act(() => vi.advanceTimersByTime(1000));
    expect(toastTitles()).toEqual([]);
  });

  it('a success waiting behind "N more" runs out on schedule instead of showing late', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('ok', 'Saved', ''));
    for (const t of ['A', 'B', 'C']) act(() => api.push('err', t, ''));
    expect(toastTitles()).toEqual(['A', 'B', 'C']);
    expect(stack().textContent).toContain('1 more');
    act(() => vi.advanceTimersByTime(5000));
    expect(stack().textContent).not.toContain('more');
    // The failures go after their 30 s; "Saved" does not turn up after them.
    act(() => vi.advanceTimersByTime(25_000));
    expect(toastTitles()).toEqual([]);
  });

  it('on a touch screen, the :hover a tap leaves behind holds nothing', () => {
    vi.useFakeTimers();
    const { api } = renderProvider();
    act(() => api.push('ok', 'Saved', ''));
    hover(true, { canHover: false });
    act(() => vi.advanceTimersByTime(5000));
    expect(toastNode('Saved')).toBeNull();
  });

  it('a new toast never pushes the focused one out of view', () => {
    const { api } = renderProvider();
    for (const t of ['One', 'Two', 'Three']) act(() => api.push('err', t, ''));
    const one = screen.getAllByRole('button', { name: 'Dismiss' })[0];
    act(() => one.focus());
    act(() => api.push('err', 'Four', ''));
    expect(toastTitles()).toContain('One');
    expect(document.activeElement).toBe(one);
    expect(stack().textContent).toContain('1 more');
  });

  it('a repeat of the focused message keeps keyboard focus on it', () => {
    const { api } = renderProvider();
    act(() => api.push('err', 'Name required', ''));
    act(() => screen.getByRole('button', { name: 'Dismiss' }).focus());
    act(() => api.push('err', 'Name required', ''));
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Dismiss' }));
  });

  it('animates a dismissed toast out without spawning a leaving ghost when repeating the same toast', () => {
    vi.useFakeTimers();
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (q: string) =>
        ({ matches: q.includes('no-preference'), media: q, addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList,
    );
    const { api } = renderProvider();
    act(() => api.push('warn', 'WH-1 offline', 'Syncs at next check-in.'));
    act(() => api.push('warn', 'WH-1 offline', 'Syncs at next check-in.'));
    // Repeat increments in place — never creates a duplicate leaving toast alongside the updated one.
    expect(stack().querySelectorAll('.toast')).toHaveLength(1);
    expect(stack().querySelectorAll('.toast-slot[data-state="closed"]')).toHaveLength(0);
    expect(stack().querySelector('.t-count')?.textContent).toContain('2');

    // Dismissing keeps the leaving toast slot mounted during exit, then removes it cleanly.
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }));
    expect(stack().querySelectorAll('.toast-slot[data-state="closed"]')).toHaveLength(1);
    act(() => vi.advanceTimersByTime(400));
    expect(stack().querySelectorAll('.toast')).toHaveLength(0);
  });
});

describe('useAttempt', () => {
  function renderAttempts() {
    const api = {} as { save: ReturnType<typeof useAttempt>; upload: ReturnType<typeof useAttempt>; push: ToastApi['push'] };
    function Page() {
      api.save = useAttempt('save');
      api.upload = useAttempt('upload');
      api.push = useToast().push;
      return <button type="button">Save</button>;
    }
    render(
      <ToastProvider>
        <Page />
      </ToastProvider>,
    );
    return api;
  }

  it('takes away its own earlier failures as it starts again, and nobody else’s', () => {
    const api = renderAttempts();
    act(() => {
      api.save.fail('Save failed', 'The name is taken.');
      api.save.fail('Name required', '');
      api.upload.fail('Upload failed', '');
      api.push('err', 'Sync failed', '');
    });
    act(() => api.save.retry());
    // Two, below the three the stack shows: a failure that stayed would be here too.
    expect(toastTitles()).toEqual(['Upload failed', 'Sync failed']);
  });

  it('hands focus back to the page when the failure that goes had it', () => {
    const api = renderAttempts();
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    act(() => api.save.fail('Save failed', ''));
    toastNode('Save failed')!.querySelector<HTMLElement>('.t-close')!.focus();
    act(() => api.save.retry());
    expect(document.activeElement).toBe(save);
  });
});
