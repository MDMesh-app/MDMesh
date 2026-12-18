import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ConfigSync } from './DeviceCells';
import { Toggletip } from './Toggletip';
import { HOVER_DELAY_MS } from './Tooltip';
import { render } from '../test/render';
import { AgentTag } from '../pages/configurations/controls';

const EXPLAINED = 'Needs agent 0.5.0 or later. Older agents ignore it.';

describe('Toggletip', () => {
  it('on the config editor’s agent tag: a button named by its text, described by its explanation before it opens', () => {
    render(<AgentTag version="0.5.0" />);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    // A native button: Enter and Space click it, the way a tap does.
    expect(button.tagName).toBe('BUTTON');
    expect(button.getAttribute('type')).toBe('button');
    expect(button.getAttribute('aria-expanded')).toBe('false');
    expect(document.getElementById(button.getAttribute('aria-describedby')!)?.textContent).toBe(EXPLAINED);
    expect(screen.queryByRole('tooltip')).toBeNull();
  });

  it('opens on a click, keeps focus on the button, and Escape closes it', async () => {
    render(<Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    button.focus();
    fireEvent.click(button);
    expect((await screen.findByRole('tooltip')).textContent).toBe(EXPLAINED);
    expect(button.getAttribute('aria-expanded')).toBe('true');
    expect(document.activeElement).toBe(button);
    fireEvent.keyDown(button, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
    expect(document.activeElement).toBe(button);
    expect(button.getAttribute('aria-expanded')).toBe('false');
  });

  it('a second click closes it', async () => {
    render(<Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>);
    const button = screen.getByRole('button', { name: 'Agent 0.5+' });
    fireEvent.click(button);
    await screen.findByRole('tooltip');
    fireEvent.click(button);
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });

  it('keeps clicks to itself inside a clickable row', async () => {
    const onRow = vi.fn();
    render(
      <div onClick={onRow}>
        <Toggletip content={EXPLAINED}>Agent 0.5+</Toggletip>
      </div>,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Agent 0.5+' }));
    const tip = await screen.findByRole('tooltip');
    onRow.mockClear();
    fireEvent.click(tip);
    expect(onRow).not.toHaveBeenCalled();
  });

  it('on the Devices table’s quiet sync dot: named by what it means, which a tap shows', async () => {
    render(<ConfigSync name="Managed Launcher" sync="inSync" />);
    const dot = screen.getByRole('button', { name: 'In sync' });
    // The bubble only repeats the name, so it is no description.
    expect(dot.hasAttribute('aria-describedby')).toBe(false);
    fireEvent.click(dot);
    expect((await screen.findByRole('tooltip')).textContent).toBe('In sync');
  });

  it('on the Devices table’s quiet sync mark: In sync a dot, Not reported a ring, so colour isn’t all that differs', () => {
    const style = document.createElement('style');
    style.textContent = ['../tokens.css', 'Status.css'].map((f) => readFileSync(resolve(import.meta.dirname, f), 'utf8')).join('\n');
    document.head.append(style);
    render(
      <div className="v2">
        <ConfigSync name="Warehouse" sync="inSync" />
        <ConfigSync name="Lobby" sync="notReported" />
      </div>,
    );
    const mark = (name: string) => {
      const css = getComputedStyle(screen.getByRole('button', { name }).querySelector('.v2-sdot')!);
      return { fill: css.backgroundColor !== 'rgba(0, 0, 0, 0)', outline: css.borderTopWidth !== '0px' };
    };
    expect([mark('In sync'), mark('Not reported')]).toEqual([
      { fill: true, outline: false },
      { fill: false, outline: true },
    ]);
    style.remove();
  });
});

describe('Toggletip that opens on hover', () => {
  afterEach(() => vi.useRealTimers());
  const mouse = { pointerType: 'mouse' };
  function setup() {
    vi.useFakeTimers();
    render(
      <Toggletip content={EXPLAINED} hover>
        Live
      </Toggletip>,
    );
    return screen.getByRole('button', { name: 'Live' });
  }
  const wait = (ms: number) => act(() => vi.advanceTimersByTime(ms));
  const tip = () => screen.queryByRole('tooltip');

  it('opens after a tooltip’s delay under the mouse, and closes when the mouse leaves', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS - 1);
    expect(tip()).toBeNull();
    await wait(1);
    expect(tip()?.textContent).toBe(EXPLAINED);
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('stays open while the mouse moves on to the bubble', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS);
    fireEvent.pointerLeave(button, mouse);
    fireEvent.pointerEnter(tip()!, mouse);
    await wait(500);
    expect(tip()).not.toBeNull();
    fireEvent.pointerLeave(tip()!, mouse);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('a click while it is open under the mouse keeps it open after the mouse leaves', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, mouse);
    await wait(HOVER_DELAY_MS);
    fireEvent.click(button);
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()?.textContent).toBe(EXPLAINED);
    expect(button.getAttribute('aria-expanded')).toBe('true');
    fireEvent.click(button);
    await wait(500);
    expect(tip()).toBeNull();
  });

  it('leaves the mouse out of it once clicked open, and a finger only taps', async () => {
    const button = setup();
    fireEvent.pointerEnter(button, { pointerType: 'touch' });
    await wait(1000);
    expect(tip()).toBeNull();
    fireEvent.click(button);
    expect(tip()).not.toBeNull();
    fireEvent.pointerLeave(button, mouse);
    await wait(500);
    expect(tip()).not.toBeNull();
  });
});
