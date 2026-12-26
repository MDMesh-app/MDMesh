// A page change opens the next page at its top (AppShell's usePageTop), and nothing else moves the page: not Back, a
// #hash link or a change of the query. Rendered through the real routes, with two extension pages.
import { fireEvent, screen } from '@testing-library/react';
import { useNavigate } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { defineExtension, lazyComponent } from '../ext/types';
import { registryOf, renderInConsole, settled, stubApi } from '../test/console';

function One() {
  const navigate = useNavigate();
  return (
    <>
      <h1>Page one</h1>
      <button onClick={() => void navigate('/two')}>Open two</button>
      <button onClick={() => void navigate('/two', { replace: true })}>Replace with two</button>
      <button onClick={() => void navigate('/two#part')}>Open a part of two</button>
      <button onClick={() => void navigate('/one?tab=b')}>Open tab b</button>
    </>
  );
}

function Two() {
  const navigate = useNavigate();
  return (
    <>
      <h1>Page two</h1>
      <p id="part">A part</p>
      <button onClick={() => void navigate(-1)}>Back</button>
    </>
  );
}

const pages = defineExtension({
  id: 'pages',
  apiVersion: 1,
  title: 'Pages',
  contributions: [
    { slot: 'route.page', id: 'one', path: '/one', component: lazyComponent(async () => ({ One }), 'One') },
    { slot: 'route.page', id: 'two', path: '/two', component: lazyComponent(async () => ({ Two }), 'Two') },
  ],
});

/** Opens page one; returns what the page showed at each scroll to the top. */
async function openOne() {
  stubApi();
  const shown: (string | null)[] = [];
  vi.spyOn(window, 'scrollTo').mockImplementation(((x: number, y: number) => {
    expect([x, y]).toEqual([0, 0]);
    shown.push(document.querySelector('main h1')?.textContent ?? null);
  }) as typeof window.scrollTo);
  renderInConsole(<AppRoutes />, { registry: registryOf(pages), path: '/one' });
  await screen.findByRole('heading', { name: 'Page one' });
  await settled();
  return shown;
}
const press = (name: string) => fireEvent.click(screen.getByRole('button', { name }));

describe('a page change', () => {
  it.each(['Open two', 'Replace with two'])('starts the new page at its top, once, with the old one gone: %s', async (name) => {
    const shown = await openOne();
    expect(shown).toHaveLength(0);
    press(name);
    await screen.findByRole('heading', { name: 'Page two' });
    await settled();
    expect(shown).toHaveLength(1);
    expect(shown[0]).not.toBe('Page one');
  });

  it('leaves the scroll to the browser on Back', async () => {
    const shown = await openOne();
    press('Open two');
    await screen.findByRole('heading', { name: 'Page two' });
    press('Back');
    await screen.findByRole('heading', { name: 'Page one' });
    await settled();
    expect(shown).toHaveLength(1);
  });

  it('leaves a #hash link to its target', async () => {
    const shown = await openOne();
    press('Open a part of two');
    await screen.findByRole('heading', { name: 'Page two' });
    await settled();
    expect(shown).toHaveLength(0);
  });

  it('stays put when only the query changes', async () => {
    const shown = await openOne();
    press('Open tab b');
    await settled();
    expect(shown).toHaveLength(0);
  });
});
